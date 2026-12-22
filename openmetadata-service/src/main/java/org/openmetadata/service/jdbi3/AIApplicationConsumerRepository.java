package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import jakarta.json.JsonPatch;
import jakarta.json.JsonValue;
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
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.governance.approval.ApprovalGate.Edit;
import org.openmetadata.service.jdbi3.AiGovernanceDAOs.AIApplicationDAO.ApplicationUse;
import org.openmetadata.service.resources.EntityResource.ReferenceListField;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.JsonPatchUtils;

/** Application uses may also be declared directly on a model or MCP server. */
public abstract class AIApplicationConsumerRepository<T extends EntityInterface<?>>
    extends EntityRepository<T> {
  // ADR:2026-12-11-ai-asset-consumers-keep-their-declaring-side
  private static final String DIRECT_CONSUMER = "assetConsumer";
  private final ReferenceListField<T> consumers;

  protected record EntitySpec<E extends EntityInterface<?>>(
      String path, String type, Class<E> entityClass, EntityDAO<E> dao) {}

  protected record MutableFields(String patchFields, String putFields) {}

  protected AIApplicationConsumerRepository(
      EntitySpec<T> spec, MutableFields mutableFields, ReferenceListField<T> consumers) {
    super(
        spec.path(),
        spec.type(),
        spec.entityClass(),
        spec.dao(),
        mutableFields.patchFields(),
        mutableFields.putFields());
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
                        .findApplicationUses(
                            ids,
                            entityType,
                            Relationship.USES.ordinal(),
                            List.of("", DIRECT_CONSUMER)));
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
    final boolean editsConsumers = JsonUtils.extractPatchedFields(patch).contains(consumers.name());
    if (editsConsumers && !getPatchFields().contains(consumers.name())) {
      throw new BadRequestException(consumers.name() + " is derived from AI applications");
    }
    if (!actor.system() && getPatchFields().contains(consumers.name()) && readsConsumers(patch)) {
      listOrEmpty(consumers.getter().apply(original))
          .forEach(ref -> authorizeConsumer(actor, ref.getId()));
    }
  }

  // A positional operation or copy can read the stored list before the write is authorized.
  private boolean readsConsumers(final JsonPatch patch) {
    final String path = "/" + consumers.name();
    return JsonPatchUtils.readsFrom(patch, path)
        || patch.toJsonArray().stream()
            .map(JsonValue::asJsonObject)
            .anyMatch(
                op ->
                    op.getString("path", "").startsWith(path + "/")
                        || ("test".equalsIgnoreCase(op.getString("op", ""))
                            && JsonPatchUtils.isAtOrUnder(op.getString("path", ""), path)));
  }

  @Override
  protected void validatePatch(T original, T updated, JsonPatch patch) {
    super.validatePatch(original, updated, patch);
    if (JsonUtils.extractPatchedFields(patch).contains(consumers.name())) {
      final var resolved = resolveConsumers(consumers.getter().apply(updated));
      consumers.setter().accept(updated, resolved);
      final var removed = consumerIds(original);
      removed.removeAll(consumerIds(updated));
      if (!removed.isEmpty()
          && daoCollection
              .aiApplicationDAO()
              .findApplicationUses(
                  List.of(original.getId().toString()),
                  entityType,
                  Relationship.USES.ordinal(),
                  List.of(""))
              .stream()
              .anyMatch(use -> removed.contains(use.applicationId()))) {
        throw new BadRequestException("Remove an application-declared use on the AI application");
      }
    }
  }

  private static List<EntityReference> resolveConsumers(final List<EntityReference> references) {
    final var requested = listOrEmpty(references);
    if (requested.stream()
        .anyMatch(
            ref ->
                ref == null
                    || ref.getId() == null
                    || !Entity.AI_APPLICATION.equals(ref.getType()))) {
      throw new BadRequestException("Expected an aiApplication reference with an id");
    }
    final var ids = requested.stream().map(EntityReference::getId).distinct().toList();
    final var apps =
        Entity.getEntityReferencesByIds(Entity.AI_APPLICATION, ids, Include.NON_DELETED);
    if (apps.size() != ids.size()) {
      throw new BadRequestException("Unknown or deleted aiApplication reference");
    }
    return apps.stream().sorted(EntityUtil.compareEntityReference).toList();
  }

  @Override
  protected void authorizeWrite(T original, T updated, ChangeActor actor, Edit edit) {
    if (edit != null
        && edit.kind() == Edit.Kind.PATCH
        && edit.patchedFields().contains(consumers.name())) {
      final var before = consumerIds(original);
      final var after = consumerIds(updated);
      before.stream().filter(id -> !after.contains(id)).forEach(id -> authorizeConsumer(actor, id));
      after.stream().filter(id -> !before.contains(id)).forEach(id -> authorizeConsumer(actor, id));
    }
  }

  private Set<UUID> consumerIds(T asset) {
    return listOrEmpty(consumers.getter().apply(asset)).stream()
        .map(EntityReference::getId)
        .collect(Collectors.toSet());
  }

  private static void authorizeConsumer(ChangeActor actor, UUID id) {
    authorizeAuthor(
        actor,
        new OperationContext(Entity.AI_APPLICATION, MetadataOperation.VIEW_BASIC),
        new ResourceContext<>(Entity.AI_APPLICATION, id, null, Include.NON_DELETED));
  }

  protected class DirectConsumerUpdater extends EntityUpdater {
    protected DirectConsumerUpdater(T original, T updated, Operation operation) {
      super(original, updated, operation);
    }

    @Override
    protected void entitySpecificUpdate(boolean consolidatingChanges) {
      if (operation.isPatch()) {
        final List<EntityReference> added = new ArrayList<>();
        final List<EntityReference> removed = new ArrayList<>();
        if (recordListChange(
                consumers.name(),
                consumers.getter().apply(original),
                consumers.getter().apply(updated),
                added,
                removed,
                EntityUtil.entityReferenceMatch)
            && isIndexBaselinePass()) {
          storeDirectConsumers(updated.getId(), added, removed);
        }
      }
    }
  }

  private void storeDirectConsumers(
      UUID assetId, List<EntityReference> added, List<EntityReference> removed) {
    final var dao = daoCollection.relationshipDAO();
    final int uses = Relationship.USES.ordinal();
    if (!added.isEmpty()) {
      final var ids = added.stream().map(ref -> ref.getId().toString()).sorted().toList();
      if (EntityDAO.queryInChunks(ids, daoCollection.aiApplicationDAO()::lockActiveConsumers).size()
          != ids.size()) {
        throw new BadRequestException("Unknown or deleted aiApplication reference");
      }
      added.forEach(
          ref ->
              dao.insert(
                  ref.getId(),
                  assetId,
                  Entity.AI_APPLICATION,
                  entityType,
                  uses,
                  DIRECT_CONSUMER,
                  null));
    }
    removed.forEach(
        ref ->
            dao.deleteWithRelationType(
                ref.getId(), Entity.AI_APPLICATION, assetId, entityType, uses, DIRECT_CONSUMER));
  }

  @Override
  protected List<String> getFieldsHiddenFromHistory() {
    // Historical asset snapshots cannot apply the current caller's application visibility.
    return List.of(consumers.name());
  }

  @Override
  protected abstract List<String> getFieldsStrippedFromStorageJson();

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
