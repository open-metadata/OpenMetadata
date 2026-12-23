package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.resources.tags.TagLabelUtil.addDerivedTagsWithPreFetched;
import static org.openmetadata.service.resources.tags.TagLabelUtil.batchFetchDerivedTags;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.FieldInterface;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.jdbi3.ClassificationTagDAOs.TagUsageDAO;
import org.openmetadata.service.util.FullyQualifiedName;

/**
 * Filters on an entity's child fields (table and data-model columns, topic schema fields). {@code
 * tagFQNs}, {@code glossaryTermFQNs}, {@code hasDescription} and {@code dataTypes} mirror the
 * independent column filters in the UI. Values within each group are OR-ed; the groups are AND-ed
 * when several are present (matching AntD's cross-column filter semantics). A null {@code
 * hasDescription} does not filter on the description.
 */
@Slf4j
public record ChildFieldFilter(
    Set<String> tagFQNs,
    Set<String> glossaryTermFQNs,
    Boolean hasDescription,
    Set<String> dataTypes) {

  private static final String CSV_SEPARATOR = ",";
  private static final String CHILD_TAG_POSTFIX = ".%";

  public static final ChildFieldFilter NONE =
      new ChildFieldFilter(Set.of(), Set.of(), null, Set.of());

  public static ChildFieldFilter fromQueryParams(
      String tags, String glossaryTerms, Boolean hasDescription, String dataTypes) {
    return new ChildFieldFilter(
        parseCsv(tags), parseCsv(glossaryTerms), hasDescription, parseCsv(dataTypes));
  }

  public boolean hasTagFilter() {
    return !nullOrEmpty(tagFQNs) || !nullOrEmpty(glossaryTermFQNs);
  }

  /** {@code tagsByHash} holds the parent's child tags as {@link #resolveChildTags} returns them. */
  public boolean matches(FieldInterface field, Map<String, List<TagLabel>> tagsByHash) {
    return (!hasTagFilter() || matchesTags(field, tagsByHash))
        && matchesDescription(field)
        && matchesDataType(field);
  }

  /**
   * Resolve child tags the same way the child list responses (and therefore the UI filter
   * dropdown) see them: direct tag_usage rows enriched with glossary-derived tags. The raw DAO is
   * used so certification-classification tags are not stripped, keeping the filter consistent with
   * the tags shown on each child.
   */
  public Map<String, List<TagLabel>> resolveChildTags(TagUsageDAO tagUsageDAO, String parentFqn) {
    final Map<String, List<TagLabel>> directTagsByHash =
        hasTagFilter() ? tagUsageDAO.getTagsByPrefix(parentFqn, CHILD_TAG_POSTFIX, true) : Map.of();
    return nullOrEmpty(directTagsByHash) ? Map.of() : withDerivedTags(directTagsByHash);
  }

  public static String dataTypeOf(FieldInterface field) {
    final Object dataType =
        switch (field) {
          case Column column -> column.getDataType();
          case Field schemaField -> schemaField.getDataType();
          default -> null;
        };
    return Objects.toString(dataType, null);
  }

  // Blank counts as missing, as in ColumnMetadataGrouper.calculateGroupStatus.
  // ADR:2026-12-10-column-search-filters-on-the-description-with-a-three-way-hasdescription
  public static boolean hasDescription(FieldInterface field) {
    return !nullOrEmpty(field.getDescription()) && !field.getDescription().isBlank();
  }

  private boolean matchesTags(FieldInterface field, Map<String, List<TagLabel>> tagsByHash) {
    final List<TagLabel> tags =
        tagsByHash.get(FullyQualifiedName.buildHash(field.getFullyQualifiedName()));
    final Set<String> fieldTagFQNs =
        nullOrEmpty(tags)
            ? Set.of()
            : tags.stream().map(TagLabel::getTagFQN).collect(Collectors.toSet());
    return matchesGroup(fieldTagFQNs, tagFQNs) && matchesGroup(fieldTagFQNs, glossaryTermFQNs);
  }

  private boolean matchesDescription(FieldInterface field) {
    return hasDescription == null || hasDescription == hasDescription(field);
  }

  private boolean matchesDataType(FieldInterface field) {
    final String dataType = dataTypeOf(field);
    return nullOrEmpty(dataTypes) || (dataType != null && dataTypes.contains(dataType));
  }

  private static boolean matchesGroup(Set<String> fieldValues, Set<String> filterGroup) {
    return nullOrEmpty(filterGroup) || filterGroup.stream().anyMatch(fieldValues::contains);
  }

  private static Map<String, List<TagLabel>> withDerivedTags(
      Map<String, List<TagLabel>> directTagsByHash) {
    final Map<String, List<TagLabel>> derivedTagsMap = fetchDerivedTags(directTagsByHash);
    final Map<String, List<TagLabel>> effectiveTagsByHash = new HashMap<>();
    directTagsByHash.forEach(
        (hash, tags) ->
            effectiveTagsByHash.put(hash, addDerivedTagsWithPreFetched(tags, derivedTagsMap)));
    return effectiveTagsByHash;
  }

  private static Map<String, List<TagLabel>> fetchDerivedTags(
      Map<String, List<TagLabel>> directTagsByHash) {
    final List<TagLabel> allDirectTags =
        directTagsByHash.values().stream().flatMap(List::stream).toList();
    Map<String, List<TagLabel>> derivedTagsMap;
    try {
      derivedTagsMap = batchFetchDerivedTags(allDirectTags);
    } catch (RuntimeException ex) {
      LOG.warn("Failed to fetch derived tags for child field tag filter; matching direct tags", ex);
      derivedTagsMap = Map.of();
    }
    return derivedTagsMap;
  }

  private static Set<String> parseCsv(String csv) {
    return nullOrEmpty(csv)
        ? Set.of()
        : Arrays.stream(csv.split(CSV_SEPARATOR))
            .map(String::trim)
            .filter(value -> !value.isEmpty())
            .collect(Collectors.toUnmodifiableSet());
  }
}
