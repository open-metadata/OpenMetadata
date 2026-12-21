package org.openmetadata.service.resources.ai;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.governance.changeRequest.ChangeConflict;
import org.openmetadata.schema.governance.changeRequest.ChangeRef;
import org.openmetadata.schema.governance.changeRequest.ChangeRequest;
import org.openmetadata.schema.governance.changeRequest.ChangeRequestPreview;
import org.openmetadata.schema.governance.changeRequest.ChangeRevision;
import org.openmetadata.schema.governance.changeRequest.MutationOp;
import org.openmetadata.schema.governance.changeRequest.MutationOpType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.security.ViewPermissionFilter;

/**
 * Projects approval requests, revisions, and previews to the fields and referenced targets the
 * caller may view.
 */
@Slf4j
public final class AISkillApprovalVisibility {
  private static final Map<String, Set<String>> REFERENCE_FIELDS =
      Map.of(
          Entity.AI_SKILL, Set.of(AISkillVisibility.USED_BY_AGENTS, AISkillVisibility.DATA_SOURCES),
          Entity.LLM_MODEL, Set.of(LLMModelResource.CONSUMERS.name()),
          Entity.MCP_SERVER, Set.of(McpServerResource.CONSUMERS.name()),
          Entity.PROMPT_TEMPLATE, Set.of(PromptTemplateResource.CONSUMERS.name()));
  private static final Set<String> APPLICATION_REFERENCE_FIELDS =
      Set.of(AISkillVisibility.USED_BY_AGENTS, McpServerResource.CONSUMERS.name());

  private final ViewPermissionFilter permissions;

  public AISkillApprovalVisibility(final ViewPermissionFilter permissions) {
    this.permissions = permissions;
  }

  public List<ChangeRequest> requests(
      final SecurityContext caller, final List<ChangeRequest> requests) {
    final Set<UUID> readableSkills = readableSkillIds(caller, requests);
    final Set<UUID> readableTargets = readableTargetIds(caller, collectRequestRefs(requests));
    return requests.stream()
        .map(request -> projectRequest(request, readableSkills, readableTargets))
        .toList();
  }

  public ChangeRequestPreview preview(
      final SecurityContext caller, final ChangeRequestPreview preview) {
    final boolean hidePkg = hidePackage(caller, preview.getEntityType(), preview.getEntityId());
    final Set<String> refFields = referenceFieldsOf(preview.getEntityType());
    if (hidePkg || hasReferenceOps(preview.getOps(), refFields)) {
      final Set<UUID> readableTargets =
          readableTargetIds(caller, collectOpRefs(preview.getOps(), refFields));
      preview.setOps(
          filterOps(preview.getOps(), hidePkg, refFields, readableTargets, new HashSet<>()));
    }
    return preview;
  }

  public List<ChangeRevision> revisions(
      final SecurityContext caller,
      final ChangeRequest request,
      final List<ChangeRevision> revisions) {
    final boolean hidePkg = hidePackage(caller, request.getEntityType(), request.getEntityId());
    final Set<String> refFields = referenceFieldsOf(request.getEntityType());
    final boolean filterRefs =
        revisions.stream().anyMatch(rev -> hasReferenceOps(rev.getOps(), refFields));
    List<ChangeRevision> result = revisions;
    if (hidePkg || filterRefs) {
      final List<EntityReference> refs =
          revisions.stream()
              .flatMap(rev -> collectOpRefs(rev.getOps(), refFields).stream())
              .toList();
      final Set<UUID> readableTargets = readableTargetIds(caller, refs);
      result =
          revisions.stream()
              .map(rev -> projectRevision(rev, hidePkg, refFields, readableTargets))
              .toList();
    }
    return result;
  }

  private ChangeRequest projectRequest(
      final ChangeRequest request,
      final Set<UUID> readableSkills,
      final Set<UUID> readableTargets) {
    final boolean hidePkg =
        Entity.AI_SKILL.equals(request.getEntityType())
            && !readableSkills.contains(request.getEntityId());
    final Set<String> refFields = referenceFieldsOf(request.getEntityType());
    ChangeRequest result = request;
    if (hidePkg || hasReferenceEntries(request, refFields)) {
      result = copyProjectedRequest(request, hidePkg, refFields, readableTargets);
    }
    return result;
  }

  private ChangeRequest copyProjectedRequest(
      final ChangeRequest request,
      final boolean hidePkg,
      final Set<String> refFields,
      final Set<UUID> readableTargets) {
    final ChangeRequest copy = JsonUtils.deepCopy(request, ChangeRequest.class);
    final Set<String> hiddenKeys = new HashSet<>();
    if (copy.getActiveRevision() != null) {
      copy.getActiveRevision()
          .setOps(
              filterOps(
                  copy.getActiveRevision().getOps(),
                  hidePkg,
                  refFields,
                  readableTargets,
                  hiddenKeys));
    }
    copy.setConflicts(filterConflicts(copy.getConflicts(), hidePkg, refFields, readableTargets));
    copy.setAlreadyPublished(
        filterChangeRefs(
            copy.getAlreadyPublished(), hidePkg, refFields, readableTargets, hiddenKeys));
    copy.setSuperseded(
        filterChangeRefs(copy.getSuperseded(), hidePkg, refFields, readableTargets, hiddenKeys));
    copy.setDisagreed(
        filterChangeRefs(copy.getDisagreed(), hidePkg, refFields, readableTargets, hiddenKeys));
    return copy;
  }

  private static ChangeRevision projectRevision(
      final ChangeRevision revision,
      final boolean hidePkg,
      final Set<String> refFields,
      final Set<UUID> readableTargets) {
    final ChangeRevision copy = JsonUtils.deepCopy(revision, ChangeRevision.class);
    return copy.withOps(
        filterOps(copy.getOps(), hidePkg, refFields, readableTargets, new HashSet<>()));
  }

  private boolean hidePackage(final SecurityContext caller, final String type, final UUID id) {
    return Entity.AI_SKILL.equals(type) && !readableSkills(caller, List.of(id)).contains(id);
  }

  private Set<UUID> readableSkillIds(
      final SecurityContext caller, final List<ChangeRequest> requests) {
    final List<UUID> ids =
        requests.stream()
            .filter(request -> Entity.AI_SKILL.equals(request.getEntityType()))
            .map(ChangeRequest::getEntityId)
            .distinct()
            .toList();
    return readableSkills(caller, ids);
  }

  private Set<UUID> readableSkills(final SecurityContext caller, final List<UUID> ids) {
    return ids.isEmpty()
        ? Set.of()
        : permissions.viewableIds(
            caller,
            MetadataOperation.VIEW_ALL,
            ids.stream()
                .map(id -> new EntityReference().withType(Entity.AI_SKILL).withId(id))
                .toList());
  }

  private Set<UUID> readableTargetIds(
      final SecurityContext caller, final List<EntityReference> refs) {
    return refs.isEmpty() ? Set.of() : permissions.viewableIds(caller, refs);
  }

  private static Set<String> referenceFieldsOf(final String entityType) {
    return entityType == null ? Set.of() : REFERENCE_FIELDS.getOrDefault(entityType, Set.of());
  }

  private static boolean hasReferenceEntries(
      final ChangeRequest request, final Set<String> refFields) {
    final boolean ops =
        request.getActiveRevision() != null
            && hasReferenceOps(request.getActiveRevision().getOps(), refFields);
    final boolean conflicts =
        !refFields.isEmpty()
            && listOrEmpty(request.getConflicts()).stream()
                .anyMatch(conflict -> refFields.contains(conflict.getField()));
    final boolean refs =
        !refFields.isEmpty()
            && Stream.of(
                    request.getAlreadyPublished(), request.getSuperseded(), request.getDisagreed())
                .filter(Objects::nonNull)
                .flatMap(List::stream)
                .anyMatch(ref -> refFields.contains(ref.getField()));
    return ops || conflicts || refs;
  }

  private static boolean hasReferenceOps(final List<MutationOp> ops, final Set<String> refFields) {
    return !refFields.isEmpty()
        && listOrEmpty(ops).stream().anyMatch(op -> refFields.contains(op.getField()));
  }

  private static List<EntityReference> collectRequestRefs(final List<ChangeRequest> requests) {
    final List<EntityReference> refs = new ArrayList<>();
    for (final ChangeRequest request : requests) {
      final Set<String> refFields = referenceFieldsOf(request.getEntityType());
      if (!refFields.isEmpty()) {
        if (request.getActiveRevision() != null) {
          refs.addAll(collectOpRefs(request.getActiveRevision().getOps(), refFields));
        }
        collectConflictRefs(request.getConflicts(), refFields, refs);
        collectChangeRefTargets(request, refFields, refs);
      }
    }
    return refs;
  }

  private static void collectChangeRefTargets(
      final ChangeRequest request, final Set<String> refFields, final List<EntityReference> refs) {
    Stream.of(request.getAlreadyPublished(), request.getSuperseded(), request.getDisagreed())
        .filter(Objects::nonNull)
        .flatMap(List::stream)
        .filter(
            ref ->
                refFields.contains(ref.getField())
                    && APPLICATION_REFERENCE_FIELDS.contains(ref.getField())
                    && !nullOrEmpty(ref.getKey()))
        .forEach(ref -> addApplicationKeyRef(ref.getKey(), refs));
  }

  private static void addApplicationKeyRef(final String key, final List<EntityReference> refs) {
    try {
      refs.add(new EntityReference().withType(Entity.AI_APPLICATION).withId(UUID.fromString(key)));
    } catch (IllegalArgumentException e) {
      LOG.debug("Ignoring non-UUID approval ChangeRef key");
    }
  }

  private static List<EntityReference> collectOpRefs(
      final List<MutationOp> ops, final Set<String> refFields) {
    final List<EntityReference> refs = new ArrayList<>();
    if (!refFields.isEmpty()) {
      for (final MutationOp op : listOrEmpty(ops)) {
        if (refFields.contains(op.getField())) {
          addParsedRefs(op.getValue(), refs);
          addParsedRefs(op.getBaseValue(), refs);
        }
      }
    }
    return refs;
  }

  private static void collectConflictRefs(
      final List<ChangeConflict> conflicts,
      final Set<String> refFields,
      final List<EntityReference> refs) {
    for (final ChangeConflict conflict : listOrEmpty(conflicts)) {
      if (refFields.contains(conflict.getField())) {
        addParsedRefs(conflict.getBaseValue(), refs);
        addParsedRefs(conflict.getCurrentValue(), refs);
        addParsedRefs(conflict.getProposedValue(), refs);
      }
    }
  }

  private static List<MutationOp> filterOps(
      final List<MutationOp> ops,
      final boolean hidePkg,
      final Set<String> refFields,
      final Set<UUID> readableTargets,
      final Set<String> hiddenKeys) {
    final List<MutationOp> filtered = new ArrayList<>();
    for (final MutationOp op : listOrEmpty(ops)) {
      if (!hidePkg || !AISkillVisibility.isPackageField(op.getField())) {
        final MutationOp projected =
            refFields.contains(op.getField())
                ? filterReferenceOp(op, readableTargets, hiddenKeys)
                : op;
        if (projected != null) {
          filtered.add(projected);
        }
      }
    }
    return filtered;
  }

  private static MutationOp filterReferenceOp(
      final MutationOp op, final Set<UUID> readableTargets, final Set<String> hiddenKeys) {
    MutationOp result = null;
    if (op.getOp() == MutationOpType.SET) {
      final String base = filterRefArrayJson(op.getBaseValue(), readableTargets);
      final String value = filterRefArrayJson(op.getValue(), readableTargets);
      if ((op.getBaseValue() == null || base != null) && (op.getValue() == null || value != null)) {
        result = op.withBaseValue(base).withValue(value);
      }
    } else if (isSingleRefReadable(op.getValue(), readableTargets)) {
      final String base = filterConflictValue(op.getBaseValue(), readableTargets);
      result =
          op.getBaseValue() == null || base != null
              ? op.withBaseValue(base)
              : op.withBaseValue(null);
    } else if (!nullOrEmpty(op.getKey())) {
      hiddenKeys.add(opKey(op.getField(), op.getKey()));
    }
    return result;
  }

  private static List<ChangeConflict> filterConflicts(
      final List<ChangeConflict> conflicts,
      final boolean hidePkg,
      final Set<String> refFields,
      final Set<UUID> readableTargets) {
    final List<ChangeConflict> filtered = new ArrayList<>();
    for (final ChangeConflict conflict : listOrEmpty(conflicts)) {
      if (!hidePkg || !AISkillVisibility.isPackageField(conflict.getField())) {
        final ChangeConflict projected =
            refFields.contains(conflict.getField())
                ? filterReferenceConflict(conflict, readableTargets)
                : conflict;
        if (projected != null) {
          filtered.add(projected);
        }
      }
    }
    return filtered;
  }

  private static ChangeConflict filterReferenceConflict(
      final ChangeConflict conflict, final Set<UUID> readableTargets) {
    final String base = filterConflictValue(conflict.getBaseValue(), readableTargets);
    final String current = filterConflictValue(conflict.getCurrentValue(), readableTargets);
    final String proposed = filterConflictValue(conflict.getProposedValue(), readableTargets);
    final boolean valid =
        (conflict.getBaseValue() == null || base != null)
            && (conflict.getCurrentValue() == null || current != null)
            && (conflict.getProposedValue() == null || proposed != null);
    return valid
        ? conflict.withBaseValue(base).withCurrentValue(current).withProposedValue(proposed)
        : null;
  }

  private static List<ChangeRef> filterChangeRefs(
      final List<ChangeRef> refs,
      final boolean hidePkg,
      final Set<String> refFields,
      final Set<UUID> readableTargets,
      final Set<String> hiddenKeys) {
    return listOrEmpty(refs).stream()
        .filter(ref -> isChangeRefVisible(ref, hidePkg, refFields, readableTargets, hiddenKeys))
        .toList();
  }

  private static boolean isChangeRefVisible(
      final ChangeRef ref,
      final boolean hidePkg,
      final Set<String> refFields,
      final Set<UUID> readableTargets,
      final Set<String> hiddenKeys) {
    boolean visible = !hidePkg || !AISkillVisibility.isPackageField(ref.getField());
    if (visible && refFields.contains(ref.getField()) && !nullOrEmpty(ref.getKey())) {
      visible =
          !hiddenKeys.contains(opKey(ref.getField(), ref.getKey()))
              && isReadableUuidKey(ref.getKey(), readableTargets);
    }
    return visible;
  }

  private static boolean isReadableUuidKey(final String key, final Set<UUID> readableTargets) {
    boolean readable = false;
    try {
      readable = readableTargets.contains(UUID.fromString(key));
    } catch (IllegalArgumentException ignored) {
      readable = false;
    }
    return readable;
  }

  private static String opKey(final String field, final String key) {
    return field + ":" + key;
  }

  private static void addParsedRefs(final String json, final List<EntityReference> target) {
    if (!nullOrEmpty(json)) {
      try {
        final JsonNode node = JsonUtils.readTree(json);
        if (node != null && node.isArray()) {
          for (final JsonNode element : node) {
            addSingleRef(element, target);
          }
        } else if (node != null && node.isObject()) {
          addSingleRef(node, target);
        }
      } catch (JsonParsingException | IllegalArgumentException e) {
        LOG.debug("Ignoring malformed approval reference JSON");
      }
    }
  }

  private static void addSingleRef(final JsonNode node, final List<EntityReference> target) {
    final EntityReference ref = JsonUtils.convertValue(node, EntityReference.class);
    if (ref != null && ref.getId() != null && !nullOrEmpty(ref.getType())) {
      target.add(ref);
    }
  }

  private static boolean isSingleRefReadable(final String json, final Set<UUID> readableTargets) {
    boolean readable = false;
    if (!nullOrEmpty(json)) {
      try {
        final JsonNode node = JsonUtils.readTree(json);
        if (node != null && node.isObject()) {
          final EntityReference ref = JsonUtils.convertValue(node, EntityReference.class);
          readable =
              ref != null
                  && ref.getId() != null
                  && !nullOrEmpty(ref.getType())
                  && readableTargets.contains(ref.getId());
        }
      } catch (JsonParsingException | IllegalArgumentException ignored) {
        readable = false;
      }
    }
    return readable;
  }

  private static String filterRefArrayJson(final String json, final Set<UUID> readableTargets) {
    String filtered = null;
    if (!nullOrEmpty(json)) {
      try {
        final JsonNode node = JsonUtils.readTree(json);
        if (node != null && node.isNull()) {
          filtered = json;
        } else if (node != null && node.isArray()) {
          final List<EntityReference> visible = new ArrayList<>();
          for (final JsonNode element : node) {
            final EntityReference ref = JsonUtils.convertValue(element, EntityReference.class);
            if (ref != null
                && ref.getId() != null
                && !nullOrEmpty(ref.getType())
                && readableTargets.contains(ref.getId())) {
              visible.add(ref);
            }
          }
          filtered = JsonUtils.pojoToJson(visible);
        }
      } catch (JsonParsingException | IllegalArgumentException ignored) {
        filtered = null;
      }
    }
    return filtered;
  }

  private static String filterConflictValue(final String json, final Set<UUID> readableTargets) {
    String filtered = null;
    if (!nullOrEmpty(json)) {
      try {
        final JsonNode node = JsonUtils.readTree(json);
        if (node != null && (node.isNull() || node.isArray())) {
          filtered = filterRefArrayJson(json, readableTargets);
        } else if (node != null && node.isObject() && isSingleRefReadable(json, readableTargets)) {
          filtered = json;
        }
      } catch (JsonParsingException | IllegalArgumentException ignored) {
        filtered = null;
      }
    }
    return filtered;
  }
}
