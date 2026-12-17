package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.findChildren;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.Field;
import org.openmetadata.schema.type.SearchIndexField;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.exception.CatalogExceptionMessage;
import org.openmetadata.service.util.FullyQualifiedName;

public final class ColumnUtil {
  private static final String ALL_COLUMNS = "all";

  private ColumnUtil() {}

  // ADR:2026-12-17-a-column-update-reserves-exact-names-before-case-only-renames
  static BiPredicate<Column, Column> disambiguateColumnMatch(
      final List<Column> original,
      final List<Column> updated,
      final BiPredicate<Column, Column> columnMatch) {
    final Set<String> repeatedNames = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    final Set<String> originalNames = indexColumnNames(original, repeatedNames);
    final Set<String> updatedNames = indexColumnNames(updated, repeatedNames);
    final Map<String, List<Column>> unmatchedOriginal =
        groupUnmatchedColumns(original, updatedNames);
    final Map<String, List<Column>> unmatchedUpdated =
        groupUnmatchedColumns(updated, originalNames);
    final Map<String, String> caseOnlyMatches =
        findCaseOnlyMatches(unmatchedOriginal, unmatchedUpdated, columnMatch);
    // Repeated exact names (such as worksheet headers) share an FQN and keep legacy matching.
    return (first, second) ->
        (first.getName().equals(second.getName())
                || second.getName().equals(caseOnlyMatches.get(first.getName()))
                || repeatedNames.contains(first.getName()))
            && columnMatch.test(first, second);
  }

  private static Set<String> indexColumnNames(
      final List<Column> columns, final Set<String> repeatedNames) {
    final Set<String> names = new HashSet<>();
    for (Column column : columns) {
      if (!names.add(column.getName())) {
        repeatedNames.add(column.getName());
      }
    }
    return names;
  }

  private static Map<String, List<Column>> groupUnmatchedColumns(
      final List<Column> columns, final Set<String> otherNames) {
    // Reserve exact names across type changes so the add/delete path can carry metadata forward.
    return columns.stream()
        .filter(column -> !otherNames.contains(column.getName()))
        .collect(
            Collectors.groupingBy(
                Column::getName,
                () -> new TreeMap<>(String.CASE_INSENSITIVE_ORDER),
                Collectors.toList()));
  }

  private static Map<String, String> findCaseOnlyMatches(
      final Map<String, List<Column>> unmatchedOriginal,
      final Map<String, List<Column>> unmatchedUpdated,
      final BiPredicate<Column, Column> columnMatch) {
    final Map<String, String> matches = new HashMap<>();
    for (Map.Entry<String, List<Column>> group : unmatchedOriginal.entrySet()) {
      final List<Column> candidates = unmatchedUpdated.getOrDefault(group.getKey(), List.of());
      for (Column stored : group.getValue()) {
        final Column incoming = findUniqueColumnMatch(stored, candidates, columnMatch);
        if (incoming != null
            && findUniqueColumnMatch(incoming, group.getValue(), columnMatch) == stored) {
          // The list diff matches in both directions.
          matches.put(stored.getName(), incoming.getName());
          matches.put(incoming.getName(), stored.getName());
        }
      }
    }
    return matches;
  }

  private static Column findUniqueColumnMatch(
      final Column column,
      final List<Column> candidates,
      final BiPredicate<Column, Column> columnMatch) {
    final List<Column> matches =
        candidates.stream()
            .filter(candidate -> columnMatch.test(column, candidate))
            .limit(2)
            .toList();
    return matches.size() == 1 ? matches.getFirst() : null;
  }

  /**
   * Resolves a column by a dotted path relative to the table, walking nested children. Segments
   * are quoted-aware (a column literally named {@code a.b} arrives as {@code "a.b"} in an
   * entityLink) and matched case-exactly first, then case-insensitively.
   */
  public static Column resolveColumnByPath(List<Column> columns, String columnPath) {
    List<Column> chain = resolveColumnChainByPath(columns, columnPath);
    return chain.isEmpty() ? null : chain.getLast();
  }

  /**
   * The chain of columns a dotted path walks through — each ancestor first, the resolved column
   * last — or empty when the path matches no column. Same quoted/case rules as {@link
   * #resolveColumnByPath}.
   */
  public static List<Column> resolveColumnChainByPath(List<Column> columns, String columnPath) {
    if (nullOrEmpty(columnPath)) {
      return List.of();
    }
    List<Column> chain = new ArrayList<>();
    // Only paths the Fqn grammar accepts split into segments; anything else (raw names carrying a
    // quote at an edge, empty segments) must fall through to the whole-name match, not 500.
    if (FullyQualifiedName.isValid(columnPath)
        && matchPathChain(columns, List.of(FullyQualifiedName.split(columnPath)), chain)) {
      return chain;
    }
    // Legacy entityLinks carry a dotted column name unquoted; when the walk fails, the whole
    // path may be one literal column name.
    Column wholeName = findColumnByName(columns, FullyQualifiedName.unquoteName(columnPath));
    return wholeName == null ? List.of() : List.of(wholeName);
  }

  private static boolean matchPathChain(
      List<Column> columns, List<String> segments, List<Column> chain) {
    String head = segments.getFirst();
    Column matchedColumn = findColumnByName(columns, FullyQualifiedName.unquoteName(head));
    if (matchedColumn == null) {
      return false;
    }
    chain.add(matchedColumn);
    if (segments.size() == 1) {
      return true;
    }
    return matchPathChain(
        listOrEmpty(matchedColumn.getChildren()), segments.subList(1, segments.size()), chain);
  }

  /**
   * Same contract as {@link org.openmetadata.service.jdbi3.EntityRepository#validateColumn(Table,
   * String, Boolean)} but resolves nested paths; {@code all} is accepted as "every column".
   */
  public static void validateColumnPath(List<Column> columns, String columnPath) {
    if (columnPath.equalsIgnoreCase(ALL_COLUMNS)
        || resolveColumnByPath(columns, columnPath) != null) {
      return;
    }
    throw new IllegalArgumentException("Invalid column name " + columnPath);
  }

  /**
   * Appends a column path to a table FQN, adding each segment separately: {@code address.city}
   * stays two FQN segments, while a column literally named {@code a.b} stays one quoted segment.
   * {@code FullyQualifiedName.add} would quote the whole dotted path as a single segment, so an
   * entityFQN built with it can never be parsed back into the nested path. Paths the Fqn grammar
   * cannot split are quoted whole, matching the whole-name fallback of {@link
   * #resolveColumnByPath}.
   */
  public static String columnFqn(String tableFqn, String columnPath) {
    if (nullOrEmpty(tableFqn)) {
      return tableFqn;
    }
    if (nullOrEmpty(columnPath)) {
      return tableFqn;
    }
    if (!FullyQualifiedName.isValid(columnPath)) {
      return FullyQualifiedName.add(tableFqn, columnPath);
    }
    String fqn = tableFqn;
    for (String segment : FullyQualifiedName.split(columnPath)) {
      fqn = FullyQualifiedName.add(fqn, segment);
    }
    return fqn;
  }

  private static Column findColumnByName(List<Column> columns, String name) {
    for (Column column : columns) {
      if (column.getName().equals(name)) {
        return column;
      }
    }
    for (Column column : columns) {
      if (column.getName().equalsIgnoreCase(name)) {
        return column;
      }
    }
    return null;
  }

  public static List<Column> cloneWithoutTags(List<Column> columns) {
    if (nullOrEmpty(columns)) {
      return columns;
    }
    List<Column> copy = new ArrayList<>();
    columns.forEach(c -> copy.add(cloneWithoutTags(c)));
    return copy;
  }

  private static Column cloneWithoutTags(Column column) {
    List<Column> children = cloneWithoutTags(column.getChildren());
    return new Column()
        .withDescription(column.getDescription())
        .withName(column.getName())
        .withDisplayName(column.getDisplayName())
        .withFullyQualifiedName(column.getFullyQualifiedName())
        .withArrayDataType(column.getArrayDataType())
        .withConstraint(column.getConstraint())
        .withDataTypeDisplay(column.getDataTypeDisplay())
        .withDataType(column.getDataType())
        .withDataLength(column.getDataLength())
        .withPrecision(column.getPrecision())
        .withScale(column.getScale())
        .withOrdinalPosition(column.getOrdinalPosition())
        .withJsonSchema(column.getJsonSchema())
        .withExtension(column.getExtension())
        .withChildren(children);
  }

  public static void setColumnFQN(String parentFQN, List<Column> columns) {
    columns.forEach(
        c -> {
          FullyQualifiedName.validateFqnName(c.getName());
          String columnFqn = FullyQualifiedName.add(parentFQN, c.getName());
          c.setFullyQualifiedName(columnFqn);
          if (c.getChildren() != null) {
            setColumnFQN(columnFqn, c.getChildren());
          }
        });
  }

  // Validate if a given column exists in the table
  public static void validateColumnFQN(List<Column> columns, String columnFQN) {
    boolean exists = findChildren(columns, "getChildren", columnFQN);
    if (!exists) {
      throw new IllegalArgumentException(CatalogExceptionMessage.invalidColumnFQN(columnFQN));
    }
  }

  // validate if a given field exists in the topic
  public static void validateFieldFQN(List<Field> fields, String fieldFQN) {
    boolean exists = findChildren(fields, "getChildren", fieldFQN);
    if (!exists) {
      throw new IllegalArgumentException(
          CatalogExceptionMessage.invalidFieldName("field", fieldFQN));
    }
  }

  public static void validateSearchIndexFieldFQN(List<SearchIndexField> fields, String fieldFQN) {
    boolean exists = findChildren(fields, "getChildren", fieldFQN);
    if (!exists) {
      throw new IllegalArgumentException(
          CatalogExceptionMessage.invalidFieldName("field", fieldFQN));
    }
  }

  public static Set<String> getAllTags(Column column) {
    Set<String> tags = new HashSet<>();
    if (!listOrEmpty(column.getTags()).isEmpty()) {
      tags.addAll(column.getTags().stream().map(TagLabel::getTagFQN).collect(Collectors.toSet()));
    }
    for (Column c : listOrEmpty(column.getChildren())) {
      tags.addAll(getAllTags(c));
    }
    return tags;
  }

  /**
   * Finds a column by its Fully Qualified Name (FQN).
   */
  public static Column findColumn(List<Column> columns, String columnFqn) {
    for (Column column : columns) {
      if (column.getFullyQualifiedName().equals(columnFqn)) {
        return column;
      }
      if (column.getChildren() != null) {
        Column childColumn = findColumn(column.getChildren(), columnFqn);
        if (childColumn != null) {
          return childColumn;
        }
      }
    }
    return null;
  }

  /**
   * Adds or updates a column within the given column list.
   * If the column exists, it updates its values.
   * If the column does not exist, it adds it to the list.
   */
  public static void addOrUpdateColumn(List<Column> columns, Column newColumn) {
    Optional<Column> existingColumn =
        columns.stream()
            .filter(col -> col.getFullyQualifiedName().equals(newColumn.getFullyQualifiedName()))
            .findFirst();

    if (existingColumn.isPresent()) {
      // Update existing column
      Column col = existingColumn.get();
      col.withDisplayName(newColumn.getDisplayName())
          .withDescription(newColumn.getDescription())
          .withDataType(newColumn.getDataType())
          .withDataTypeDisplay(newColumn.getDataTypeDisplay())
          .withDataLength(newColumn.getDataLength())
          .withChildren(newColumn.getChildren())
          .withArrayDataType(newColumn.getArrayDataType());
    } else {
      // Add new column
      columns.add(newColumn);
    }
  }
}
