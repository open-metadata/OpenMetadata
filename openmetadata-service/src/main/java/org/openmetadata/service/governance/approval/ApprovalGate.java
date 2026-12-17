/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.governance.approval;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.governance.workflows.WorkflowEventConsumer.isBotChange;
import static org.openmetadata.service.governance.workflows.WorkflowEventConsumer.isWorkflowAutomation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import io.micrometer.core.instrument.Timer;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.OntologyDefinition;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.changeRequest.ChangeRequestStatus;
import org.openmetadata.schema.governance.changeRequest.MutationOp;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.api.BulkOperationResult;
import org.openmetadata.schema.type.api.BulkResponse;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.governance.EntityStatusAdapter;
import org.openmetadata.service.governance.approval.GovernanceApprovalRegistry.GatingRule;
import org.openmetadata.service.governance.workflows.elements.triggers.WorkflowTriggerFilters;
import org.openmetadata.service.jdbi3.EntityRepository;
import org.openmetadata.service.resources.tags.TagLabelUtil;
import org.openmetadata.service.security.ChangeActor;
import org.openmetadata.service.util.EntityFieldPath;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.RestUtil;

/**
 * Admission for approval-gated edits. A human request that changes a gated field is diverted, whole,
 * into a change request and nothing is published; a request touching only ungated fields, or made by
 * a bot on its own behalf that no gating workflow lists in {@code triggeringBots}, proceeds as a
 * normal write. Impersonated requests are gated as the human.
 */
@Slf4j
public final class ApprovalGate {
  // Identity fields are carried with a held request but never gate one. A stage change gates like
  // any other field, so moving a held asset to another stage waits for approval.
  private static final Set<String> STRUCTURAL_FIELDS =
      Set.of(Entity.FIELD_NAME, Entity.FIELD_FULLY_QUALIFIED_NAME, Entity.FIELD_DELETED);
  public static final Set<String> BOOKKEEPING_FIELDS =
      Set.of(
          "version",
          "updatedAt",
          "updatedBy",
          "impersonatedBy",
          "href",
          "changeDescription",
          "incrementalChangeDescription",
          "changeSummary");
  private static final String TAGS = Entity.FIELD_TAGS;
  public static final String PENDING_APPROVAL = "Pending approval";
  private static final String EXTENSION = Entity.FIELD_EXTENSION;
  private static final String EXTENSION_PREFIX = EXTENSION + Entity.SEPARATOR;
  private static final Set<String> REPLACED_BY_IMPORT_UPDATE =
      Set.of(Entity.FIELD_TAGS, Entity.FIELD_OWNERS, Entity.FIELD_DOMAINS);

  // Native definitions are working state; their immutable release is the approval unit.
  private static final Set<String> RELEASE_GOVERNED_TYPES =
      Set.of(
          Entity.ONTOLOGY,
          Entity.ONTOLOGY_CONCEPT,
          Entity.ONTOLOGY_PROPERTY,
          Entity.ONTOLOGY_AXIOM,
          Entity.ONTOLOGY_SHAPE,
          Entity.ONTOLOGY_RELEASE);

  private ApprovalGate() {}

  /**
   * How a write treats what its request leaves out, so a held edit stages what the write itself
   * would publish. A null or absent value clears a stored scalar under every write, and clears a
   * stored list or object only in a field the write replaces.
   */
  public record Edit(Kind kind, Set<String> patchedFields, boolean overrideMetadata) {
    public enum Kind {
      PUT,
      PATCH,
      IMPORT_UPDATE,
      IMPORT_ROW
    }

    /**
     * A human PUT adds the tags it sends to the stored ones, keeps the owners and domains it sends
     * empty, and replaces the rest of the entity's row and the relationships its repository names.
     */
    public static Edit put() {
      return new Edit(Kind.PUT, Set.of(), false);
    }

    /** A bulk upsert is a PUT; with {@code overrideMetadata} it replaces the tags it sends. */
    public static Edit bulkPut(boolean overrideMetadata) {
      return new Edit(Kind.PUT, Set.of(), overrideMetadata);
    }

    /** A PATCH replaces each top-level field its operations target. */
    public static Edit patch(Set<String> patchedFields) {
      return new Edit(Kind.PATCH, Set.copyOf(patchedFields), false);
    }

    /** An import of one entity replaces what a PUT does, and its tags, owners and domains too. */
    public static Edit importUpdate() {
      return new Edit(Kind.IMPORT_UPDATE, Set.of(), false);
    }

    /** A CSV row replaces the entity's row, extension and the relationships the import clears. */
    public static Edit importRow() {
      return new Edit(Kind.IMPORT_ROW, Set.of(), false);
    }
  }

  public static Optional<StagedChange> admit(
      EntityInterface original,
      EntityInterface updated,
      String user,
      String impersonatedBy,
      Edit edit) {
    return evaluate(original, updated, user, impersonatedBy, edit, true);
  }

  /**
   * Admission for an edit of relations the entity's JSON does not carry, such as a data product's
   * ports. {@code base} and {@code proposed} are the entity's JSON before and after the edit, with
   * those relations as list fields.
   */
  public static Optional<StagedChange> admitRelations(
      final EntityInterface entity,
      final JsonNode base,
      final JsonNode proposed,
      final ChangeActor actor) {
    final String entityType = Entity.getEntityTypeFromObject(entity);
    final List<GatingRule> rules =
        rulesForActor(
            GovernanceApprovalRegistry.gatingRules(entityType),
            actor.userName(),
            actor.impersonatedBy());
    Optional<StagedChange> staged = Optional.empty();
    if (!rules.isEmpty()) {
      final Timer.Sample sample = ChangeRequestMetrics.startAdmission();
      staged =
          stage(
              rules,
              entityType,
              new Edited(entity, entity, base, proposed, differingFields(base, proposed)),
              actor.userName(),
              actor.impersonatedBy());
      ChangeRequestMetrics.stopAdmission(sample, entityType);
    }
    return staged;
  }

  /** Whether an edit of {@code entityType} by {@code user} can be held at all. */
  public static boolean mayHold(String entityType, String user) {
    return !RELEASE_GOVERNED_TYPES.contains(entityType)
        && !rulesForActor(GovernanceApprovalRegistry.gatingRules(entityType), user, null).isEmpty();
  }

  /**
   * The rules that gate an edit by this actor. A bot's edit is gated only by the workflows that list
   * it in {@code triggeringBots}, and workflow automation's own writes by none. The bot check reads
   * the acting user, so it runs only once a workflow gates the edit.
   */
  private static List<GatingRule> rulesForActor(
      List<GatingRule> rules, String user, String impersonatedBy) {
    List<GatingRule> actorRules = rules;
    if (!rules.isEmpty() && isBotChange(user, impersonatedBy)) {
      actorRules =
          isWorkflowAutomation(user, impersonatedBy)
              ? List.of()
              : rules.stream().filter(rule -> rule.triggeringBotUsers().contains(user)).toList();
    }
    return actorRules;
  }

  /** What {@link #admit} would decide for this edit, without recording metrics. */
  public static Optional<StagedChange> preview(
      EntityInterface original, EntityInterface updated, String user, Edit edit) {
    return evaluate(original, updated, user, null, edit, false);
  }

  /** The ops an edit would make, whether or not a workflow gates it; nothing is stored. */
  public static List<MutationOp> previewOps(
      EntityInterface original, EntityInterface updated, Edit edit) {
    Edited edited = edited(Entity.getEntityTypeFromObject(updated), original, updated, edit);
    return MutationPlanner.plan(
        withoutDerivedTags(edited.base()),
        withoutDerivedTags(edited.proposed()),
        edited.changed(),
        Set.of());
  }

  /**
   * What a CSV import row changed on {@code original}, as an entity update records it. The plan runs
   * on a copy because planning fills an omitted status from the stored one.
   */
  public static ChangeDescription importChangeDescription(
      EntityInterface original, EntityInterface updated) {
    EntityInterface imported = JsonUtils.deepCopy(updated, updated.getClass());
    ChangeDescription planned =
        MutationOps.toChangeDescription(
            previewOps(original, imported, Edit.importRow()), original.getVersion());
    ChangeDescription recorded =
        new ChangeDescription().withPreviousVersion(planned.getPreviousVersion());
    Stream.of(planned.getFieldsAdded(), planned.getFieldsUpdated(), planned.getFieldsDeleted())
        .flatMap(List::stream)
        .forEach(change -> record(recorded, change));
    return recorded;
  }

  // A list of named items (e.g. a table's columns) is recorded per item and field, as an entity
  // update records it, so one edited column does not store the whole list.
  private static void record(ChangeDescription recorded, FieldChange change) {
    if (isNamedList(change.getOldValue()) && isNamedList(change.getNewValue())) {
      recordNamedItems(recorded, change.getName(), change.getOldValue(), change.getNewValue());
    } else {
      recordValue(recorded, change);
    }
  }

  private static void recordNamedItems(
      ChangeDescription recorded, String field, Object oldItems, Object newItems) {
    Map<String, Map<?, ?>> before = byName(oldItems);
    Map<String, Map<?, ?>> after = byName(newItems);
    List<Map<?, ?>> added = itemsMissingFrom(after, before);
    List<Map<?, ?>> deleted = itemsMissingFrom(before, after);
    if (!added.isEmpty()) {
      EntityUtil.fieldAdded(recorded, field, JsonUtils.pojoToJson(added));
    }
    if (!deleted.isEmpty()) {
      EntityUtil.fieldDeleted(recorded, field, JsonUtils.pojoToJson(deleted));
    }
    after.forEach(
        (name, item) -> {
          Map<?, ?> prior = before.get(name);
          if (prior != null) {
            recordItem(recorded, EntityFieldPath.childKey(field, name), prior, item);
          }
        });
  }

  private static void recordItem(
      ChangeDescription recorded, String prefix, Map<?, ?> prior, Map<?, ?> item) {
    Set<String> keys = new TreeSet<>();
    Stream.of(prior, item).forEach(map -> map.keySet().forEach(key -> keys.add(key.toString())));
    for (String key : keys) {
      Object before = prior.get(key);
      Object after = item.get(key);
      boolean nestedItems = CHILDREN.equals(key) && isNamedList(before) && isNamedList(after);
      if (nestedItems) {
        recordNamedItems(recorded, prefix, before, after);
      } else if (!Objects.equals(before, after)) {
        record(
            recorded,
            new FieldChange()
                .withName(EntityUtil.getFieldName(prefix, key))
                .withOldValue(before)
                .withNewValue(after));
      }
    }
  }

  // A nested column is named under its parent column, without "children" (e.g. columns.s.f).
  private static final String CHILDREN = "children";

  // Items the planner has no identity for (a tag label has its FQN), keyed by name.
  private static boolean isNamedList(Object value) {
    return value instanceof List<?> items
        && !items.isEmpty()
        && items.stream().allMatch(ApprovalGate::isNamedItem);
  }

  private static boolean isNamedItem(Object item) {
    return item instanceof Map<?, ?> map
        && map.get("name") instanceof String
        && MutationPlanner.identityOf(JsonUtils.valueToTree(map)) == null;
  }

  private static Map<String, Map<?, ?>> byName(Object items) {
    Map<String, Map<?, ?>> byName = new LinkedHashMap<>();
    ((List<?>) items)
        .forEach(item -> byName.put((String) ((Map<?, ?>) item).get("name"), (Map<?, ?>) item));
    return byName;
  }

  private static List<Map<?, ?>> itemsMissingFrom(
      Map<String, Map<?, ?>> items, Map<String, Map<?, ?>> others) {
    return items.entrySet().stream()
        .filter(entry -> !others.containsKey(entry.getKey()))
        .<Map<?, ?>>map(Map.Entry::getValue)
        .toList();
  }

  // An entity update stores a list or object change as its JSON text, which the version history
  // and the change event consumers parse; a scalar is stored as it is. A value that was blank is
  // added, one that becomes blank is deleted, and a blank cell for a blank value is no change.
  private static void recordValue(ChangeDescription recorded, FieldChange change) {
    boolean hadValue = !isBlank(change.getOldValue());
    boolean hasValue = !isBlank(change.getNewValue());
    Object oldValue = recordedValue(change.getOldValue());
    Object newValue = recordedValue(change.getNewValue());
    if (hadValue && hasValue) {
      EntityUtil.fieldUpdated(recorded, change.getName(), oldValue, newValue);
    } else if (hasValue) {
      EntityUtil.fieldAdded(recorded, change.getName(), newValue);
    } else if (hadValue) {
      EntityUtil.fieldDeleted(recorded, change.getName(), oldValue);
    }
  }

  private static boolean isBlank(Object value) {
    return value == null
        || "".equals(value)
        || (value instanceof Collection<?> items && items.isEmpty());
  }

  private static Object recordedValue(Object value) {
    return value == null
            || value instanceof String
            || value instanceof Number
            || value instanceof Boolean
        ? value
        : JsonUtils.pojoToJson(value);
  }

  /**
   * The entity without its DERIVED tag labels, the ones it inherits or a glossary term implies. A
   * save ignores them, and preparing a patch drops them, so planning with them would report a removal
   * the save never makes.
   */
  public static JsonNode withoutDerivedTags(JsonNode entity) {
    JsonNode copy = entity.deepCopy();
    dropDerivedTags(copy);
    return copy;
  }

  private static void dropDerivedTags(JsonNode node) {
    if (node == null || !node.isObject()) {
      return;
    }
    if (node.get("tags") instanceof ArrayNode tags) {
      for (Iterator<JsonNode> it = tags.elements(); it.hasNext(); ) {
        if (TagLabel.LabelType.DERIVED.value().equals(it.next().path("labelType").asText())) {
          it.remove();
        }
      }
    }
    for (String nested : List.of("columns", "children")) {
      if (node.get(nested) instanceof ArrayNode items) {
        items.forEach(ApprovalGate::dropDerivedTags);
      }
    }
  }

  private static Optional<StagedChange> evaluate(
      EntityInterface original,
      EntityInterface updated,
      String user,
      String impersonatedBy,
      Edit edit,
      boolean record) {
    Optional<StagedChange> staged = Optional.empty();
    if (original != null && original.getId() != null && !(original instanceof OntologyDefinition)) {
      staged = stageIfGated(original, updated, user, impersonatedBy, edit, record);
    }
    return staged;
  }

  public static void verifyApproved(ApprovedApplication approval, EntityInterface original) {
    ChangeRequest request =
        ChangeRequestService.dao().changeRequestDAO().findById(approval.changeRequestId());
    boolean approved =
        request != null
            && approval.revisionId().equals(request.getActiveRevisionId())
            && original.getId().equals(request.getEntityId())
            && (request.getStatus() == ChangeRequestStatus.APPROVED || hasAgreedChanges(request));
    if (!approved) {
      throw new IllegalStateException(
          "Change request %s is not an approved revision of %s"
              .formatted(approval.changeRequestId(), original.getId()));
    }
  }

  // A request decided change by change stays Pending while its reviewers agree on part of it; the
  // changes they agreed on and not yet published authorize this write.
  private static boolean hasAgreedChanges(ChangeRequest request) {
    return request.getStatus() == ChangeRequestStatus.PENDING
        && ChangeSelection.partialDecisions(request.getReviewPolicy())
        && !ChangeApplyService.selection(request, ChangeRequestService.activeRevision(request))
            .toApply()
            .isEmpty();
  }

  /**
   * What a bulk item says about an asset whose edit was held: the change request it was submitted
   * as, or none in a dry run, which submits nothing.
   */
  public static String pendingMessage(UUID changeRequestId) {
    return changeRequestId == null
        ? PENDING_APPROVAL
        : "%s: change request %s".formatted(PENDING_APPROVAL, changeRequestId);
  }

  /** Whether a bulk item reports an edit held for approval rather than one that was applied. */
  public static boolean isPending(BulkResponse item) {
    return item.getMessage() != null && item.getMessage().startsWith(PENDING_APPROVAL);
  }

  /**
   * Answers a bulk asset write. It is 202 when assets were held for approval and none was applied,
   * and 200 otherwise; when any change request was submitted, the {@link
   * RestUtil#PENDING_CHANGE_COUNT_HEADER} header carries how many. A dry run submits nothing.
   */
  public static Response bulkResponse(BulkOperationResult result, boolean dryRun) {
    int pending = dryRun ? 0 : orZero(result.getNumberOfRowsPendingApproval());
    int applied =
        listOrEmpty(result.getSuccessRequest()).size()
            - orZero(result.getNumberOfRowsPendingApproval());
    Response.ResponseBuilder builder =
        Response.status(pending > 0 && applied == 0 ? Response.Status.ACCEPTED : Response.Status.OK)
            .entity(result);
    if (pending > 0) {
      builder.header(RestUtil.PENDING_CHANGE_COUNT_HEADER, pending);
    }
    return builder.build();
  }

  /**
   * The assets whose {@code field} a workflow gates for this human actor, so that an edit of it
   * would be held. Assets are read once per entity type, with the field, and only for the types a
   * workflow gates for it.
   */
  public static Set<UUID> gatedAssets(List<EntityReference> assets, String field, String user) {
    Set<UUID> gated = new HashSet<>();
    Map<String, List<EntityReference>> byType =
        assets.stream().collect(Collectors.groupingBy(EntityReference::getType));
    byType.forEach(
        (type, refs) -> {
          List<GatingRule> rules =
              rulesForActor(
                  GovernanceApprovalRegistry.gatingRules(type).stream()
                      .filter(
                          rule ->
                              WorkflowTriggerFilters.fieldTriggers(
                                  type, field, rule.includedFields(), rule.excludedFields()))
                      .toList(),
                  user,
                  null);
          if (!rules.isEmpty()) {
            List<EntityInterface> entities = Entity.getEntities(refs, field, Include.ALL);
            for (EntityInterface entity : entities) {
              if (rules.stream()
                  .anyMatch(
                      rule ->
                          !WorkflowTriggerFilters.matchesExclusionFilter(
                              rule.filterLogic(), entity))) {
                gated.add(entity.getId());
              }
            }
          }
        });
    return gated;
  }

  private static int orZero(Integer value) {
    return value == null ? 0 : value;
  }

  private static Optional<StagedChange> stageIfGated(
      EntityInterface original,
      EntityInterface updated,
      String user,
      String impersonatedBy,
      Edit edit,
      boolean record) {
    String entityType = Entity.getEntityTypeFromObject(updated);
    List<GatingRule> rules =
        rulesForActor(GovernanceApprovalRegistry.gatingRules(entityType), user, impersonatedBy);
    Optional<StagedChange> staged = Optional.empty();
    if (!rules.isEmpty()) {
      Timer.Sample sample = ChangeRequestMetrics.startAdmission();
      staged = planStage(rules, entityType, original, updated, user, impersonatedBy, edit);
      if (record) {
        ChangeRequestMetrics.stopAdmission(sample, entityType);
      }
    }
    return staged;
  }

  private record GatedBy(GatingRule rule, Set<String> fields) {}

  // An edit as the gate judges it: the entity before and as it would be published, their JSON,
  // and the fields that differ.
  private record Edited(
      EntityInterface original,
      EntityInterface published,
      JsonNode base,
      JsonNode proposed,
      Set<String> changed) {}

  private static Optional<StagedChange> planStage(
      List<GatingRule> rules,
      String entityType,
      EntityInterface original,
      EntityInterface updated,
      String user,
      String impersonatedBy,
      Edit edit) {
    return stage(
        rules, entityType, edited(entityType, original, updated, edit), user, impersonatedBy);
  }

  /** The edit as both a gated and an ungated preview plan it. */
  private static Edited edited(
      String entityType, EntityInterface original, EntityInterface updated, Edit edit) {
    keepStoredStatusWhenOmitted(original, updated);
    EntityInterface published =
        edit.kind() == Edit.Kind.PUT ? publishedByPut(original, updated, edit) : updated;
    JsonNode base = JsonUtils.valueToTree(original);
    JsonNode proposed = JsonUtils.valueToTree(published);
    return new Edited(
        original,
        published,
        base,
        proposed,
        changedFields(entityType, original, base, proposed, edit));
  }

  private static Optional<StagedChange> stage(
      final List<GatingRule> rules,
      final String entityType,
      final Edited edited,
      final String user,
      final String impersonatedBy) {
    final List<GatedBy> gating =
        gatingWorkflows(
            rules,
            entityType,
            edited,
            triggerNames(edited.base(), edited.proposed(), edited.changed()));
    Optional<StagedChange> staged = Optional.empty();
    if (!gating.isEmpty()) {
      rejectAmbiguousReview(gating);
      rejectMutuallyExclusiveTags(edited.published(), edited.changed());
      rejectStageMoveOutsideLifecycle(
          entityType, edited.original(), edited.published(), edited.changed());
      final GatedBy review = gating.get(0);
      staged =
          Optional.of(
              new StagedChange(
                  entityType,
                  edited.original().getId(),
                  edited.original().getFullyQualifiedName(),
                  edited.original().getVersion(),
                  user,
                  impersonatedBy,
                  review.rule().workflowDefinitionId(),
                  MutationPlanner.plan(
                      edited.base(), edited.proposed(), edited.changed(), review.fields())));
    }
    return staged;
  }

  private static Set<String> differingFields(final JsonNode base, final JsonNode proposed) {
    final Set<String> names = new TreeSet<>();
    base.fieldNames().forEachRemaining(names::add);
    proposed.fieldNames().forEachRemaining(names::add);
    names.removeIf(name -> !MutationPlanner.differs(base.get(name), proposed.get(name)));
    return names;
  }

  private static List<GatedBy> gatingWorkflows(
      List<GatingRule> rules, String entityType, Edited edited, Map<String, List<String>> changed) {
    List<GatedBy> gating = new ArrayList<>();
    for (GatingRule rule : rules) {
      Set<String> fields =
          isExcludedBeforeAndAfter(rule, edited)
              ? Set.of()
              : gatedFields(rule, entityType, changed);
      if (!fields.isEmpty()) {
        gating.add(new GatedBy(rule, fields));
      }
    }
    return gating;
  }

  // The filter is judged on the stored entity as well as the proposed one: an edit that moves the
  // asset out of the filter is itself reviewed, and only an asset the filter leaves out both
  // before and after the edit is not.
  private static boolean isExcludedBeforeAndAfter(GatingRule rule, Edited edited) {
    return WorkflowTriggerFilters.matchesExclusionFilter(rule.filterLogic(), edited.original())
        && WorkflowTriggerFilters.matchesExclusionFilter(rule.filterLogic(), edited.published());
  }

  private static void rejectAmbiguousReview(List<GatedBy> gating) {
    if (gating.size() > 1) {
      List<String> owners =
          gating.stream()
              .map(g -> "%s: %s".formatted(g.rule().workflowName(), g.fields()))
              .toList();
      throw new BadRequestException(
          "This change touches fields governed by different approval workflows %s; submit them separately"
              .formatted(owners));
    }
  }

  // The fields the write replaces are looked up only when it sends null for a stored list or
  // object, since that is the only case where they decide the outcome.
  private static Set<String> changedFields(
      String entityType, EntityInterface original, JsonNode base, JsonNode proposed, Edit edit) {
    Set<String> names = new TreeSet<>();
    base.fieldNames().forEachRemaining(names::add);
    proposed.fieldNames().forEachRemaining(names::add);
    names.removeAll(BOOKKEEPING_FIELDS);
    boolean sendsNullForAList =
        names.stream()
            .anyMatch(
                name -> clearsStoredList(entityType, name, base.get(name), proposed.get(name)));
    Set<String> replaced =
        sendsNullForAList ? replacedFields(entityType, original, edit) : Set.of();
    names.removeIf(
        name -> !isChange(entityType, name, base.get(name), proposed.get(name), replaced));
    return names;
  }

  private static boolean clearsStoredList(
      String entityType, String field, JsonNode oldValue, JsonNode newValue) {
    return (newValue == null || newValue.isNull())
        && oldValue != null
        && !oldValue.isValueNode()
        && isStageable(entityType, field);
  }

  // The fields a write replaces with what it sends, as the entity updater and the import apply it.
  private static Set<String> replacedFields(
      String entityType, EntityInterface original, Edit edit) {
    EntityRepository<?> repository = Entity.getEntityRepository(entityType);
    Set<String> replaced = new HashSet<>();
    switch (edit.kind()) {
      case PATCH -> replaced.addAll(edit.patchedFields());
      case PUT -> {
        replaced.addAll(repository.getStoredFieldNames(original.getId()));
        replaced.addAll(repository.getRelationsReplacedByPut());
        replaced.removeAll(repository.getFieldsKeptByPut());
      }
      case IMPORT_UPDATE -> {
        replaced.addAll(repository.getStoredFieldNames(original.getId()));
        replaced.addAll(repository.getRelationsReplacedByPut());
        replaced.addAll(REPLACED_BY_IMPORT_UPDATE);
        replaced.removeAll(repository.getFieldsKeptByPut());
      }
      case IMPORT_ROW -> {
        replaced.addAll(repository.getStoredFieldNames(original.getId()));
        replaced.addAll(repository.getRelationsReplacedByImport());
        replaced.add(EXTENSION);
      }
    }
    return replaced;
  }

  // An absent/null proposed value clears a stageable field's scalar under every write, and its
  // list or object only when the write replaces that field.
  private static boolean isChange(
      String entityType, String field, JsonNode oldValue, JsonNode newValue, Set<String> replaced) {
    boolean cleared = newValue == null || newValue.isNull();
    boolean clears =
        isStageable(entityType, field)
            && (replaced.contains(field) || (oldValue != null && oldValue.isValueNode()));
    return (!cleared || clears) && MutationPlanner.differs(oldValue, newValue);
  }

  // A human PUT adds the tags it sends to the stored ones and keeps the owners and domains it sends
  // empty, so the entity it would publish carries both. A bulk override replaces the stored tags of
  // the classifications and glossaries it sends and keeps the others.
  private static EntityInterface publishedByPut(
      EntityInterface original, EntityInterface updated, Edit edit) {
    EntityInterface published = JsonUtils.deepCopy(updated, updated.getClass());
    List<TagLabel> sent = listOrEmpty(updated.getTags());
    List<TagLabel> stored = listOrEmpty(original.getTags());
    if (edit.overrideMetadata() && !sent.isEmpty()) {
      Set<String> sentRoots =
          sent.stream()
              .filter(tag -> tag.getLabelType() != TagLabel.LabelType.DERIVED)
              .map(tag -> FullyQualifiedName.getRoot(tag.getTagFQN()))
              .collect(Collectors.toSet());
      stored =
          stored.stream()
              .filter(tag -> !sentRoots.contains(FullyQualifiedName.getRoot(tag.getTagFQN())))
              .toList();
    }
    List<TagLabel> tags = new ArrayList<>(sent);
    EntityUtil.mergeTags(tags, stored);
    published.setTags(tags);
    if (nullOrEmpty(updated.getOwners())) {
      published.setOwners(original.getOwners());
    }
    if (nullOrEmpty(updated.getDomains())) {
      published.setDomains(original.getDomains());
    }
    return published;
  }

  // Custom properties trigger per property ("extension.<name>"), matching the names the change
  // description records for them; every other field triggers under its own name.
  private static Map<String, List<String>> triggerNames(
      JsonNode base, JsonNode proposed, Set<String> changed) {
    Map<String, List<String>> names = new HashMap<>();
    for (String field : changed) {
      names.put(
          field,
          EXTENSION.equals(field)
              ? changedProperties(base.path(EXTENSION), proposed.path(EXTENSION))
              : List.of(field));
    }
    return names;
  }

  private static List<String> changedProperties(JsonNode base, JsonNode proposed) {
    Set<String> keys = new TreeSet<>();
    base.fieldNames().forEachRemaining(keys::add);
    proposed.fieldNames().forEachRemaining(keys::add);
    List<String> names = new ArrayList<>();
    for (String key : keys) {
      if (MutationPlanner.differs(base.get(key), proposed.get(key))) {
        names.add(EXTENSION_PREFIX + key);
      }
    }
    return names;
  }

  // A field can gate when it is one of the entity type's trigger fields other than identity and
  // lifecycle fields.
  private static boolean isStageable(String entityType, String field) {
    return !STRUCTURAL_FIELDS.contains(field)
        && WorkflowTriggerFilters.isTriggerField(entityType, field);
  }

  private static Set<String> gatedFields(
      GatingRule rule, String entityType, Map<String, List<String>> changed) {
    Set<String> gated = new HashSet<>();
    changed.forEach(
        (field, names) -> {
          boolean triggers =
              names.stream()
                  .anyMatch(
                      name ->
                          WorkflowTriggerFilters.fieldTriggers(
                              entityType, name, rule.includedFields(), rule.excludedFields()));
          if (isStageable(entityType, field) && triggers) {
            gated.add(field);
          }
        });
    return gated;
  }

  // A PUT, bulk or import update built from a create request carries no stage; like the entity
  // updater, it keeps the stage the entity is in rather than clearing it.
  private static void keepStoredStatusWhenOmitted(
      EntityInterface original, EntityInterface updated) {
    if (updated.getEntityStatus() == null) {
      updated.setEntityStatus(original.getEntityStatus());
    }
  }

  // A stage change the lifecycle cannot make is refused now, not after a reviewer approves it.
  private static void rejectStageMoveOutsideLifecycle(
      String entityType, EntityInterface original, EntityInterface updated, Set<String> changed) {
    if (changed.contains(Entity.FIELD_ENTITY_STATUS)) {
      EntityRepository<?> repository = Entity.getEntityRepository(entityType);
      EntityStatusAdapter<?> statuses = repository.getEntityLifecycle().adapter();
      repository.validateEntityStatusMove(statuses.read(original), statuses.read(updated));
    }
  }

  private static void rejectMutuallyExclusiveTags(EntityInterface updated, Set<String> changed) {
    if (changed.contains(TAGS)) {
      TagLabelUtil.checkMutuallyExclusive(updated.getTags());
    }
  }
}
