package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.security.mask.PIIMasker.MASKED_VALUE;

import jakarta.json.Json;
import jakarta.json.JsonPatch;
import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.entity.ai.AISkillFile;
import org.openmetadata.schema.entity.ai.GovernanceMetadata;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.governance.approval.ApprovalGate.Edit;
import org.openmetadata.service.governance.workflows.WorkflowEventConsumer;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;
import org.openmetadata.service.resources.ai.AISkillResource;
import org.openmetadata.service.resources.ai.AISkillVisibility;
import org.openmetadata.service.resources.ai.RegistryWriteContract;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.util.EntityETag;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.ValidatorUtil;

@Repository
public class AISkillRepository extends EntityRepository<AISkill> {
  private static final String SUBMITTED_PACKAGE = "aiSkill.submittedPackage";
  private static final String PUBLISHED_PACKAGE = "aiSkill.publishedPackage";
  private static final String INSTRUCTIONS = "instructions";
  private static final String TRIGGER = "trigger";
  private static final String ALLOWED_TOOLS = "allowedTools";
  private static final String RUNTIME = "runtime";
  private static final String FILES = "files";
  private static final String SOURCE = "source";
  private static final String CONSUMERS = "usedByAgents";
  private static final String DATA_SOURCES = "dataSources";
  private static final String DEFINITION_FIELDS =
      String.join(
          ",",
          INSTRUCTIONS,
          TRIGGER,
          ALLOWED_TOOLS,
          RUNTIME,
          FILES,
          SOURCE,
          CONSUMERS,
          DATA_SOURCES);

  public AISkillRepository() {
    super(
        AISkillResource.COLLECTION_PATH,
        Entity.AI_SKILL,
        AISkill.class,
        Entity.getCollectionDAO().aiSkillDAO(),
        DEFINITION_FIELDS,
        DEFINITION_FIELDS);
    fieldFetchers.put(
        CONSUMERS, (skills, fields) -> fetchUsedByAgents(skills, fields, Include.NON_DELETED));
    fieldFetchers.put(
        DATA_SOURCES, (skills, fields) -> fetchDataSources(skills, fields, Include.NON_DELETED));
    supportsSearch = true;
    defaultEntityStatus = EntityStatus.DRAFT;
  }

  @Override
  protected void setFields(AISkill entity, Fields fields, RelationIncludes includes) {
    if (fields.contains(CONSUMERS)) {
      entity.setUsedByAgents(
          findFrom(
              entity.getId(),
              Entity.AI_SKILL,
              Relationship.USES,
              Entity.AI_APPLICATION,
              includes.getIncludeFor(CONSUMERS)));
    }
    if (fields.contains(DATA_SOURCES)) {
      entity.setDataSources(
          findTo(
              entity.getId(),
              Entity.AI_SKILL,
              Relationship.USES,
              null,
              includes.getIncludeFor(DATA_SOURCES)));
    }
  }

  @Override
  public void setFieldsInBulk(Fields fields, List<AISkill> skills, ListFilter filter) {
    if (filter == null || filter.getInclude() == Include.NON_DELETED) {
      super.setFieldsInBulk(fields, skills);
    } else if (!nullOrEmpty(skills)) {
      final var otherFields =
          Fields.createWithExcludedFields(fields.getFieldList(), Set.of(CONSUMERS, DATA_SOURCES));
      super.setFieldsInBulk(otherFields, skills);
      fetchUsedByAgents(skills, fields, filter.getInclude());
      fetchDataSources(skills, fields, filter.getInclude());
    }
  }

  private void fetchUsedByAgents(List<AISkill> skills, Fields fields, Include include) {
    if (fields.contains(CONSUMERS)) {
      final var applications =
          batchFetchToIdsOneToMany(
              skills, Relationship.USES, Entity.AI_APPLICATION, Include.NON_DELETED, include);
      for (AISkill skill : skills) {
        skill.setUsedByAgents(
            applications.getOrDefault(skill.getId(), List.of()).stream()
                .sorted(EntityUtil.compareEntityReference)
                .toList());
      }
    }
  }

  private void fetchDataSources(List<AISkill> skills, Fields fields, Include include) {
    if (fields.contains(DATA_SOURCES)) {
      final var edges =
          daoCollection
              .relationshipDAO()
              .findToBatchWithRelations(
                  entityListToStrings(skills),
                  Entity.AI_SKILL,
                  List.of(Relationship.USES.ordinal()),
                  Include.NON_DELETED);
      final var assets = resolveTargetsBySource(edges, include);
      for (AISkill skill : skills) {
        skill.setDataSources(
            assets.getOrDefault(skill.getId(), List.of()).stream()
                .sorted(EntityUtil.compareEntityReference)
                .toList());
      }
    }
  }

  @Override
  protected void clearFields(AISkill entity, Fields fields) {
    if (!fields.contains(CONSUMERS)) {
      entity.setUsedByAgents(null);
    }
    if (!fields.contains(DATA_SOURCES)) {
      entity.setDataSources(null);
    }
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of(CONSUMERS, DATA_SOURCES);
  }

  @Override
  protected void prepare(AISkill skill, boolean update) {
    if (!update) {
      requireVisibleName(skill);
    }
    final String violations = ValidatorUtil.validate(skill);
    if (violations != null) {
      throw new BadRequestException(violations);
    }
    validatePackagePaths(skill);
    final String storedSkillFqn =
        update
            ? Objects.requireNonNullElseGet(
                skill.getFullyQualifiedName(), () -> FullyQualifiedName.quoteName(skill.getName()))
            : null;
    skill.setUsedByAgents(resolveReferences(CONSUMERS, skill.getUsedByAgents(), storedSkillFqn));
    skill.setDataSources(resolveReferences(DATA_SOURCES, skill.getDataSources(), null));
  }

  @Override
  protected void authorizePatch(
      final AISkill original, final JsonPatch patch, final ChangeActor actor) {
    if (AISkillVisibility.requiresPackageRead(patch) && !actor.system()) {
      authorizePackageRead(original, actor);
    }
  }

  private static void authorizePackageRead(final AISkill original, final ChangeActor actor) {
    authorizeAuthor(
        actor,
        new OperationContext(Entity.AI_SKILL, MetadataOperation.VIEW_ALL),
        new ResourceContext<>(Entity.AI_SKILL, original.getId(), null, Include.ALL));
  }

  @Override
  protected void authorizeWrite(AISkill original, AISkill updated, ChangeActor actor, Edit edit) {
    if (edit != null
        && edit.kind() == Edit.Kind.PUT
        && MASKED_VALUE.equals(updated.getInstructions())) {
      try {
        // The same literal is valid package content for a caller who can read the Skill body.
        authorizePackageRead(original, actor);
      } catch (AuthorizationException denied) {
        updated.setInstructions(original.getInstructions());
        if (nullOrEmpty(updated.getFiles())) {
          updated.setFiles(original.getFiles());
        }
      }
    }
  }

  @Override
  protected void validatePatch(AISkill original, AISkill updated, JsonPatch patch) {
    super.validatePatch(original, updated, patch);
    RegistryWriteContract.SKILL.validatePatch(original, updated, patch);
    // prepare validates retained loaders before the common PATCH path restores immutable fields.
    updated.setFullyQualifiedName(original.getFullyQualifiedName());
  }

  private static boolean isCatalogAsset(String type) {
    return Entity.DATA_PRODUCT.equals(type)
        || (Entity.hasEntityRepository(type)
            && !Entity.isTimeSeriesEntity(type)
            && Entity.entityHasField(type, Entity.FIELD_DATA_PRODUCTS));
  }

  private static boolean allowsReference(String field, String type) {
    return CONSUMERS.equals(field) ? Entity.AI_APPLICATION.equals(type) : isCatalogAsset(type);
  }

  private List<EntityReference> resolveReferences(
      String field, List<EntityReference> references, String storedSkillFqn) {
    List<EntityReference> resolved = null;
    if (references != null) {
      final var idsByType = referenceIdsByType(field, references);
      resolved = new ArrayList<>();
      for (var entry : idsByType.entrySet()) {
        final var ids = List.copyOf(entry.getValue());
        final var found =
            CONSUMERS.equals(field)
                ? resolveLoaders(storedSkillFqn, ids)
                : Entity.getEntityReferencesByIds(entry.getKey(), ids, Include.NON_DELETED);
        if (found.size() != entry.getValue().size()) {
          throw new BadRequestException(
              "Unknown or deleted " + entry.getKey() + " reference in " + field);
        }
        resolved.addAll(found);
      }
      resolved.sort(EntityUtil.compareEntityReference);
    }
    return resolved;
  }

  private static Map<String, Set<UUID>> referenceIdsByType(
      String field, List<EntityReference> references) {
    final Map<String, Set<UUID>> idsByType = new HashMap<>();
    for (EntityReference ref : references) {
      if (ref == null
          || ref.getId() == null
          || ref.getType() == null
          || !allowsReference(field, ref.getType())) {
        throw new BadRequestException("Invalid entity reference in " + field);
      }
      if (!idsByType.computeIfAbsent(ref.getType(), ignored -> new HashSet<>()).add(ref.getId())) {
        throw new BadRequestException("Duplicate " + field + " reference: " + ref.getId());
      }
    }
    return idsByType;
  }

  private List<EntityReference> resolveLoaders(String storedSkillFqn, List<UUID> applicationIds) {
    final var applications =
        daoCollection.aiApplicationDAO().findEntitiesByIds(applicationIds, Include.NON_DELETED);
    final var unregistered =
        applications.stream().filter(AISkillRepository::isUnregistered).toList();
    if (!unregistered.isEmpty()) {
      final Set<UUID> retained = storedLoaderIds(storedSkillFqn);
      for (AIApplication application : unregistered) {
        if (!retained.contains(application.getId())) {
          throw new BadRequestException(
              "An unregistered AI application cannot load this skill: "
                  + application.getFullyQualifiedName());
        }
      }
    }
    return applications.stream().map(AIApplication::getEntityReference).toList();
  }

  private static boolean isUnregistered(AIApplication application) {
    final var metadata = application.getGovernanceMetadata();
    return metadata != null
        && metadata.getRegistrationStatus() == GovernanceMetadata.RegistrationStatus.UNREGISTERED;
  }

  private Set<UUID> storedLoaderIds(String storedSkillFqn) {
    // A collection PUT is keyed by FQN. Its mapped skill still has a freshly allocated ID here.
    return storedSkillFqn == null
        ? Set.of()
        : dao.findReferencesByFqns(List.of(storedSkillFqn), Include.ALL).stream()
            .flatMap(
                skill ->
                    findFromRecords(
                        skill.getId(), Entity.AI_SKILL, Relationship.USES, Entity.AI_APPLICATION)
                        .stream())
            .map(EntityRelationshipRecord::getId)
            .collect(Collectors.toSet());
  }

  private static void validatePackagePaths(AISkill skill) {
    final Set<String> files = new HashSet<>(Set.of("skill.md"));
    final Set<String> directories = new HashSet<>();
    for (AISkillFile file : listOrEmpty(skill.getFiles())) {
      if (file == null) {
        throw new BadRequestException("A skill file must have a path and kind.");
      }
      final String path = file.getPath().toLowerCase(Locale.ROOT);
      if (directories.contains(path) || !files.add(path)) {
        throw new BadRequestException("Conflicting skill package path: " + file.getPath());
      }
      for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1)) {
        final String directory = path.substring(0, slash);
        if (files.contains(directory)) {
          throw new BadRequestException("A skill file cannot be a directory: " + directory);
        }
        directories.add(directory);
      }
    }
  }

  /** The caller authorizes package access against the live entity before reading this release. */
  public AISkill getPublishedSkill(UUID id) {
    final String json = daoCollection.aiSkillDAO().getLivePackage(id, PUBLISHED_PACKAGE);
    if (json == null) {
      throw EntityNotFoundException.byMessage("No published AI skill package for " + id);
    }
    return JsonUtils.readValue(json, AISkill.class);
  }

  /** Live FQN hashes keyed by skill ID for the published packages on a discovery page. */
  public Map<String, String> getPublishedSkillNameHashes(List<String> ids) {
    return ids.isEmpty()
        ? Map.of()
        : daoCollection.aiSkillDAO().getLivePackageNameHashes(ids, PUBLISHED_PACKAGE);
  }

  /** Called only by the registry approval workflow, with the id and version from its trigger. */
  public boolean isCurrentPackageReview(UUID id, double eventVersion) {
    return daoCollection.aiSkillDAO().includesReviewVersion(id, SUBMITTED_PACKAGE, eventVersion);
  }

  /** Rechecks the review under the entity lock before committing the decision. */
  public Optional<AISkill> completePackageReview(
      UUID id, double eventVersion, EntityStatus decision, String reviewer) {
    return executeInTransaction(
        () -> {
          final String json =
              daoCollection.aiSkillDAO().findJsonByIdForUpdate(id, Include.NON_DELETED);
          return json == null
              ? Optional.empty()
              : decideCurrentSubmission(
                  JsonUtils.readValue(json, AISkill.class), eventVersion, decision, reviewer);
        });
  }

  private Optional<AISkill> decideCurrentSubmission(
      AISkill current, double eventVersion, EntityStatus decision, String reviewer) {
    final String json =
        daoCollection
            .entityExtensionDAO()
            .getExtensionForUpdate(current.getId(), SUBMITTED_PACKAGE);
    Optional<AISkill> result = Optional.empty();
    if (json != null && current.getEntityStatus() == EntityStatus.IN_REVIEW) {
      final AISkill submitted = JsonUtils.readValue(json, AISkill.class);
      // A catalog metadata edit can supersede a run in this review. An older run cannot decide a
      // later submission.
      if (eventVersion >= submitted.getVersion() && eventVersion <= current.getVersion()) {
        result = applyRegistryDecision(current, submitted, decision, reviewer);
      }
    }
    return result;
  }

  private Optional<AISkill> applyRegistryDecision(
      AISkill current, AISkill submitted, EntityStatus decision, String reviewer) {
    final var stage =
        Json.createPatchBuilder()
            .replace("/" + Entity.FIELD_ENTITY_STATUS, decision.value())
            .build();
    final var response =
        patch(
            null,
            current.getId(),
            reviewer,
            stage,
            null,
            EntityETag.generateWeakETag(current),
            WorkflowEventConsumer.GOVERNANCE_BOT);
    final boolean applied =
        response.status() == Response.Status.OK && response.entity().getEntityStatus() == decision;
    if (applied) {
      createAndInsertChangeEvent(
          current,
          response.entity(),
          response.entity().getChangeDescription(),
          response.changeType());
      if (decision == EntityStatus.APPROVED) {
        submitted.setEntityStatus(decision);
        daoCollection
            .entityExtensionDAO()
            .insert(
                current.getId(),
                PUBLISHED_PACKAGE,
                Entity.AI_SKILL,
                JsonUtils.pojoToJson(submitted));
      }
    }
    return applied ? Optional.of(response.entity()) : Optional.empty();
  }

  @Override
  protected <R> R executeEntityWrite(List<AISkill> entities, Supplier<R> work) {
    return executeInTransaction(work);
  }

  @Override
  protected void storeEntity(AISkill entity, boolean update) {
    storeEntityWithVersion(entity, update, null);
  }

  @Override
  protected void storeEntityWithVersion(AISkill skill, boolean update, Double expectedVersion) {
    store(skill, update, expectedVersion);
    if (update) {
      recordPackageStage(skill);
    }
  }

  @Override
  protected void updateMany(List<AISkill> skills) {
    super.updateMany(skills);
    skills.forEach(this::recordPackageStage);
  }

  private void recordPackageStage(AISkill skill) {
    final var extensions = daoCollection.entityExtensionDAO();
    final EntityStatus stage = skill.getEntityStatus();
    if (Boolean.TRUE.equals(skill.getDeleted())
        || stage == EntityStatus.ARCHIVED
        || stage == EntityStatus.DEPRECATED
        || stage == EntityStatus.UNPROCESSED) {
      extensions.delete(skill.getId(), PUBLISHED_PACKAGE);
      extensions.delete(skill.getId(), SUBMITTED_PACKAGE);
    } else if (stage != EntityStatus.IN_REVIEW) {
      extensions.delete(skill.getId(), SUBMITTED_PACKAGE);
    } else if (skill.getChangeDescription() != null
        && Stream.concat(
                skill.getChangeDescription().getFieldsAdded().stream(),
                skill.getChangeDescription().getFieldsUpdated().stream())
            .anyMatch(change -> Entity.FIELD_ENTITY_STATUS.equals(change.getName()))) {
      extensions.insert(
          skill.getId(),
          SUBMITTED_PACKAGE,
          Entity.AI_SKILL,
          JsonUtils.pojoToJson(packageAt(skill)));
    }
  }

  private static AISkill packageAt(AISkill skill) {
    return new AISkill()
        .withId(skill.getId())
        .withName(skill.getName())
        .withFullyQualifiedName(skill.getFullyQualifiedName())
        .withVersion(skill.getVersion())
        .withDisplayName(skill.getDisplayName())
        .withDescription(skill.getDescription())
        .withInstructions(skill.getInstructions())
        .withTrigger(skill.getTrigger())
        .withAllowedTools(skill.getAllowedTools())
        .withRuntime(skill.getRuntime())
        .withFiles(skill.getFiles())
        .withSource(skill.getSource());
  }

  @Override
  protected void storeRelationships(AISkill entity) {
    for (EntityReference app : listOrEmpty(entity.getUsedByAgents())) {
      addRelationship(
          app.getId(), entity.getId(), Entity.AI_APPLICATION, Entity.AI_SKILL, Relationship.USES);
    }
    for (EntityReference asset : listOrEmpty(entity.getDataSources())) {
      addRelationship(
          entity.getId(), asset.getId(), Entity.AI_SKILL, asset.getType(), Relationship.USES);
    }
  }

  @Override
  protected void clearEntitySpecificRelationshipsForMany(List<AISkill> skills) {
    final var loaderIds =
        skills.stream()
            .filter(skill -> skill.getUsedByAgents() != null)
            .map(AISkill::getId)
            .toList();
    deleteToMany(loaderIds, Entity.AI_SKILL, Relationship.USES, Entity.AI_APPLICATION);
    final var assetIds =
        skills.stream()
            .filter(skill -> skill.getDataSources() != null)
            .map(AISkill::getId)
            .toList();
    deleteFromMany(assetIds, Entity.AI_SKILL, Relationship.USES, null);
  }

  @Override
  protected EntityUpdater getUpdater(
      AISkill original, AISkill updated, Operation operation, ChangeSource changeSource) {
    return new AISkillUpdater(original, updated, operation, changeSource);
  }

  @Override
  protected EntityUpdater getUpdater(
      AISkill original,
      AISkill updated,
      Operation operation,
      ChangeSource changeSource,
      boolean useOptimisticLocking) {
    return getUpdater(original, updated, operation, changeSource);
  }

  private class AISkillUpdater extends EntityUpdater {
    AISkillUpdater(
        AISkill original, AISkill updated, Operation operation, ChangeSource changeSource) {
      super(original, updated, operation, changeSource);
      // Review tokens identify versions. Session consolidation can recycle one for different bytes.
      setUseOptimisticLocking(true);
    }

    @Override
    protected void entitySpecificUpdate(boolean consolidatingChanges) {
      updateField(INSTRUCTIONS, AISkill::getInstructions, false);
      updateField(TRIGGER, AISkill::getTrigger, false);
      updateField(ALLOWED_TOOLS, AISkill::getAllowedTools, true);
      updateField(RUNTIME, AISkill::getRuntime, false);
      updateField(FILES, AISkill::getFiles, true);
      updateField(SOURCE, AISkill::getSource, true);
      returnChangedPackageToDraft();
      if (operation.isPut() && updated.getUsedByAgents() == null) {
        updated.setUsedByAgents(original.getUsedByAgents());
      }
      if (operation.isPut() && updated.getDataSources() == null) {
        updated.setDataSources(original.getDataSources());
      }
      updateFromRelationships(
          CONSUMERS,
          Entity.AI_APPLICATION,
          original.getUsedByAgents(),
          updated.getUsedByAgents(),
          Relationship.USES,
          Entity.AI_SKILL,
          updated.getId());
      updateDataSources();
    }

    private void returnChangedPackageToDraft() {
      final EntityStatus stage = original.getEntityStatus();
      if ((stage == EntityStatus.APPROVED
              || stage == EntityStatus.IN_REVIEW
              || stage == EntityStatus.REJECTED)
          && (updated.getEntityStatus() == null || updated.getEntityStatus() == stage)
          && (Boolean.TRUE.equals(original.getDeleted())
              || !Objects.equals(
                  packageAt(original).withVersion(null), packageAt(updated).withVersion(null)))) {
        updated.setEntityStatus(EntityStatus.DRAFT);
        trackOwnStageMove();
        recordChange(Entity.FIELD_ENTITY_STATUS, stage, EntityStatus.DRAFT);
      }
    }

    private void updateDataSources() {
      final List<EntityReference> added = new ArrayList<>();
      final List<EntityReference> removed = new ArrayList<>();
      recordListChange(
          DATA_SOURCES,
          original.getDataSources(),
          updated.getDataSources(),
          added,
          removed,
          EntityUtil.entityReferenceMatch);
      for (EntityReference ref : removed) {
        deleteRelationship(
            original.getId(), Entity.AI_SKILL, ref.getId(), ref.getType(), Relationship.USES);
      }
      for (EntityReference ref : added) {
        addRelationship(
            updated.getId(), ref.getId(), Entity.AI_SKILL, ref.getType(), Relationship.USES);
      }
    }

    private <V> void updateField(String name, Function<AISkill, V> getter, boolean jsonValue) {
      compareAndUpdate(
          name, () -> recordChange(name, getter.apply(original), getter.apply(updated), jsonValue));
    }
  }
}
