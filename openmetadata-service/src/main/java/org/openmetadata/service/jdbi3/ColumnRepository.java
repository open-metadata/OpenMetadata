/*
 *  Copyright 2024 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.jdbi3;

import static org.openmetadata.service.Entity.DASHBOARD_DATA_MODEL;
import static org.openmetadata.service.Entity.FIELD_EXTENSION;
import static org.openmetadata.service.Entity.TABLE;
import static org.openmetadata.service.events.ChangeEventHandler.entityChangeEvent;
import static org.openmetadata.service.resources.tags.TagLabelUtil.addDerivedTags;

import jakarta.json.JsonPatch;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriInfo;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.ExtensibleFieldInterface;
import org.openmetadata.schema.FieldInterface;
import org.openmetadata.schema.api.data.UpdateColumn;
import org.openmetadata.schema.entity.data.DashboardDataModel;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EventType;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ColumnFieldAccess;
import org.openmetadata.service.security.ImpersonationContext;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.util.ChildFieldResolver;
import org.openmetadata.service.util.RestUtil;

public class ColumnRepository {

  /** Types that tolerate a constraint in the update payload; only table actually applies it. */
  private static final Set<String> CONSTRAINT_TOLERANT_TYPES = Set.of(TABLE, DASHBOARD_DATA_MODEL);

  private final Authorizer authorizer;
  private final ViewPermissionFilter viewPermissionFilter;

  public ColumnRepository(Authorizer authorizer) {
    this.authorizer = authorizer;
    this.viewPermissionFilter = new ViewPermissionFilter(authorizer);
  }

  public FieldInterface getChildByFQN(
      SecurityContext securityContext,
      String columnFQN,
      String entityType,
      String fieldsParam,
      Include include) {
    Objects.requireNonNull(columnFQN, "columnFQN cannot be null");
    ChildFieldResolver.ChildContainerSpec spec = validateEntityType(entityType);
    String parentFQN = extractParentFQN(columnFQN, entityType);
    EntityInterface<?> parent = fetchAuthorizedParent(securityContext, spec, parentFQN, include);
    ChildFieldResolver.ensureChildFqns(parent, entityType);
    FieldInterface child =
        ChildFieldResolver.locate(parent, entityType, columnFQN)
            .orElseThrow(
                () -> new EntityNotFoundException("Column not found: %s".formatted(columnFQN)));
    return child instanceof Column column
        ? enrichChild(securityContext, spec, parent, column, fieldsParam)
        : enrichSchemaField(spec, parent, child, fieldsParam);
  }

  private FieldInterface enrichSchemaField(
      ChildFieldResolver.ChildContainerSpec spec,
      EntityInterface<?> parent,
      FieldInterface child,
      String fieldsParam) {
    return Entity.getEntityRepository(spec.entityType())
        .childPageEnricher()
        .enrich(parent, List.of(child), fieldsParam)
        .getFirst();
  }

  private EntityInterface<?> fetchAuthorizedParent(
      SecurityContext securityContext,
      ChildFieldResolver.ChildContainerSpec spec,
      String parentFQN,
      Include include) {
    String entityType = spec.entityType();
    EntityRepository<? extends EntityInterface<?>> repository =
        Entity.getEntityRepository(entityType);
    // Authorized on this copy, so it carries every attribute a condition reads.
    EntityInterface<?> parent =
        repository.getByName(
            null,
            parentFQN,
            ResourceContext.authorizationFields(
                repository, repository.getFields(spec.requiredFields() + ",owners")),
            include,
            false);
    authorizer.authorize(
        securityContext,
        new OperationContext(entityType, MetadataOperation.VIEW_BASIC),
        resourceContextFor(entityType, parent, repository));
    return parent;
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  private ResourceContextInterface resourceContextFor(
      String entityType, EntityInterface<?> entity, EntityRepository<?> repository) {
    return new ResourceContext(entityType, entity, repository);
  }

  /**
   * Per-type response enrichment. This is genuinely type-specific (a table column carries owners,
   * PII masking and profile data; a data-model column carries its extension), not a child-shape
   * concern, so it stays an explicit dispatch rather than moving into the registry.
   */
  private Column enrichChild(
      SecurityContext securityContext,
      ChildFieldResolver.ChildContainerSpec spec,
      EntityInterface<?> parent,
      Column column,
      String fieldsParam) {
    return switch (spec.entityType()) {
      case TABLE -> ((TableRepository) Entity.getEntityRepository(TABLE))
          .enrichSingleColumnFields(
              (Table) parent,
              column,
              readableTableColumnFields(securityContext, parent, fieldsParam),
              ((Table) parent).getOwners(),
              authorizer,
              securityContext);
      case DASHBOARD_DATA_MODEL -> ((DashboardDataModelRepository)
              Entity.getEntityRepository(DASHBOARD_DATA_MODEL))
          .enrichSingleColumnFields((DashboardDataModel) parent, column, fieldsParam);
      default -> column;
    };
  }

  /** The parent was loaded with the authorization fields, so it is decided on as it stands. */
  private String readableTableColumnFields(
      SecurityContext securityContext, EntityInterface<?> table, String fieldsParam) {
    return ColumnFieldAccess.readableFields(
        viewPermissionFilter,
        securityContext,
        resourceContextFor(TABLE, table, Entity.getEntityRepository(TABLE)),
        fieldsParam);
  }

  public FieldInterface updateChildByFQN(
      UriInfo uriInfo,
      SecurityContext securityContext,
      String columnFQN,
      String entityType,
      UpdateColumn updateColumn,
      ChangeSource changeSource) {
    return submitChildUpdateByFQN(
            uriInfo, securityContext, columnFQN, entityType, updateColumn, changeSource)
        .child();
  }

  /**
   * A child update and whether it was published: when an approval workflow holds it,
   * {@code pendingChangeRequestId} names the change request and nothing was published.
   */
  public record ChildUpdate(FieldInterface child, UUID pendingChangeRequestId) {}

  /** As {@link #updateChildByFQN}, also reporting whether the update was held for approval. */
  public ChildUpdate submitChildUpdateByFQN(
      UriInfo uriInfo,
      SecurityContext securityContext,
      String columnFQN,
      String entityType,
      UpdateColumn updateColumn,
      ChangeSource changeSource) {
    Objects.requireNonNull(columnFQN, "columnFQN cannot be null");
    Objects.requireNonNull(updateColumn, "updateColumn cannot be null");

    if (columnFQN.isBlank()) {
      throw new IllegalArgumentException("columnFQN cannot be blank");
    }

    // Validate entity type first before any other processing
    ChildFieldResolver.ChildContainerSpec spec = validateEntityType(entityType);
    validateUpdateForType(spec, updateColumn);
    return updateChildByFQN(uriInfo, securityContext, columnFQN, spec, updateColumn, changeSource);
  }

  /**
   * The registry is the gate. Its message already carries the "Unsupported entity type" prefix that
   * ColumnResourceIT.test_updateColumn_entityType_validation pins.
   */
  private ChildFieldResolver.ChildContainerSpec validateEntityType(String entityType) {
    return ChildFieldResolver.specFor(entityType);
  }

  /**
   * Rejects payload fields the target type has nowhere to put, rather than accepting them and
   * silently dropping the value. dashboardDataModel is the one exception: it has always accepted
   * and ignored a constraint, and that stays as it is so existing clients do not start failing.
   */
  private void validateUpdateForType(
      ChildFieldResolver.ChildContainerSpec spec, UpdateColumn updateColumn) {
    boolean constraintRequested =
        updateColumn.getConstraint() != null
            || Boolean.TRUE.equals(updateColumn.getRemoveConstraint());
    if (constraintRequested && !CONSTRAINT_TOLERANT_TYPES.contains(spec.entityType())) {
      throw new IllegalArgumentException(
          "Column constraints are not supported for entity type " + spec.entityType());
    }
    if (updateColumn.getExtension() != null && spec.childExtensionType() == null) {
      throw new IllegalArgumentException(
          "Column extension is not supported for entity type " + spec.entityType());
    }
  }

  private String extractParentFQN(String columnFQN, String entityType) {
    try {
      return ChildFieldResolver.parentFqnOf(columnFQN, entityType);
    } catch (Exception e) {
      throw new IllegalArgumentException(
          "Invalid column FQN format: %s. Error: %s".formatted(columnFQN, e.getMessage()), e);
    }
  }

  private ChildUpdate updateChildByFQN(
      UriInfo uriInfo,
      SecurityContext securityContext,
      String columnFQN,
      ChildFieldResolver.ChildContainerSpec spec,
      UpdateColumn updateColumn,
      ChangeSource changeSource) {
    String entityType = spec.entityType();
    String parentFQN = extractParentFQN(columnFQN, entityType);
    EntityReference parentEntityRef = getParentEntityByFQN(parentFQN, entityType);
    String user = securityContext.getUserPrincipal().getName();
    EntityRepository<? extends EntityInterface<?>> repository =
        Entity.getEntityRepository(entityType);

    // Custom-property values are part of the baseline, so a value the update leaves out is removed
    // (e.g. a reference value, which the column copy loaded without the extension field lacks).
    String baselineFields =
        spec.childExtensionType() == null
            ? spec.requiredFields()
            : spec.requiredFields() + "," + FIELD_EXTENSION;
    EntityInterface<?> original =
        repository.get(
            null,
            parentEntityRef.getId(),
            repository.getFields(baselineFields),
            Include.NON_DELETED,
            false);
    EntityInterface<?> updated = deepCopy(original);
    ChildFieldResolver.ensureChildFqns(updated, entityType);

    FieldInterface child =
        ChildFieldResolver.locate(updated, entityType, columnFQN)
            .orElseThrow(
                () -> new EntityNotFoundException("Column not found: %s".formatted(columnFQN)));
    applyChildUpdates(child, updateColumn, spec);

    JsonPatch jsonPatch = JsonUtils.getJsonPatch(original, updated);
    authorizeAndPatch(securityContext, entityType, parentEntityRef, jsonPatch);
    // A null changeSource makes this identical to the 4-argument overload the two per-type write
    // paths called before consolidation (EntityRepository delegates both to the same method with
    // changeSource null), so an unattributed write stays byte-identical on the wire.
    RestUtil.PatchResponse<? extends EntityInterface<?>> patchResponse =
        repository.patch(
            uriInfo,
            parentEntityRef.getId(),
            user,
            jsonPatch,
            changeSource,
            ImpersonationContext.getImpersonatedBy());
    UUID pendingChangeRequestId = patchResponse.pendingChangeRequestId();
    // A held update published nothing; approving it records its own change.
    if (pendingChangeRequestId == null) {
      triggerParentChangeEvent(patchResponse.entity(), user);
    }

    // A published update answers with the column as written: a glossary term held back as
    // pending is not on it, whatever the request sent.
    FieldInterface written =
        pendingChangeRequestId == null
            ? ChildFieldResolver.locate(patchResponse.entity(), entityType, columnFQN).orElse(child)
            : child;
    return new ChildUpdate(written, pendingChangeRequestId);
  }

  @SuppressWarnings("unchecked")
  private EntityInterface<?> deepCopy(EntityInterface<?> original) {
    return JsonUtils.deepCopy(original, (Class<EntityInterface<?>>) original.getClass());
  }

  private void applyChildUpdates(
      FieldInterface child, UpdateColumn updateColumn, ChildFieldResolver.ChildContainerSpec spec) {
    Optional.ofNullable(updateColumn.getDisplayName())
        .ifPresent(name -> child.setDisplayName(name.trim().isEmpty() ? null : name));

    Optional.ofNullable(updateColumn.getDescription())
        .ifPresent(desc -> child.setDescription(desc.trim().isEmpty() ? null : desc));

    Optional.ofNullable(updateColumn.getTags())
        .ifPresent(tags -> child.setTags(addDerivedTags(tags)));

    if (child instanceof Column column && TABLE.equals(spec.entityType())) {
      applyConstraintUpdate(column, updateColumn);
    }
    if (child instanceof ExtensibleFieldInterface extensible) {
      applyExtensionUpdate(extensible, updateColumn, spec);
    }
  }

  private void applyExtensionUpdate(
      ExtensibleFieldInterface child,
      UpdateColumn updateColumn,
      ChildFieldResolver.ChildContainerSpec spec) {
    if (spec.childExtensionType() != null) {
      Optional.ofNullable(updateColumn.getExtension())
          .ifPresent(
              ext ->
                  child.setExtension(
                      EntityRepository.validateAndTransformExtension(
                          ext, spec.childExtensionType())));
    }
  }

  private void applyConstraintUpdate(Column column, UpdateColumn updateColumn) {
    if (Boolean.TRUE.equals(updateColumn.getRemoveConstraint())) {
      column.setConstraint(null);
    } else {
      Optional.ofNullable(updateColumn.getConstraint()).ifPresent(column::setConstraint);
    }
  }

  private void authorizeAndPatch(
      SecurityContext securityContext,
      String entityType,
      EntityReference parentEntityRef,
      JsonPatch jsonPatch) {
    OperationContext operationContext = new OperationContext(entityType, jsonPatch);
    ResourceContextInterface resourceContext =
        new ResourceContext<>(
            entityType, parentEntityRef.getId(), null, ResourceContextInterface.Operation.PATCH);
    authorizer.authorize(securityContext, operationContext, resourceContext);
  }

  private EntityReference getParentEntityByFQN(String parentFQN, String entityType) {
    EntityRepository<? extends EntityInterface<?>> repository =
        Entity.getEntityRepository(entityType);
    return repository.findByName(parentFQN, Include.NON_DELETED).getEntityReference();
  }

  private void triggerParentChangeEvent(Object parent, String user) {
    ChangeEvent changeEvent =
        entityChangeEvent(user, EventType.ENTITY_UPDATED, (EntityInterface<?>) parent);
    Entity.getCollectionDAO().changeEventDAO().insert(JsonUtils.pojoToJson(changeEvent));
  }
}
