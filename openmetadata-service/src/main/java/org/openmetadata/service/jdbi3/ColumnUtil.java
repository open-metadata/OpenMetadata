package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.findChildren;
import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
    final ColumnNameMatches names = matchColumnNames(original, updated, columnMatch);
    // Repeated exact names (such as worksheet headers) share an FQN and keep legacy matching.
    return (first, second) ->
        (first.getName().equals(second.getName())
                || second.getName().equals(names.caseOnlyMatches().get(first.getName()))
                || names.repeatedNames().contains(first.getName()))
            && columnMatch.test(first, second);
  }

  record ColumnNameMatches(Set<String> repeatedNames, Map<String, String> caseOnlyMatches) {}

  static ColumnNameMatches matchColumnNames(
      final List<Column> original,
      final List<Column> updated,
      final BiPredicate<Column, Column> columnMatch) {
    final Set<String> repeatedNames = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    final Set<String> sharedNames = indexColumnNames(original, repeatedNames);
    sharedNames.retainAll(indexColumnNames(updated, repeatedNames));
    final Map<String, String> caseOnlyMatches =
        findCaseOnlyMatches(
            groupRenameCandidates(original, sharedNames, repeatedNames),
            groupRenameCandidates(updated, sharedNames, repeatedNames),
            columnMatch);
    caseOnlyMatches
        .entrySet()
        .removeIf(
            match ->
                sharedNames.contains(match.getKey()) || sharedNames.contains(match.getValue()));
    return new ColumnNameMatches(repeatedNames, caseOnlyMatches);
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

  private static Map<String, Map<String, List<Column>>> groupRenameCandidates(
      final List<Column> columns, final Set<String> sharedNames, final Set<String> repeatedNames) {
    // Shared names still count toward ambiguity where the updater uses legacy matching.
    return columns.stream()
        .filter(
            column ->
                !sharedNames.contains(column.getName()) || repeatedNames.contains(column.getName()))
        .collect(
            Collectors.groupingBy(
                Column::getName,
                () -> new TreeMap<>(String.CASE_INSENSITIVE_ORDER),
                Collectors.groupingBy(Column::getName)));
  }

  private static Map<String, String> findCaseOnlyMatches(
      final Map<String, Map<String, List<Column>>> original,
      final Map<String, Map<String, List<Column>>> updated,
      final BiPredicate<Column, Column> columnMatch) {
    final Map<String, String> matches = new HashMap<>();
    for (Map.Entry<String, Map<String, List<Column>>> group : original.entrySet()) {
      final Map<String, List<Column>> candidates = updated.getOrDefault(group.getKey(), Map.of());
      for (Map.Entry<String, List<Column>> stored : group.getValue().entrySet()) {
        final String incoming =
            findUniqueCompatibleName(stored.getValue(), candidates, columnMatch);
        if (incoming != null
            && stored
                .getKey()
                .equals(
                    findUniqueCompatibleName(
                        candidates.get(incoming), group.getValue(), columnMatch))) {
          // The list diff matches in both directions.
          matches.put(stored.getKey(), incoming);
          matches.put(incoming, stored.getKey());
        }
      }
    }
    return matches;
  }

  private static String findUniqueCompatibleName(
      final List<Column> columns,
      final Map<String, List<Column>> candidatesByName,
      final BiPredicate<Column, Column> columnMatch) {
    final List<String> matches =
        candidatesByName.entrySet().stream()
            .filter(
                entry ->
                    columns.stream()
                        .anyMatch(
                            column ->
                                entry.getValue().stream()
                                    .anyMatch(candidate -> columnMatch.test(column, candidate))))
            .map(Map.Entry::getKey)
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
}
