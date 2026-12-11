package org.openmetadata.service.jdbi3;

import jakarta.json.JsonPatch;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.jdbi3.AiGovernanceDAOs.AIApplicationDAO.ApplicationUse;
import org.openmetadata.service.resources.EntityResource.ReferenceListField;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;

/** A registry asset whose consumers are declared and versioned by AI applications. */
public abstract class AIApplicationConsumerRepository<T extends EntityInterface<?>>
    extends EntityRepository<T> {
  private final ReferenceListField<T> consumers;

  protected AIApplicationConsumerRepository(
      String path,
      String type,
      Class<T> entityClass,
      EntityDAO<T> dao,
      String patchFields,
      String putFields,
      ReferenceListField<T> consumers) {
    super(path, type, entityClass, dao, patchFields, putFields);
    this.consumers = consumers;
    fieldFetchers.put(
        consumers.name(),
        (assets, fields) -> {
          if (fields.contains(consumers.name())) {
            loadConsumers(assets, Include.NON_DELETED);
          }
        });
  }

  @Override
  public void setFields(T asset, Fields fields, RelationIncludes includes) {
    if (fields.contains(consumers.name())) {
      loadConsumers(List.of(asset), includes.getIncludeFor(consumers.name()));
    } else {
      consumers.setter().accept(asset, null);
    }
    clearLegacyConsumerChanges(asset);
  }

  @Override
  public void clearFields(T asset, Fields fields) {
    if (!fields.contains(consumers.name())) {
      consumers.setter().accept(asset, null);
    }
    clearLegacyConsumerChanges(asset);
  }

  @Override
  public void setFieldsInBulk(Fields fields, List<T> assets, ListFilter filter) {
    final Include include = filter == null ? Include.NON_DELETED : filter.getInclude();
    if (include != Include.NON_DELETED && fields.contains(consumers.name())) {
      setFieldsInBulk(
          Fields.createWithExcludedFields(fields.getFieldList(), Set.of(consumers.name())), assets);
      loadConsumers(assets, include);
    } else {
      setFieldsInBulk(fields, assets);
    }
  }

  private void loadConsumers(final List<T> assets, final Include include) {
    final List<ApplicationUse> uses =
        assets.isEmpty()
            ? List.of()
            : EntityDAO.queryInChunks(
                entityListToStrings(assets),
                ids ->
                    daoCollection
                        .aiApplicationDAO()
                        .findApplicationUses(ids, entityType, Relationship.USES.ordinal()));
    final var ids = uses.stream().map(ApplicationUse::applicationId).distinct().toList();
    final var apps =
        Entity.getEntityReferencesByIds(Entity.AI_APPLICATION, ids, include).stream()
            .collect(Collectors.toMap(EntityReference::getId, Function.identity()));
    final Map<UUID, List<EntityReference>> byAsset = new HashMap<>();
    for (final var use : uses) {
      final var app = apps.get(use.applicationId());
      if (app != null) {
        byAsset.computeIfAbsent(use.assetId(), ignored -> new ArrayList<>()).add(app);
      }
    }
    for (final T asset : assets) {
      consumers
          .setter()
          .accept(
              asset,
              byAsset.getOrDefault(asset.getId(), List.of()).stream()
                  .sorted(EntityUtil.compareEntityReference)
                  .toList());
    }
  }

  @Override
  protected void lockRowsForDelete(final List<T> assets) {
    EntityDAO.queryInChunks(
        entityListToStrings(assets), batch -> dao.lockIdsForUpdate(dao.getTableName(), batch));
  }

  @Override
  protected void authorizePatch(final T original, final JsonPatch patch, final ChangeActor actor) {
    if (JsonUtils.extractPatchedFields(patch).contains(consumers.name())) {
      throw new BadRequestException(consumers.name() + " is derived from AI applications");
    }
  }

  @Override
  protected List<String> getFieldsHiddenFromHistory() {
    // A consumer edit changes the declaring application, not the target's version.
    return List.of(consumers.name());
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of(consumers.name());
  }

  public T clearLegacyConsumerChanges(final T entity) {
    clearLegacyConsumerChanges(entity.getChangeDescription());
    clearLegacyConsumerChanges(entity.getIncrementalChangeDescription());
    return entity;
  }

  private void clearLegacyConsumerChanges(final ChangeDescription changes) {
    if (changes != null) {
      Stream.of(changes.getFieldsAdded(), changes.getFieldsUpdated(), changes.getFieldsDeleted())
          .filter(Objects::nonNull)
          .forEach(list -> list.removeIf(change -> isConsumerField(change.getName())));
      if (changes.getChangeSummary() != null) {
        changes
            .getChangeSummary()
            .getAdditionalProperties()
            .keySet()
            .removeIf(this::isConsumerField);
      }
    }
  }

  private boolean isConsumerField(final String field) {
    return field != null
        && (field.equals(consumers.name()) || field.startsWith(consumers.name() + "."));
  }
}
