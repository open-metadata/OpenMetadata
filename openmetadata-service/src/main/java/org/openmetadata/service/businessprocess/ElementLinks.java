package org.openmetadata.service.businessprocess;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.openmetadata.schema.api.data.BusinessProcessLinkTarget;
import org.openmetadata.schema.api.data.BusinessProcessLinks;
import org.openmetadata.schema.api.data.BusinessProcessUsage;
import org.openmetadata.schema.api.data.BusinessProcessUsageList;
import org.openmetadata.schema.type.BusinessProcessElementLink;
import org.openmetadata.schema.type.BusinessProcessRestrictedLinks;
import org.openmetadata.schema.type.BusinessProcessStep;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.businessprocess.BpmnGraph.Step;
import org.openmetadata.service.businessprocess.BpmnGraph.Steps;

/**
 * The rules for links between a diagram's elements and catalog entities. One row per linked entity
 * holds every element linked to it, so a link is an element id in that row. A row keeps two sets:
 * the links staged in the draft, and the ones the last publish made public. No database access.
 */
public final class ElementLinks {
  /** By element, then by the linked entity's type and fully qualified name. */
  private static final Comparator<BusinessProcessElementLink> LINK_ORDER =
      Comparator.comparing(BusinessProcessElementLink::getElementId)
          .thenComparing(link -> link.getEntity().getType())
          .thenComparing(link -> link.getEntity().getFullyQualifiedName());

  private static final Comparator<BusinessProcessUsage> USAGE_ORDER =
      Comparator.comparing(usage -> usage.getBusinessProcess().getName());

  /**
   * The most links one change may add and remove together. Each change takes an EditLineage check
   * per linked entity and is applied under the entity's row lock, with a row write per linked
   * entity, so the cap, checked before either, keeps one request short; a larger edit is sent as
   * several changes.
   */
  public static final int MAX_CHANGES = 1_000;

  private ElementLinks() {}

  /** Refuses a change that names more links than {@link #MAX_CHANGES}. */
  public static void requireWithinLimit(Collection<?> adds, Collection<?> removes) {
    if (adds.size() + removes.size() > MAX_CHANGES) {
      throw new IllegalArgumentException(
          "A change may add and remove at most %d links; this one names %d"
              .formatted(MAX_CHANGES, adds.size() + removes.size()));
    }
  }

  /** Which of a row's two sets a reader asks for. */
  public enum Scope {
    PUBLISHED,
    DRAFT;

    public static Scope of(String value) {
      return Arrays.stream(values())
          .filter(scope -> scope.name().toLowerCase(Locale.ROOT).equals(value))
          .findFirst()
          .orElseThrow(() -> new IllegalArgumentException("scope must be 'published' or 'draft'"));
    }
  }

  public record Target(UUID id, String type) {}

  /** One link, named by ids only. */
  public record Key(String elementId, UUID entityId, String entityType) {
    public static Key of(BusinessProcessElementLink link) {
      return new Key(link.getElementId(), link.getEntity().getId(), link.getEntity().getType());
    }

    public Target target() {
      return new Target(entityId, entityType);
    }
  }

  /**
   * The stored value of one row. {@code draft} is what the designer edits; {@code elementIds} is
   * what the last publish made public, kept with the steps of the published document that use the
   * linked entity, so the entity's own page lists them without reading the document.
   */
  public record Row(
      List<String> draft, List<String> elementIds, List<BusinessProcessStep> steps, int stepCount) {
    public static final Row EMPTY = new Row(List.of(), List.of(), List.of(), 0);

    public Row {
      draft = listOrEmpty(draft);
      elementIds = listOrEmpty(elementIds);
      steps = listOrEmpty(steps);
    }

    public static Row read(String json) {
      return nullOrEmpty(json) ? EMPTY : JsonUtils.readValue(json, Row.class);
    }

    /** The row after a link edit: the draft set changes and what is public stays. */
    public Row staged(Collection<String> draftElementIds) {
      return new Row(draftElementIds.stream().sorted().toList(), elementIds, steps, stepCount);
    }

    /** The row after a publish of the indexed graph: the draft set becomes public. */
    public Row published(BpmnGraph.Index index) {
      Steps used = index.steps(draft);
      return new Row(
          draft, draft, used.steps().stream().map(ElementLinks::step).toList(), used.total());
    }

    public List<String> elementIds(Scope scope) {
      return scope == Scope.DRAFT ? draft : elementIds;
    }

    /** True when the draft holds a link edit that is not public yet. */
    public boolean hasUnpublishedEdit() {
      return !draft.equals(elementIds);
    }

    /** A row with no link in either set is not stored. */
    public boolean holdsNothing() {
      return draft.isEmpty() && elementIds.isEmpty();
    }
  }

  /**
   * The rows a publish of {@code graph} changes, as they then are. The graph is indexed once for
   * all of them: a draft can link thousands of entities to a diagram of thousands of elements.
   */
  public static Map<Target, Row> published(Map<Target, Row> rows, BpmnGraph graph) {
    BpmnGraph.Index index = graph.index();
    Map<Target, Row> changed = new HashMap<>();
    rows.forEach(
        (target, row) -> {
          Row published = row.published(index);
          if (!published.equals(row)) {
            changed.put(target, published);
          }
        });
    return changed;
  }

  /** Every element kind that can carry links, with the entity types it links to, sorted. */
  public static List<BusinessProcessLinkTarget> linkTargets() {
    return Arrays.stream(BpmnKind.values())
        .filter(BpmnKind::isLinkable)
        .map(
            kind ->
                new BusinessProcessLinkTarget()
                    .withKind(kind.xmlName())
                    .withEntityTypes(kind.linkTargets().stream().sorted().toList()))
        .toList();
  }

  /** Refuses a link the draft cannot carry. A removal is never checked: its element may be gone. */
  public static void validate(BpmnGraph graph, Collection<Key> adds) {
    BpmnGraph.Index index = graph.index();
    adds.forEach(key -> validate(index, key));
  }

  private static void validate(BpmnGraph.Index index, Key key) {
    BpmnKind kind =
        index
            .kindOf(key.elementId())
            .orElseThrow(
                () ->
                    new IllegalArgumentException(
                        "Element '%s' is not in the draft".formatted(key.elementId())));
    if (!kind.isLinkable()) {
      throw new IllegalArgumentException(
          "Element '%s' (%s) cannot carry links".formatted(key.elementId(), kind.xmlName()));
    }
    if (!kind.linkTargets().contains(key.entityType())) {
      throw new IllegalArgumentException(
          "Element '%s' (%s) links to %s, not to '%s'"
              .formatted(
                  key.elementId(),
                  kind.xmlName(),
                  kind.linkTargets().stream().sorted().toList(),
                  key.entityType()));
    }
  }

  /**
   * Applies {@code adds} then {@code removes} to the draft sets of {@code rows} and returns each
   * row that changes, as it then is. A link that is already there, or already gone, changes
   * nothing, and a link named in both ends up removed.
   */
  public static Map<Target, Row> stage(
      Map<Target, Row> rows, Collection<Key> adds, Collection<Key> removes) {
    Set<Key> removing = new HashSet<>(removes);
    Map<Target, SortedSet<String>> drafts = new HashMap<>();
    adds.stream()
        .filter(key -> !isLinked(rows, key) && !removing.contains(key))
        .forEach(key -> draft(drafts, rows, key.target()).add(key.elementId()));
    removing.stream()
        .filter(key -> isLinked(rows, key))
        .forEach(key -> draft(drafts, rows, key.target()).remove(key.elementId()));
    return drafts.entrySet().stream()
        .collect(
            Collectors.toMap(
                Entry::getKey,
                draft -> rows.getOrDefault(draft.getKey(), Row.EMPTY).staged(draft.getValue())));
  }

  private static boolean isLinked(Map<Target, Row> rows, Key key) {
    return rows.getOrDefault(key.target(), Row.EMPTY).draft().contains(key.elementId());
  }

  private static SortedSet<String> draft(
      Map<Target, SortedSet<String>> drafts, Map<Target, Row> rows, Target target) {
    return drafts.computeIfAbsent(
        target, absent -> new TreeSet<>(rows.getOrDefault(target, Row.EMPTY).draft()));
  }

  private static BusinessProcessStep step(Step step) {
    return new BusinessProcessStep()
        .withId(step.id())
        .withName(step.name())
        .withAccess(BusinessProcessStep.Access.fromValue(step.access().value()));
  }

  /**
   * Every link the {@code rows} hold in {@code scope}, in link order. A link whose element {@code
   * graph} lacks is dangling, and a link to a soft-deleted entity says so. A row whose entity is
   * not in {@code entities} no longer has one, and is left out.
   */
  public static List<BusinessProcessElementLink> links(
      BpmnGraph graph, Map<Target, Row> rows, Scope scope, Map<UUID, EntityReference> entities) {
    BpmnGraph.Index index = graph.index();
    return rows.entrySet().stream()
        .filter(row -> entities.containsKey(row.getKey().id()))
        .flatMap(
            row -> links(index, entities.get(row.getKey().id()), row.getValue().elementIds(scope)))
        .sorted(LINK_ORDER)
        .toList();
  }

  private static Stream<BusinessProcessElementLink> links(
      BpmnGraph.Index index, EntityReference entity, Collection<String> elementIds) {
    return elementIds.stream()
        .map(
            elementId ->
                new BusinessProcessElementLink()
                    .withElementId(elementId)
                    .withEntity(entity)
                    .withDangling(index.kindOf(elementId).isEmpty())
                    .withDeleted(Boolean.TRUE.equals(entity.getDeleted())));
  }

  /**
   * The links to entities the caller may view. A link to any other entity is left out, and only
   * counted against its element: neither the entity nor its type is disclosed.
   */
  public static BusinessProcessLinks shown(
      List<BusinessProcessElementLink> links, Set<UUID> hiddenIds) {
    Map<Boolean, List<BusinessProcessElementLink>> byHidden =
        links.stream()
            .collect(
                Collectors.partitioningBy(link -> hiddenIds.contains(link.getEntity().getId())));
    return new BusinessProcessLinks()
        .withLinks(byHidden.get(false))
        .withHiddenLinks(byHidden.get(true).size())
        .withRestricted(restricted(byHidden.get(true)))
        .withLinkTargets(linkTargets());
  }

  private static List<BusinessProcessRestrictedLinks> restricted(
      List<BusinessProcessElementLink> hidden) {
    return hidden.stream()
        .collect(
            Collectors.groupingBy(
                BusinessProcessElementLink::getElementId, TreeMap::new, Collectors.counting()))
        .entrySet()
        .stream()
        .map(
            count ->
                new BusinessProcessRestrictedLinks()
                    .withElementId(count.getKey())
                    .withCount(count.getValue().intValue()))
        .toList();
  }

  /** What an entity's own page shows of one business process that links to it. */
  public static BusinessProcessUsage usage(EntityReference businessProcess, Row row) {
    return new BusinessProcessUsage()
        .withBusinessProcess(businessProcess)
        .withElementIds(row.elementIds())
        .withSteps(row.steps())
        .withStepCount(row.stepCount());
  }

  /**
   * The first {@code limit} usages, sorted by name, by business processes the caller may view, and
   * how many there are.
   */
  public static BusinessProcessUsageList shownUsages(
      List<BusinessProcessUsage> usages, Set<UUID> hiddenIds, int limit) {
    List<BusinessProcessUsage> shown =
        usages.stream()
            .filter(usage -> !hiddenIds.contains(usage.getBusinessProcess().getId()))
            .sorted(USAGE_ORDER)
            .toList();
    return new BusinessProcessUsageList()
        .withData(shown.stream().limit(limit).toList())
        .withTotal(shown.size());
  }
}
