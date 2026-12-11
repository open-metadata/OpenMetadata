package org.openmetadata.service.resources.ai;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;
import static org.openmetadata.service.security.mask.PIIMasker.MASKED_VALUE;

import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.resources.EntityResource.ReferenceListField;
import org.openmetadata.service.security.ViewPermissionFilter;

/** The parts of a Skill response the caller can read, including values copied into version history. */
@Slf4j
public final class AISkillVisibility {
  static final String INSTRUCTIONS = "instructions";
  static final String FILES = "files";
  static final String USED_BY_AGENTS = "usedByAgents";
  static final String DATA_SOURCES = "dataSources";
  static final List<ReferenceListField<AISkill>> REFERENCE_FIELDS =
      List.of(
          new ReferenceListField<>(
              USED_BY_AGENTS, AISkill::getUsedByAgents, AISkill::setUsedByAgents, true),
          new ReferenceListField<>(
              DATA_SOURCES, AISkill::getDataSources, AISkill::setDataSources, true));

  private AISkillVisibility() {}

  public static AISkill visibleCopy(
      AISkill skill, ViewPermissionFilter permissions, SecurityContext caller) {
    final AISkill visible = JsonUtils.deepCopy(skill, AISkill.class);
    if (!getSubjectContext(caller).isAdmin()) {
      redact(List.of(visible), permissions, caller, REFERENCE_FIELDS);
    }
    return visible;
  }

  /** Live GET and list already filtered their top-level references in EntityResource. */
  static void redactRead(
      List<AISkill> skills, ViewPermissionFilter permissions, SecurityContext caller) {
    if (!getSubjectContext(caller).isAdmin()) {
      redact(skills, permissions, caller, List.of());
    }
  }

  private static void redact(
      List<AISkill> skills,
      ViewPermissionFilter permissions,
      SecurityContext caller,
      List<ReferenceListField<AISkill>> referenceFields) {
    // Evaluate current policy even for old snapshots. Checking the snapshot's historical tags or
    // owners would keep privileges that have since been revoked.
    final Set<UUID> canReadBody =
        permissions.viewableIds(
            caller,
            MetadataOperation.VIEW_ALL,
            skills.stream().map(AISkill::getEntityReference).toList());
    final List<ReferenceValues> lists = new ArrayList<>();
    for (AISkill skill : skills) {
      final boolean showBody = canReadBody.contains(skill.getId());
      if (!showBody) {
        // The response schema requires nonempty instructions even for metadata-only discovery.
        skill.setInstructions(MASKED_VALUE);
        skill.setFiles(null);
      }
      for (var field : referenceFields) {
        final var refs = field.getter().apply(skill);
        if (!nullOrEmpty(refs)) {
          lists.add(new ReferenceValues(refs, visible -> field.setter().accept(skill, visible)));
        }
      }
      projectChanges(skill.getChangeDescription(), showBody, lists);
      projectChanges(skill.getIncrementalChangeDescription(), showBody, lists);
    }
    final Set<UUID> readable =
        permissions.viewableIds(
            caller, lists.stream().flatMap(list -> list.refs().stream()).toList());
    lists.forEach(list -> list.retain(readable));
  }

  private record ReferenceValues(
      List<EntityReference> refs, Consumer<List<EntityReference>> write) {
    void retain(Set<UUID> readable) {
      final var visible =
          refs.stream()
              .filter(
                  ref ->
                      ref != null
                          && ref.getType() != null
                          && ref.getId() != null
                          && readable.contains(ref.getId()))
              .toList();
      if (visible.size() != refs.size()) {
        write.accept(visible);
      }
    }
  }

  private static void projectChanges(
      ChangeDescription change, boolean showBody, List<ReferenceValues> lists) {
    if (change != null) {
      Stream.of(change.getFieldsAdded(), change.getFieldsUpdated(), change.getFieldsDeleted())
          .filter(Objects::nonNull)
          .forEach(fields -> fields.removeIf(field -> hideChange(field, showBody, lists)));
      if (change.getChangeSummary() != null) {
        change
            .getChangeSummary()
            .getAdditionalProperties()
            .keySet()
            .removeIf(name -> hideField(name, showBody));
      }
    }
  }

  private static boolean hideChange(
      FieldChange field, boolean showBody, List<ReferenceValues> lists) {
    final String name = field.getName();
    if (USED_BY_AGENTS.equals(name) || DATA_SOURCES.equals(name)) {
      collectChangeValue(field.getOldValue(), field::setOldValue, lists);
      collectChangeValue(field.getNewValue(), field::setNewValue, lists);
    }
    return hideField(name, showBody);
  }

  private static boolean hideField(String name, boolean showBody) {
    // A nested reference change cannot identify its target independently, and its path can name it.
    return name != null
        && (nestedReference(name, USED_BY_AGENTS)
            || nestedReference(name, DATA_SOURCES)
            || (!showBody && (name.startsWith(INSTRUCTIONS) || name.startsWith(FILES))));
  }

  private static boolean nestedReference(String name, String field) {
    return name.startsWith(field) && !name.equals(field);
  }

  private static void collectChangeValue(
      Object value, Consumer<Object> write, List<ReferenceValues> lists) {
    if (value != null) {
      try {
        final List<EntityReference> refs =
            listOrEmpty(JsonUtils.readOrConvertValues(value, EntityReference.class));
        lists.add(
            new ReferenceValues(
                refs,
                visible ->
                    write.accept(
                        value instanceof String ? JsonUtils.pojoToJson(visible) : visible)));
      } catch (JsonParsingException | IllegalArgumentException ex) {
        // Without identifiable targets an older or malformed change value cannot be authorized.
        LOG.debug("Hiding unrecognized Skill reference change value");
        write.accept(null);
      }
    }
  }
}
