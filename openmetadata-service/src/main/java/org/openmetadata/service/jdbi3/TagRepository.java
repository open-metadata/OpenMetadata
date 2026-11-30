/*
 *  Copyright 2021 Collate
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

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.Include.ALL;
import static org.openmetadata.schema.type.Include.NON_DELETED;
import static org.openmetadata.service.Entity.CLASSIFICATION;
import static org.openmetadata.service.Entity.FIELD_CERTIFICATION;
import static org.openmetadata.service.Entity.FIELD_NAME;
import static org.openmetadata.service.Entity.TAG;
import static org.openmetadata.service.search.SearchClient.GLOBAL_SEARCH_ALIAS;
import static org.openmetadata.service.search.SearchConstants.TAGS_FQN;
import static org.openmetadata.service.util.EntityUtil.entityReferenceMatch;
import static org.openmetadata.service.util.EntityUtil.getId;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.BulkAssetsRequestInterface;
import org.openmetadata.schema.api.AddTagToAssetsRequest;
import org.openmetadata.schema.entity.classification.Classification;
import org.openmetadata.schema.entity.classification.Tag;
import org.openmetadata.schema.type.ClassificationLanguage;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.ProviderType;
import org.openmetadata.schema.type.Recognizer;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.type.change.ChangeSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.schema.utils.ResultList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadCursorException;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;
import org.openmetadata.service.resources.tags.TagResource;
import org.openmetadata.service.search.DefaultInheritedFieldEntitySearch;
import org.openmetadata.service.search.InheritedFieldEntitySearch;
import org.openmetadata.service.search.InheritedFieldEntitySearch.InheritedFieldQuery;
import org.openmetadata.service.search.InheritedFieldEntitySearch.InheritedFieldResult;
import org.openmetadata.service.search.PropagationDescriptor;
import org.openmetadata.service.search.SearchIndexRetryQueue;
import org.openmetadata.service.security.PatchRequester;
import org.openmetadata.service.security.policyevaluator.PolicyConditionUpdater;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.EntityUtil.Fields;
import org.openmetadata.service.util.EntityUtil.RelationIncludes;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.PostCommitActionQueue;
import org.openmetadata.service.util.RestUtil;

@Slf4j
public class TagRepository extends EntityRepository<Tag> {
  private static final String PREDEFINED_RECOGNIZER_TYPE = "predefined";
  private static final String SUPPORTED_LANGUAGE = "supportedLanguage";
  private InheritedFieldEntitySearch inheritedFieldEntitySearch;

  public TagRepository() {
    this(true);
  }

  protected TagRepository(boolean registerEntity) {
    super(
        TagResource.TAG_COLLECTION_PATH,
        Entity.TAG,
        Tag.class,
        Entity.getCollectionDAO().tagDAO(),
        "",
        "",
        Set.of(),
        registerEntity);
    supportsSearch = true;
    renameAllowed = true;
    onlyReviewersDeleteInReview = true;
    approvalTaskReviewsEntityStatus = true;

    // Initialize inherited field search
    if (searchRepository != null) {
      inheritedFieldEntitySearch = new DefaultInheritedFieldEntitySearch(searchRepository);
    }
  }

  @Override
  public List<PropagationDescriptor> getSearchPropagationDescriptors() {
    List<PropagationDescriptor> descriptors =
        new ArrayList<>(super.getSearchPropagationDescriptors());
    descriptors.add(
        new PropagationDescriptor(
            FIELD_NAME, PropagationDescriptor.PropagationType.SIMPLE_VALUE, null));
    descriptors.add(
        new PropagationDescriptor(
            FIELD_CERTIFICATION, PropagationDescriptor.PropagationType.SIMPLE_VALUE, null));
    // Tag labels on assets carry a copy of the tag's style; propagateToRelatedEntities refreshes
    // it.
    descriptors.add(
        new PropagationDescriptor(
            Entity.FIELD_STYLE, PropagationDescriptor.PropagationType.EXTERNAL_HANDLER, null));
    return descriptors;
  }

  public ResultList<EntityReference> getTagAssets(UUID tagId, int limit, int offset) {
    return getTagAssets(tagId, limit, offset, null);
  }

  /** The assets, left out where {@code caller}'s search access policies deny them. */
  public ResultList<EntityReference> getTagAssets(
      UUID tagId, int limit, int offset, SubjectContext caller) {
    Tag tag = get(null, tagId, getFields("id,fullyQualifiedName"));

    if (inheritedFieldEntitySearch == null) {
      LOG.warn("Search is unavailable for tag assets. Returning empty list.");
      return new ResultList<>(new ArrayList<>(), null, null, 0);
    }

    InheritedFieldQuery query =
        InheritedFieldQuery.forTag(tag.getFullyQualifiedName(), offset, limit).forCaller(caller);

    InheritedFieldResult result =
        inheritedFieldEntitySearch.getEntitiesForField(
            query,
            () -> {
              LOG.warn(
                  "Search fallback for tag {} assets. Returning empty list.",
                  tag.getFullyQualifiedName());
              return new InheritedFieldResult(new ArrayList<>(), 0);
            });

    return new ResultList<>(result.entities(), null, null, result.total());
  }

  public ResultList<EntityReference> getTagAssetsByName(String tagName, int limit, int offset) {
    return getTagAssetsByName(tagName, limit, offset, null);
  }

  public ResultList<EntityReference> getTagAssetsByName(
      String tagName, int limit, int offset, SubjectContext caller) {
    Tag tag = getByName(null, tagName, getFields("id,fullyQualifiedName"));
    return getTagAssets(tag.getId(), limit, offset, caller);
  }

  /** Each tag's asset count, leaving out assets {@code caller}'s search access policies deny. */
  public Map<String, Integer> getAllTagsWithAssetsCount(SubjectContext caller) {
    if (inheritedFieldEntitySearch == null) {
      LOG.warn("Search unavailable for tag asset counts");
      return new HashMap<>();
    }

    List<Tag> allTags = listAll(getFields("fullyQualifiedName"), new ListFilter(null));
    Map<String, Integer> tagAssetCounts = new LinkedHashMap<>();

    for (Tag tag : allTags) {
      InheritedFieldQuery query =
          InheritedFieldQuery.forTag(tag.getFullyQualifiedName(), 0, 0).forCaller(caller);

      Integer count =
          inheritedFieldEntitySearch.getCountForField(
              query,
              () -> {
                LOG.warn(
                    "Search fallback for tag {} asset count. Returning 0.",
                    tag.getFullyQualifiedName());
                return 0;
              });

      tagAssetCounts.put(tag.getFullyQualifiedName(), count);
    }

    return tagAssetCounts;
  }

  @Override
  public void prepare(Tag entity, boolean update) {
    // Validate parent term
    EntityReference parentTerm = Entity.getEntityReference(entity.getParent(), NON_DELETED);
    entity.setParent(parentTerm);

    // Validate Classification
    EntityReference classification =
        Entity.getEntityReference(entity.getClassification(), NON_DELETED);
    entity.setClassification(classification);
    // The FQN follows the parent, so a parent from another classification would place the tag
    // there while the request was authorized against the classification it names.
    if (parentTerm != null
        && !FullyQualifiedName.isParent(
            parentTerm.getFullyQualifiedName(), classification.getFullyQualifiedName())) {
      throw new IllegalArgumentException(
          "A tag's parent must belong to the tag's classification "
              + classification.getFullyQualifiedName());
    }

    // Validate recognizers
    if (entity.getRecognizers() != null) {
      for (org.openmetadata.schema.type.Recognizer recognizer : entity.getRecognizers()) {
        prepareRecognizer(recognizer);
        validateRecognizer(recognizer);
        // Updates check only new or edited recognizers, in TagUpdater
        if (!update) {
          validateSupportedLanguage(recognizer);
        }
      }
    }
  }

  private void prepareRecognizer(org.openmetadata.schema.type.Recognizer recognizer) {
    if (recognizer.getId() == null) {
      recognizer.setId(UUID.randomUUID());
    }
  }

  private void validateRecognizer(org.openmetadata.schema.type.Recognizer recognizer) {
    if (recognizer.getRecognizerConfig() == null) {
      throw new IllegalArgumentException("recognizerConfig is required");
    }

    if (recognizer.getConfidenceThreshold() != null) {
      double threshold = recognizer.getConfidenceThreshold();
      if (threshold < 0.0 || threshold > 1.0) {
        throw new IllegalArgumentException("confidenceThreshold must be between 0.0 and 1.0");
      }
    }

    if (recognizer.getId() == null) {
      throw new IllegalArgumentException("Can't create recognizer without an ID");
    }
  }

  /**
   * The ingestion client's Tag model requires a valid supportedLanguage on every recognizer type
   * but predefined, where it may be omitted; a tag it cannot parse is skipped by
   * auto-classification while the run passes.
   */
  static void validateSupportedLanguage(Recognizer recognizer) {
    JsonNode config = JsonUtils.valueToTree(recognizer.getRecognizerConfig());
    JsonNode language = config.path(SUPPORTED_LANGUAGE);
    boolean languageOmitted =
        PREDEFINED_RECOGNIZER_TYPE.equals(config.path("type").asText())
            && (language.isMissingNode() || language.isNull());
    boolean languageValid =
        Arrays.stream(ClassificationLanguage.values())
            .anyMatch(l -> l.value().equals(language.asText()));
    if (!languageOmitted && !languageValid) {
      throw new IllegalArgumentException(
          String.format(
              "Recognizer '%s' must set recognizerConfig.%s to a supported language",
              recognizer.getName(), SUPPORTED_LANGUAGE));
    }
  }

  /**
   * Heals seeded tags by name and restores their provider. NonSensitive additionally upgrades the
   * exact released date pair and preserves deliberate absence of its affected default slots.
   */
  public void reconcileSeededTags(List<Tag> seedTags) {
    for (Tag seedTag : listOrEmpty(seedTags)) {
      try {
        if ("PII.NonSensitive".equals(seedTag.getFullyQualifiedName())) {
          final Tag locator = findByNameOrNull(seedTag.getFullyQualifiedName(), ALL);
          if (locator != null) {
            reconcilePersonalDateTag(seedTag, locator.getId());
          }
        } else {
          reconcileSeededTag(seedTag);
        }
      } catch (Exception e) {
        LOG.warn("Failed to reconcile seeded tag {}", seedTag.getFullyQualifiedName(), e);
      }
    }
  }

  /** Raw JSON is required here to preserve absent fields, own flags and feedback exactly. */
  protected final void reconcilePersonalDateTag(Tag seedTag, UUID id) {
    boolean finished = false;
    for (int attempt = 0; attempt < 2 && !finished; attempt++) {
      finished = executeInTransaction(() -> reconcilePersonalDateAttempt(seedTag, id));
    }
    if (!finished) {
      LOG.warn("Personal-date defaults skipped: conflict for {}", seedTag.getFullyQualifiedName());
    }
  }

  private boolean reconcilePersonalDateAttempt(Tag seedTag, UUID id) {
    final String snapshot = dao.findJsonByIdForUpdate(id, NON_DELETED);
    boolean finished = true;
    if (snapshot != null) {
      final JsonNode parsed = JsonUtils.readTree(snapshot);
      if (parsed instanceof ObjectNode raw && isLiveSeedRow(raw, seedTag, id)) {
        final TagPersonalDateUpgrade.Result transition = TagPersonalDateUpgrade.apply(raw);
        final ObjectNode updated = transition.tag();
        healUnrelatedPersonalDateDefaults(updated, seedTag);
        if (!updated.equals(raw)) {
          finished = persistPersonalDateDefaults(seedTag, id, snapshot, updated);
        }
        if (finished) {
          logPersonalDateTransition(seedTag, transition.reason());
        }
      }
    }
    return finished;
  }

  private boolean isLiveSeedRow(ObjectNode raw, Tag seedTag, UUID id) {
    return !raw.path("deleted").asBoolean(false)
        && id.toString().equals(raw.path("id").asText())
        && seedTag.getFullyQualifiedName().equals(raw.path("fullyQualifiedName").asText());
  }

  private void healUnrelatedPersonalDateDefaults(ObjectNode updated, Tag seedTag) {
    final JsonNode existing = updated.path("recognizers");
    if (existing.isArray() || existing.isMissingNode() || existing.isNull()) {
      final Set<String> names = new HashSet<>();
      existing.forEach(entry -> names.add(entry.path("name").asText()));
      final List<Recognizer> missing =
          systemRecognizers(seedTag).stream()
              .filter(entry -> !TagPersonalDateUpgrade.AFFECTED_NAMES.contains(entry.getName()))
              .filter(entry -> !names.contains(entry.getName()))
              .toList();
      if (!missing.isEmpty()) {
        final ArrayNode entries =
            existing.isArray() ? (ArrayNode) existing : updated.putArray("recognizers");
        missing.forEach(
            entry ->
                entries.add(
                    JsonUtils.valueToTree(
                        JsonUtils.deepCopy(entry, Recognizer.class).withId(UUID.randomUUID()))));
      }
    }
    if (seedTag.getProvider() != null) {
      updated.set("provider", JsonUtils.valueToTree(seedTag.getProvider()));
    }
  }

  private boolean persistPersonalDateDefaults(
      Tag seedTag, UUID id, String snapshot, ObjectNode updated) {
    final String fqn = seedTag.getFullyQualifiedName();
    final boolean committed =
        dao.updateIfMatches(
                dao.getTableName(),
                dao.getNameHashColumn(),
                fqn,
                id.toString(),
                JsonUtils.pojoToJson(updated),
                snapshot)
            == 1;
    if (committed) {
      invalidateCacheForEntity(TAG, id, fqn);
      final EntityReference locator =
          new EntityReference().withType(TAG).withId(id).withFullyQualifiedName(fqn);
      PostCommitActionQueue.runOrDefer(() -> refreshPersonalDateSearch(locator));
    }
    return committed;
  }

  private void refreshPersonalDateSearch(EntityReference locator) {
    try {
      if (getSearchRepository() == null) {
        throw new IllegalStateException("Search repository unavailable during seed reconciliation");
      }
      getSearchRepository().updateEntity(locator);
    } catch (RuntimeException e) {
      LOG.warn(
          "Personal-date search synchronization outstanding for {}; inspect search retry queue and repair before rollout",
          locator.getFullyQualifiedName(),
          e);
      SearchIndexRetryQueue.enqueue(
          locator.getId().toString(),
          locator.getFullyQualifiedName(),
          TAG,
          SearchIndexRetryQueue.failureReason("personal-date-default-upgrade", e));
    }
  }

  private void logPersonalDateTransition(Tag seedTag, String reason) {
    if ("mixed_version_default_collision".equals(reason)) {
      LOG.warn(
          "Personal-date defaults skipped for {}: {}; stop old servers and repair conflicting defaults explicitly; no rules deleted",
          seedTag.getFullyQualifiedName(),
          reason);
    } else {
      LOG.info("Personal-date defaults for {}: {}", seedTag.getFullyQualifiedName(), reason);
    }
  }

  private void reconcileSeededTag(Tag seedTag) {
    // A Tag missing altogether was just created from this same seed by initializeEntity()
    Tag stored = findByNameOrNull(seedTag.getFullyQualifiedName(), ALL);
    if (stored == null) {
      return;
    }

    List<Recognizer> seeded = systemRecognizers(seedTag);
    List<Recognizer> missing = missingSystemRecognizers(stored.getRecognizers(), seeded);
    // CreateTag defaults provider to user, so any PUT that omits it downgrades a seeded Tag - and a
    // Tag that is no longer system provided is no longer protected from deletion
    boolean providerDrifted =
        seedTag.getProvider() != null && !seedTag.getProvider().equals(stored.getProvider());
    if (missing.isEmpty() && !providerDrifted) {
      return;
    }

    if (!missing.isEmpty()) {
      appendRecognizers(stored, seedTag, missing, seeded.size());
    }
    if (providerDrifted) {
      stored.setProvider(seedTag.getProvider());
    }
    store(stored, true);
    LOG.info(
        "Reconciled seeded tag {}: provider={}, recognizers re-added={}",
        stored.getFullyQualifiedName(),
        stored.getProvider(),
        missing.stream().map(Recognizer::getName).toList());
  }

  private List<Recognizer> systemRecognizers(Tag seedTag) {
    return listOrEmpty(seedTag.getRecognizers()).stream()
        .filter(recognizer -> Boolean.TRUE.equals(recognizer.getIsSystemDefault()))
        .toList();
  }

  private void appendRecognizers(
      Tag stored, Tag seedTag, List<Recognizer> missing, int seededCount) {
    List<Recognizer> merged = new ArrayList<>(listOrEmpty(stored.getRecognizers()));
    merged.addAll(missing);
    stored.setRecognizers(merged);
    restoreAutoClassification(stored, seedTag, missing.size() == seededCount);
  }

  /** Seeded recognizers absent from {@code stored}, copied so the seed list stays reusable. */
  protected List<Recognizer> missingSystemRecognizers(
      List<Recognizer> stored, List<Recognizer> seeded) {
    Set<String> storedNames =
        listOrEmpty(stored).stream().map(Recognizer::getName).collect(Collectors.toSet());
    return seeded.stream()
        .filter(recognizer -> !storedNames.contains(recognizer.getName()))
        .map(recognizer -> JsonUtils.deepCopy(recognizer, Recognizer.class))
        .map(recognizer -> recognizer.withId(UUID.randomUUID()))
        .toList();
  }

  /**
   * Recognizers are inert while autoClassificationEnabled is false, so a Tag that lost every seeded
   * recognizer - the signature of a wipe - gets its flags back too. One merely short a newly shipped
   * recognizer keeps whatever the user configured.
   */
  private void restoreAutoClassification(Tag stored, Tag seedTag, boolean lostEverySeeded) {
    if (!lostEverySeeded || !Boolean.TRUE.equals(seedTag.getAutoClassificationEnabled())) {
      return;
    }
    stored.setAutoClassificationEnabled(true);
    stored.setAutoClassificationPriority(seedTag.getAutoClassificationPriority());
  }

  @Override
  public void setInheritedFields(Tag tag, Fields fields) {
    if (tag.getClassification() == null || tag.getClassification().getId() == null) {
      return;
    }

    try {
      Classification parent =
          Entity.getEntity(
              CLASSIFICATION, tag.getClassification().getId(), "owners,domains,reviewers", ALL);
      if (parent.getDisabled() != null && parent.getDisabled()) {
        tag.setDisabled(true);
      }
      inheritOwners(tag, fields, parent);
      inheritDomains(tag, fields, parent);
      inheritReviewers(tag, fields, parent);
    } catch (Exception e) {
      LOG.debug(
          "Failed to get classification {} for tag {}: {}",
          tag.getClassification().getId(),
          tag.getId(),
          e.getMessage());
    }
  }

  @Override
  public void setInheritedFields(List<Tag> tags, Fields fields) {
    if (tags == null || tags.isEmpty()) {
      return;
    }

    Set<UUID> classificationIds =
        tags.stream()
            .map(Tag::getClassification)
            .filter(Objects::nonNull)
            .map(EntityReference::getId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());

    if (classificationIds.isEmpty()) {
      return;
    }

    ClassificationRepository classificationRepository =
        (ClassificationRepository) Entity.getEntityRepository(CLASSIFICATION);
    List<Classification> classifications =
        classificationRepository
            .getDao()
            .findEntitiesByIds(new ArrayList<>(classificationIds), ALL);

    classificationRepository.setFieldsInBulk(
        new Fields(Set.of("owners", "domains", "reviewers")), classifications);

    Map<UUID, Classification> classificationMap =
        classifications.stream().collect(Collectors.toMap(Classification::getId, c -> c));

    for (Tag tag : tags) {
      if (tag.getClassification() != null && tag.getClassification().getId() != null) {
        Classification classification = classificationMap.get(tag.getClassification().getId());
        if (classification != null) {
          if (classification.getDisabled() != null && classification.getDisabled()) {
            tag.setDisabled(true);
          }
          inheritOwners(tag, fields, classification);
          inheritDomains(tag, fields, classification);
          inheritReviewers(tag, fields, classification);
        }
      }
    }
  }

  @Override
  public void storeEntity(Tag tag, boolean update) {
    // setInheritedFields() sets disabled=true on the in-memory Tag whenever the parent
    // Classification is disabled. That inherited value must never be persisted: once it is
    // stored, re-enabling the Classification can no longer clear it and the Tag stays disabled
    // forever.
    //
    // Leave the Tag holding its own flag afterwards rather than restoring the effective value.
    // The entity is cached after this returns, so restoring would write the inherited true into
    // the cache while the row holds false - the read then reports a Tag that is disabled with an
    // enabled Classification, which is the very state this guard exists to prevent. It only
    // shows up with a distributed cache, because an L1-only entry is invalidated on write and
    // reloaded from the row. Restoring is also unnecessary: inheritance is re-applied on the way
    // out, so the write response still reports the effective value.
    tag.setDisabled(getOwnDisabled(tag, update, tag.getDisabled()));
    store(tag, update);
  }

  /**
   * Returns the Tag's own {@code disabled} setting, with any value inherited from a disabled parent
   * Classification removed. While the parent Classification is disabled the Tag always reads as
   * disabled, so a user cannot express "disable this Tag individually" during that window - the
   * stored value is therefore authoritative.
   */
  private Boolean getOwnDisabled(Tag tag, boolean update, Boolean effectiveDisabled) {
    Boolean ownDisabled = effectiveDisabled;
    if (Boolean.TRUE.equals(effectiveDisabled) && isParentClassificationDisabled(tag)) {
      ownDisabled = update ? getStoredDisabled(tag.getId()) : Boolean.FALSE;
    }
    return ownDisabled;
  }

  private Boolean getStoredDisabled(UUID tagId) {
    Boolean storedDisabled = Boolean.FALSE;
    try {
      storedDisabled = dao.findEntityById(tagId, ALL).getDisabled();
    } catch (EntityNotFoundException e) {
      LOG.debug("Tag {} not found while reading its stored disabled flag", tagId, e);
    }
    return storedDisabled;
  }

  private boolean isParentClassificationDisabled(Tag tag) {
    boolean isDisabled = false;
    EntityReference classificationRef = tag.getClassification();
    if (classificationRef != null && classificationRef.getId() != null) {
      try {
        Classification classification =
            Entity.getEntity(CLASSIFICATION, classificationRef.getId(), "", ALL, false);
        isDisabled = Boolean.TRUE.equals(classification.getDisabled());
      } catch (EntityNotFoundException e) {
        LOG.debug(
            "Classification {} not found while checking the disabled flag of tag {}",
            classificationRef.getId(),
            tag.getId(),
            e);
      }
    }
    return isDisabled;
  }

  @Override
  protected List<String> getFieldsStrippedFromStorageJson() {
    return List.of("classification", "parent");
  }

  @Override
  public void storeEntities(List<Tag> entities) {
    // Today every caller of this bulk path is create-only and applies setInheritedFields() after
    // the store, so no inherited value can be present here. Strip it anyway: a future bulk update
    // path would otherwise silently persist it and strand the Tags, which is the exact failure
    // storeEntity() guards against. Tags are almost never created disabled, so the guard costs
    // nothing on the common path.
    entities.forEach(this::clearInheritedDisabled);
    storeMany(entities);
  }

  private void clearInheritedDisabled(Tag tag) {
    if (Boolean.TRUE.equals(tag.getDisabled()) && isParentClassificationDisabled(tag)) {
      tag.setDisabled(Boolean.FALSE);
    }
  }

  @Override
  public void restorePatchAttributes(Tag original, Tag updated) {
    super.restorePatchAttributes(original, updated);
    updated.setChildren(original.getChildren());
  }

  @Override
  protected void clearEntitySpecificRelationshipsForMany(List<Tag> entities) {
    if (entities.isEmpty()) return;
    List<UUID> ids = entities.stream().map(Tag::getId).toList();
    deleteToMany(ids, Entity.TAG, Relationship.CONTAINS, Entity.CLASSIFICATION);
    deleteToMany(ids, Entity.TAG, Relationship.CONTAINS, Entity.TAG);
  }

  @Override
  public void storeRelationships(Tag entity) {
    addClassificationRelationship(entity);
    addParentRelationship(entity);
  }

  @Override
  protected Set<String> getNestedFqnEntityTypes() {
    return Set.of(TAG);
  }

  @Override
  public void setFullyQualifiedName(Tag tag) {
    if (tag.getParent() == null) {
      tag.setFullyQualifiedName(
          FullyQualifiedName.build(tag.getClassification().getFullyQualifiedName(), tag.getName()));
    } else {
      tag.setFullyQualifiedName(
          FullyQualifiedName.add(tag.getParent().getFullyQualifiedName(), tag.getName()));
    }
  }

  @Override
  public BulkOperationResult bulkAddAndValidateTagsToAssets(
      UUID entityId, BulkAssetsRequestInterface request, PatchRequester requester) {
    return AssetTagLabelService.addToAssets(assetsRequest(entityId, request, requester));
  }

  @Override
  public BulkOperationResult bulkRemoveAndValidateTagsToAssets(
      UUID entityId, BulkAssetsRequestInterface request, PatchRequester requester) {
    return AssetTagLabelService.removeFromAssets(assetsRequest(entityId, request, requester));
  }

  private AssetTagLabelService.Request assetsRequest(
      UUID tagId, BulkAssetsRequestInterface request, PatchRequester requester) {
    Tag tag = get(null, tagId, getFields("id"));
    TagLabel label = EntityUtil.toTagLabel(tag);
    boolean dryRun = Boolean.TRUE.equals(((AddTagToAssetsRequest) request).getDryRun());
    return new AssetTagLabelService.Request(label, request.getAssets(), dryRun, requester);
  }

  @Override
  public EntityRepository<Tag>.EntityUpdater getUpdater(
      Tag original, Tag updated, Operation operation, ChangeSource changeSource) {
    return new TagUpdater(original, updated, operation);
  }

  @Override
  public void entityRelationshipReindex(Tag original, Tag updated) {
    super.entityRelationshipReindex(original, updated);
    if (!Objects.equals(original.getFullyQualifiedName(), updated.getFullyQualifiedName())
        || !Objects.equals(original.getDisplayName(), updated.getDisplayName())) {
      EntityReference originalRef = original.getEntityReference();
      searchRepository.deferIfFlushScopeActive(
          () -> searchRepository.getSearchClient().reindexAcrossIndices("tags.tagFQN", originalRef),
          "reindexAcrossIndices",
          originalRef.getId() != null ? originalRef.getId().toString() : null,
          originalRef.getFullyQualifiedName(),
          TAG);
    }
  }

  @Override
  protected void postDelete(Tag entity, boolean hardDelete) {
    super.postDelete(entity, hardDelete);
    // Cleanup all the tag labels using this tag
    daoCollection
        .tagUsageDAO()
        .deleteTagLabels(TagSource.CLASSIFICATION.ordinal(), entity.getFullyQualifiedName());

    // Remove this tag from policy rule conditions
    PolicyConditionUpdater.updateAllPolicyConditions(
        condition ->
            PolicyConditionUpdater.removeFromCondition(
                condition, entity.getFullyQualifiedName(), PolicyConditionUpdater.TAG_FUNCTIONS));
  }

  @Override
  public void setFields(Tag tag, Fields fields, RelationIncludes relationIncludes) {
    tag.withClassification(getClassification(tag)).withParent(getParent(tag));
    if (fields.contains("usageCount")) {
      tag.withUsageCount(getUsageCount(tag));
    }
  }

  @Override
  public void setFieldsInBulk(Fields fields, List<Tag> entities) {
    if (entities == null || entities.isEmpty()) {
      return;
    }

    // Batch fetch classifications and parents for all tags
    var classificationsMap = batchFetchClassifications(entities);
    var parentsMap = batchFetchParents(entities);

    // Set default fields (classification and parent) for all entities first
    entities.forEach(
        entity ->
            entity
                .withClassification(classificationsMap.get(entity.getId()))
                .withParent(parentsMap.get(entity.getId())));

    // Batch fetch usage counts if requested
    if (fields.contains("usageCount")) {
      var usageCountMap = batchFetchUsageCounts(entities);
      entities.forEach(
          entity ->
              entity.withUsageCount(usageCountMap.getOrDefault(entity.getFullyQualifiedName(), 0)));
    }

    // Process other fields using the standard bulk processing
    fetchAndSetFields(entities, fields);
    setInheritedFields(entities, fields);
    entities.forEach(entity -> clearFieldsInternal(entity, fields));
  }

  private Map<UUID, EntityReference> batchFetchClassifications(List<Tag> tags) {
    // Classification -> CONTAINS -> Tag relationship
    // We need to find classifications that contain these tags
    if (tags == null || tags.isEmpty()) {
      return Map.of();
    }

    var entityIds = tags.stream().map(e -> e.getId().toString()).toList();

    // Find all CONTAINS relationships where tags are on the "to" side and from entity is
    // CLASSIFICATION
    var records =
        daoCollection
            .relationshipDAO()
            .findFromBatch(
                entityIds, Relationship.CONTAINS.ordinal(), Entity.CLASSIFICATION, NON_DELETED);

    if (records.isEmpty()) {
      return Map.of();
    }

    // Get unique classification IDs and batch fetch references
    var classificationIds =
        records.stream().map(r -> UUID.fromString(r.getFromId())).distinct().toList();

    var classificationRefs =
        Entity.getEntityReferencesByIds(Entity.CLASSIFICATION, classificationIds, NON_DELETED);
    var idToRefMap =
        classificationRefs.stream()
            .collect(Collectors.toMap(ref -> ref.getId().toString(), ref -> ref));

    // A restore brings back a classification's tags before the classification itself, so a tag
    // can still point at a deleted one here; toMap rejects the null that lookup returns.
    return records.stream()
        .filter(r -> idToRefMap.containsKey(r.getFromId()))
        .collect(
            Collectors.toMap(
                r -> UUID.fromString(r.getToId()),
                r -> idToRefMap.get(r.getFromId()),
                (existing, replacement) -> existing // In case of duplicates, keep first
                ));
  }

  private Map<UUID, EntityReference> batchFetchParents(List<Tag> tags) {
    // Parent Tag -> CONTAINS -> Child Tag relationship
    if (tags == null || tags.isEmpty()) {
      return Map.of();
    }

    var entityIds = tags.stream().map(e -> e.getId().toString()).toList();

    // For parent tags, we need to find where current tags are the "to" side of CONTAINS
    // relationship
    var records =
        daoCollection
            .relationshipDAO()
            .findFromBatch(entityIds, Relationship.CONTAINS.ordinal(), TAG, NON_DELETED);

    if (records.isEmpty()) {
      return Map.of();
    }

    // Get unique parent IDs and batch fetch references
    var parentIds = records.stream().map(r -> UUID.fromString(r.getFromId())).distinct().toList();

    var parentRefs = Entity.getEntityReferencesByIds(TAG, parentIds, NON_DELETED);
    var idToRefMap =
        parentRefs.stream().collect(Collectors.toMap(ref -> ref.getId().toString(), ref -> ref));

    // Map tags to their parents
    return records.stream()
        .collect(
            Collectors.toMap(
                r -> UUID.fromString(r.getToId()),
                r -> idToRefMap.get(r.getFromId()),
                (existing, replacement) -> existing))
        .entrySet()
        .stream()
        .filter(e -> e.getValue() != null)
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  private Map<String, Integer> batchFetchUsageCounts(List<Tag> tags) {
    if (tags == null || tags.isEmpty()) {
      return Map.of();
    }
    List<String> tagFQNs = tags.stream().map(Tag::getFullyQualifiedName).toList();
    return daoCollection
        .tagUsageDAO()
        .getTagCountsBulk(TagSource.CLASSIFICATION.ordinal(), tagFQNs);
  }

  @Override
  public void clearFields(Tag tag, Fields fields) {
    tag.withUsageCount(fields.contains("usageCount") ? tag.getUsageCount() : null);
  }

  private Integer getUsageCount(Tag tag) {
    return tag.getUsageCount() != null
        ? tag.getUsageCount()
        : daoCollection
            .tagUsageDAO()
            .getTagCount(TagSource.CLASSIFICATION.ordinal(), tag.getFullyQualifiedName());
  }

  private EntityReference getClassification(Tag tag) {
    return getFromEntityRef(tag.getId(), Relationship.CONTAINS, Entity.CLASSIFICATION, true);
  }

  private void addClassificationRelationship(Tag term) {
    addRelationship(
        term.getClassification().getId(),
        term.getId(),
        Entity.CLASSIFICATION,
        TAG,
        Relationship.CONTAINS);
  }

  private void addParentRelationship(Tag term) {
    if (term.getParent() != null) {
      addRelationship(term.getParent().getId(), term.getId(), TAG, TAG, Relationship.CONTAINS);
    }
  }

  public class TagUpdater extends EntityUpdater {
    private boolean renameProcessed = false;

    public TagUpdater(Tag original, Tag updated, Operation operation) {
      super(original, updated, operation);
    }

    @Override
    protected void resetForRetryAttempt() {
      renameProcessed = false;
    }

    @Transaction
    @Override
    public void entitySpecificUpdate(boolean consolidatingChanges) {
      restrictSystemProviderChange(updated::setProvider);
      preserveRecognizerConfigOnPut();
      validateChangedRecognizers();
      compareAndUpdate("mutuallyExclusive", this::run);
      compareAndUpdate(
          "disabled",
          () -> recordChange("disabled", original.getDisabled(), updated.getDisabled()));
      compareAndUpdate(
          "recognizers",
          () ->
              recordChange(
                  "recognizers", original.getRecognizers(), updated.getRecognizers(), true));
      compareAndUpdate(
          "autoClassificationEnabled",
          () ->
              recordChange(
                  "autoClassificationEnabled",
                  original.getAutoClassificationEnabled(),
                  updated.getAutoClassificationEnabled()));
      compareAndUpdate(
          "autoClassificationPriority",
          () ->
              recordChange(
                  "autoClassificationPriority",
                  original.getAutoClassificationPriority(),
                  updated.getAutoClassificationPriority()));
      compareAndUpdateAny(() -> updateNameAndParent(updated), "name", "parent", "classification");
    }

    // CreateTag defaults recognizers to empty and autoClassificationEnabled to false, so a PUT
    // that never mentions them is indistinguishable from one clearing them. Clear via PATCH.
    private void preserveRecognizerConfigOnPut() {
      if (operation != Operation.PUT || !nullOrEmpty(updated.getRecognizers())) {
        return;
      }
      updated.setRecognizers(original.getRecognizers());
      updated.setAutoClassificationEnabled(original.getAutoClassificationEnabled());
      updated.setAutoClassificationPriority(original.getAutoClassificationPriority());
    }

    // Holding only new or edited recognizer configs to the language rule keeps a tag stored before
    // it editable, including by recognizer feedback that patches the whole tag. Configs are
    // matched by value because a PUT may resend recognizers without their ids.
    private void validateChangedRecognizers() {
      Set<JsonNode> stored =
          listOrEmpty(original.getRecognizers()).stream()
              .map(r -> JsonUtils.valueToTree(r.getRecognizerConfig()))
              .collect(Collectors.toSet());
      listOrEmpty(updated.getRecognizers()).stream()
          .filter(r -> !stored.contains(JsonUtils.valueToTree(r.getRecognizerConfig())))
          .forEach(TagRepository::validateSupportedLanguage);
    }

    /**
     * Handle name and parent changes together using getOriginalFqn() for correct FQN tracking.
     */
    public void updateNameAndParent(Tag updated) {
      // Use getOriginalFqn() which was captured at EntityUpdater construction time.
      String oldFqn = getOriginalFqn();
      setFullyQualifiedName(updated);
      String newFqn = updated.getFullyQualifiedName();

      // Check if this is a name change
      String[] oldParts = FullyQualifiedName.split(oldFqn);
      String oldTagName = oldParts.length > 0 ? oldParts[oldParts.length - 1] : "";
      boolean nameChanged = !oldTagName.equals(updated.getName());

      // Check for parent/classification changes
      UUID oldParentId = getId(original.getParent());
      UUID newParentId = getId(updated.getParent());
      boolean parentChanged = !Objects.equals(oldParentId, newParentId);

      UUID oldCategoryId = getId(original.getClassification());
      UUID newCategoryId = getId(updated.getClassification());
      boolean classificationChanged = !Objects.equals(oldCategoryId, newCategoryId);

      boolean fqnChanged = !oldFqn.equals(newFqn);

      if (fqnChanged && !renameProcessed) {
        renameProcessed = true;

        // System tags are matched by FQN (PII masking reads PII.Sensitive), so moving one under
        // another parent or classification renames it as much as a new name does.
        if (ProviderType.SYSTEM.equals(original.getProvider())) {
          throw new IllegalArgumentException(
              CatalogExceptionMessage.systemEntityRenameNotAllowed(original.getName(), entityType));
        }

        LOG.info("Tag FQN changed from {} to {}", oldFqn, newFqn);
        // Drop cache entries for every child tag under this renamed tag BEFORE the DB rewrite.
        // Capture the descendants so the post-write pass can re-evict any entry a racing reader
        // re-populated with the pre-rename row between this call and tagDAO.updateFqn below.
        // The pass below runs after updateFqn but inside this transaction — see
        // EntityRepository.invalidateCacheForRenameCascade for the residual pre-commit
        // window.
        List<EntityDAO.EntityIdFqnPair> renamedTags =
            EntityRepository.invalidateCacheForRenameCascade(Entity.TAG, oldFqn);
        // Drop cached entity JSON / bundle for every entity tagged with this tag (or any
        // descendant). Done BEFORE the DB rename so the search lookup still matches by old FQN.
        EntityRepository.invalidateCacheForTaggedEntitiesAndDescendants(Entity.TAG, oldFqn);
        daoCollection.tagDAO().updateFqn(oldFqn, newFqn);
        daoCollection.tagUsageDAO().rename(TagSource.CLASSIFICATION.ordinal(), oldFqn, newFqn);

        if (nameChanged) {
          recordChange("name", oldTagName, updated.getName());
        }

        updateEntityLinks(oldFqn, newFqn, updated);

        PolicyConditionUpdater.updateAllPolicyConditions(
            condition ->
                PolicyConditionUpdater.renamePrefixInCondition(
                    condition, oldFqn, newFqn, PolicyConditionUpdater.TAG_FUNCTIONS));

        EntityRepository.finishInvalidateCacheForRenameCascade(Entity.TAG, renamedTags);
        // A move changes the FQN without recording a name change, so the propagation pass that
        // reacts to "name" never sees it; rewrite the tagged assets here for renames and moves.
        searchRepository.deferIfFlushScopeActive(
            () ->
                searchRepository
                    .getSearchClient()
                    .updateClassificationTagByFqnPrefix(
                        GLOBAL_SEARCH_ALIAS, oldFqn, newFqn, TAGS_FQN),
            "updateClassificationTagByFqnPrefix",
            null,
            newFqn,
            Entity.TAG);
        reindexRenamedDescendants(Entity.TAG, renamedTags, newFqn);
      }

      if (classificationChanged) {
        updateClassificationRelationship(original, updated);
        recordChange(
            "Classification",
            original.getClassification(),
            updated.getClassification(),
            true,
            entityReferenceMatch);
        invalidateTags(updated.getId());
      }
      if (parentChanged) {
        updateParentRelationship(original, updated);
        recordChange(
            "parent", original.getParent(), updated.getParent(), true, entityReferenceMatch);
        invalidateTags(updated.getId());
      }

      // Populate response fields
      invalidateTags(updated.getId());
      getChildren(updated);
    }

    private void updateClassificationRelationship(Tag orig, Tag updated) {
      deleteClassificationRelationship(orig);
      addClassificationRelationship(updated);
    }

    private void deleteClassificationRelationship(Tag term) {
      deleteRelationship(
          term.getClassification().getId(),
          Entity.CLASSIFICATION,
          term.getId(),
          TAG,
          Relationship.CONTAINS);
    }

    private void updateParentRelationship(Tag orig, Tag updated) {
      deleteParentRelationship(orig);
      addParentRelationship(updated);
    }

    private void deleteParentRelationship(Tag term) {
      if (term.getParent() != null) {
        deleteRelationship(term.getParent().getId(), TAG, term.getId(), TAG, Relationship.CONTAINS);
      }
    }

    private void updateEntityLinks(String oldFqn, String newFqn, Tag updated) {
      daoCollection.fieldRelationshipDAO().renameByToFQN(oldFqn, newFqn);

      ConversationRepository conversations = Entity.getConversationRepository();
      conversations.updateEntityReference(updated.getEntityReference(), oldFqn);

      List<EntityReference> childTags = findTo(updated.getId(), TAG, Relationship.CONTAINS, TAG);

      for (EntityReference child : childTags) {
        String childNewFqn = child.getFullyQualifiedName();
        String childOldFqn = oldFqn + childNewFqn.substring(newFqn.length());
        conversations.updateEntityReference(child, childOldFqn);
      }
    }

    private void invalidateTags(UUID tagId) {
      // The name of the tag changed. Invalidate that tag and all the children from the cache
      List<EntityRelationshipRecord> tagRecords =
          findToRecords(tagId, TAG, Relationship.CONTAINS, TAG);
      EntityRepository.CACHE_WITH_ID.invalidate(new ImmutablePair<>(TAG, tagId));
      for (EntityRelationshipRecord tagRecord : tagRecords) {
        invalidateTags(tagRecord.getId());
      }
    }

    private void run() {
      recordChange(
          "mutuallyExclusive", original.getMutuallyExclusive(), updated.getMutuallyExclusive());
    }
  }

  private String getRecognizerCursorValue(Recognizer recognizer) {
    Map<String, String> map =
        Map.of("id", recognizer.getId().toString(), "name", recognizer.getName());
    return JsonUtils.pojoToJson(map);
  }

  public ResultList<Recognizer> getRecognizersOfTagById(
      UUID tagId, String before, String after, int limit) {
    Tag tag = get(null, tagId, getFields("recognizers"));
    return getRecognizersOfTag(tag, before, after, limit);
  }

  public ResultList<Recognizer> getRecognizersOfTagByFQN(
      String tagFqn, String before, String after, int limit) {
    Tag tag = getByName(null, tagFqn, getFields("recognizers"));
    return getRecognizersOfTag(tag, before, after, limit);
  }

  public ResultList<Recognizer> getRecognizersOfTag(
      Tag tag, String before, String after, int limit) {
    ResultList<Recognizer> result;

    if (tag.getRecognizers() == null || tag.getRecognizers().isEmpty()) {
      return new ResultList<>(Collections.emptyList(), null, null, 0);
    }

    if (before != null) {
      result = listRecognizersBeforeCursor(tag.getRecognizers(), before, limit);
    } else {
      result = listRecognizersAfterCursor(tag.getRecognizers(), after, limit);
    }

    return result;
  }

  private UUID extractIdFromCursor(String cursor) {
    UUID id = null;
    if (cursor != null) {
      try {
        Map<String, String> map = parseCursorMap(RestUtil.decodeCursor(cursor));
        String idString = map.get("id");

        if (idString == null) {
          throw new BadCursorException();
        }

        id = UUID.fromString(idString);

      } catch (Exception e) {
        throw new BadCursorException();
      }
    }
    return id;
  }

  private ResultList<Recognizer> listRecognizersAfterCursor(
      List<Recognizer> recognizers, String after, int limit) {
    UUID afterId;

    try {
      afterId = extractIdFromCursor(after);
    } catch (BadCursorException ignored) {
      throw new BadCursorException("Invalid `after` cursor");
    }

    return listRecognizersAfter(recognizers, afterId, limit);
  }

  private ResultList<Recognizer> listRecognizersBeforeCursor(
      List<Recognizer> recognizers, String before, int limit) {
    UUID beforeId;

    try {
      beforeId = extractIdFromCursor(before);
    } catch (BadCursorException ignored) {
      throw new BadCursorException("Invalid `before` cursor");
    }

    return listRecognizersAfter(recognizers.reversed(), beforeId, limit);
  }

  private ResultList<Recognizer> listRecognizersAfter(
      List<Recognizer> recognizers, UUID startId, int limit) {
    int total = recognizers.size();

    boolean append = startId == null;
    limit = limit > 0 ? Math.min(total, limit) : total;

    List<Recognizer> result = new ArrayList<>(limit);
    int startIndex = 0;
    int endIndex = -1;

    for (int i = 0; i < recognizers.size(); i++) {
      Recognizer recognizer = recognizers.get(i);

      if (result.size() >= limit) {
        break;
      }

      if (!append) {
        append = startId.equals(recognizer.getId());
        continue;
      }

      if (result.isEmpty()) {
        startIndex = i;
      }
      endIndex = i;
      result.add(recognizer);
    }

    if (result.isEmpty()) {
      return new ResultList<>(result, null, null, total);
    }

    String newBefore = (startIndex == 0) ? null : getRecognizerCursorValue(result.getFirst());
    String newAfter =
        (endIndex == recognizers.size() - 1) ? null : getRecognizerCursorValue(result.getLast());

    return new ResultList<>(result, newBefore, newAfter, total);
  }
}
