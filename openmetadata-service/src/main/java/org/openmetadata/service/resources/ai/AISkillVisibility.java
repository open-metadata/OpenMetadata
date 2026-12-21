package org.openmetadata.service.resources.ai;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;
import static org.openmetadata.service.security.mask.PIIMasker.MASKED_VALUE;

import jakarta.json.JsonObject;
import jakarta.json.JsonPatch;
import jakarta.json.JsonValue;
import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.exception.JsonParsingException;
import org.openmetadata.schema.type.ChangeDescription;
import org.openmetadata.schema.type.ChangeEvent;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.FieldChange;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.BadRequestException;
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

  // These stored sources can contain references whose targets need independent authorization.
  private static final Set<String> UNPROJECTED_SOURCES =
      Set.of(
          "",
          "/",
          "/" + USED_BY_AGENTS,
          "/" + DATA_SOURCES,
          "/changeDescription",
          "/incrementalChangeDescription");
  private static final Set<String> SKILL_FIELDS = Set.copyOf(Entity.getEntityFields(AISkill.class));

  private AISkillVisibility() {}

  /** Read prerequisites are resolved from the pointers alone, before evaluating any operation. */
  public static boolean requiresPackageRead(final JsonPatch patch) {
    boolean readsBody = false;
    for (final JsonValue entry : patch.toJsonArray()) {
      final JsonObject operation = entry.asJsonObject();
      final String op = operation.getString("op", "");
      final String source =
          switch (op.toLowerCase(Locale.ROOT)) {
            case "copy", "move" -> operation.getString("from", "");
            case "test" -> operation.getString("path", "");
            default -> null;
          };
      if (source != null) {
        final int separator = source.indexOf('/', 1);
        final String field = separator < 0 ? source : source.substring(0, separator);
        if (UNPROJECTED_SOURCES.contains(field)) {
          throw new BadRequestException(
              "A skill patch cannot read a whole document, filtered reference list or change history");
        }
        readsBody |= field.equals("/" + INSTRUCTIONS) || field.equals("/" + FILES);
      }
    }
    return readsBody;
  }

  /** Generic MCP responses describe working metadata. Only an explicit package read resolves a release. */
  public static AISkill metadataCopy(
      AISkill skill, ViewPermissionFilter permissions, SecurityContext caller) {
    final AISkill metadata = visibleCopy(skill, permissions, caller);
    metadata.setInstructions(null);
    metadata.setFiles(null);
    metadata.setIncrementalChangeDescription(null);
    final ChangeDescription changes = metadata.getChangeDescription();
    if (changes != null) {
      metadata.setChangeDescription(
          new ChangeDescription()
              .withFieldsAdded(namesOnly(changes.getFieldsAdded()))
              .withFieldsUpdated(namesOnly(changes.getFieldsUpdated()))
              .withFieldsDeleted(namesOnly(changes.getFieldsDeleted())));
    }
    return metadata;
  }

  private static List<FieldChange> namesOnly(final List<FieldChange> changes) {
    return listOrEmpty(changes).stream()
        .map(FieldChange::getName)
        .filter(Objects::nonNull)
        .map(name -> name.split("\\.", 2)[0])
        .filter(SKILL_FIELDS::contains)
        .distinct()
        .map(name -> new FieldChange().withName(name))
        .toList();
  }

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

  /** Applies the version-history policy to the snapshots and changes on a page of skill events. */
  public static void redactAuditEvents(
      List<ChangeEvent> events, ViewPermissionFilter permissions, SecurityContext caller) {
    final List<AISkill> snapshots = new ArrayList<>();
    final List<ChangeEvent> encoded = new ArrayList<>();
    for (final ChangeEvent event : events) {
      // The event can carry changes even when it has no entity snapshot.
      snapshots.add(
          new AISkill()
              .withId(event.getEntityId())
              .withChangeDescription(event.getChangeDescription())
              .withIncrementalChangeDescription(event.getIncrementalChangeDescription()));
      if (event.getEntity() != null && !(event.getEntity() instanceof EntityReference)) {
        final AISkill skill = auditSnapshot(event);
        if (skill != null && event.getEntity() instanceof String) {
          encoded.add(event);
        }
        if (skill != null) {
          snapshots.add(skill);
        }
        event.setEntity(skill);
      }
    }
    redact(snapshots, permissions, caller, REFERENCE_FIELDS);
    encoded.forEach(event -> event.setEntity(JsonUtils.pojoToJson(event.getEntity())));
  }

  private static AISkill auditSnapshot(ChangeEvent event) {
    AISkill snapshot = null;
    try {
      final AISkill parsed = JsonUtils.readOrConvertValueLenient(event.getEntity(), AISkill.class);
      if (parsed != null
          && (parsed.getId() == null || Objects.equals(parsed.getId(), event.getEntityId()))) {
        snapshot = parsed.withId(event.getEntityId());
      }
    } catch (JsonParsingException | IllegalArgumentException e) {
      LOG.debug("Withholding an unreadable skill audit snapshot for event {}", event.getId());
    }
    return snapshot;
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
            skills.stream()
                .map(AISkill::getId)
                .filter(Objects::nonNull)
                .distinct()
                .map(id -> new EntityReference().withType(Entity.AI_SKILL).withId(id))
                .toList());
    final List<ReferenceValues> lists = new ArrayList<>();
    for (AISkill skill : skills) {
      final boolean showBody = skill.getId() != null && canReadBody.contains(skill.getId());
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
            || (!showBody && isPackageField(name)));
  }

  public static boolean isPackageField(final String name) {
    return name != null && (name.startsWith(INSTRUCTIONS) || name.startsWith(FILES));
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
