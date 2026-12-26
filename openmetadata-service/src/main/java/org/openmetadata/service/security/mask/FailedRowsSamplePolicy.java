package org.openmetadata.service.security.mask;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnConstraint;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.util.FullyQualifiedName;

/** Current catalog classification for failed-row samples, including built-in table comparisons. */
@Slf4j
public final class FailedRowsSamplePolicy {
  private static final String DIFF_TYPE = "diffType";
  private static final String DIFF_TYPE_KEY = columnKey(DIFF_TYPE);
  private static final Set<String> DIFF_MARKERS = Set.of("+", "-");
  private static final Set<String> UNSAFE_COMPARISON_OVERRIDES =
      Set.of("service2Url", "table1.keyColumns");
  private static final ObjectReader PARAMETER_READER =
      JsonUtils.getObjectMapper()
          .reader()
          .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .with(JsonReadFeature.ALLOW_SINGLE_QUOTES.mappedFeature())
          .with(JsonReadFeature.ALLOW_TRAILING_COMMA.mappedFeature());

  private FailedRowsSamplePolicy() {}

  private record ColumnState(Column column, boolean inheritedSensitive) {}

  public static boolean hasValidShape(TableData data) {
    final List<String> columns = data.getColumns();
    final List<List<Object>> rows = data.getRows();
    return columns != null
        && rows != null
        && rows.stream().allMatch(row -> row != null && row.size() == columns.size());
  }

  public static TableData mask(TableData data, Table table) {
    Map<String, List<ColumnState>> columns = columns(table);
    List<Boolean> mask =
        data.getColumns().stream().map(name -> !plain(name, table, columns)).toList();
    return maskPositions(data, mask);
  }

  public record TableDiffSettings(
      String tableFqn, String keyColumns, String comparisonKeyColumns, boolean unsafeOverride) {
    public static TableDiffSettings fromParameters(List<TestCaseParameterValue> parameters) {
      Map<String, String> values = new HashMap<>();
      for (TestCaseParameterValue parameter : listOrEmpty(parameters)) {
        if (parameter == null
            || parameter.getName() == null
            || values.containsKey(parameter.getName())) {
          throw new IllegalArgumentException("Ambiguous TableDiff parameters");
        }
        values.put(parameter.getName(), parameter.getValue());
      }
      boolean unsafeOverride =
          UNSAFE_COMPARISON_OVERRIDES.stream()
                  .anyMatch(name -> values.get(name) != null && !values.get(name).isBlank())
              || hasExtraColumnsOverride(values.get("table1.extraColumns"))
              || hasExtraColumnsOverride(values.get("table2.extraColumns"));
      return new TableDiffSettings(
          values.get("table2"),
          values.get("keyColumns"),
          values.get("table2.keyColumns"),
          unsafeOverride);
    }
  }

  public static TableData maskComparison(
      TableData data, Table left, Table right, TableDiffSettings settings) {
    final Map<String, List<ColumnState>> leftColumns = columns(left);
    final Map<String, List<ColumnState>> rightColumns = columns(right);
    final List<String> leftKeys = keys(settings.keyColumns(), left);
    final List<String> configuredRightKeys =
        settings.comparisonKeyColumns() == null
            ? List.of()
            : parseColumns(settings.comparisonKeyColumns());
    final boolean alternateKeys = configuredRightKeys != null && !configuredRightKeys.isEmpty();
    final List<String> rightKeys = alternateKeys ? configuredRightKeys : leftKeys;
    final boolean valid =
        configuredRightKeys != null && validComparison(settings, leftKeys, rightKeys);
    final boolean plainKeys =
        valid
            && plainKeys(leftKeys, left, leftColumns)
            && plainKeys(rightKeys, right, rightColumns);
    final boolean marker = validMarker(data, left, right, leftColumns, rightColumns);
    final List<Boolean> mask = new ArrayList<>();
    for (int position = 0; position < data.getColumns().size(); position++) {
      final String name = data.getColumns().get(position);
      boolean show = false;
      if (position == 0 && DIFF_TYPE.equals(name)) {
        show = marker;
      } else if (valid && name != null) {
        final boolean key =
            alternateKeys
                && leftKeys.stream()
                    .map(FailedRowsSamplePolicy::columnKey)
                    .anyMatch(columnKey(name)::equals);
        show = key ? plainKeys : plain(name, left, leftColumns) && plain(name, right, rightColumns);
      }
      mask.add(!show);
    }
    return maskPositions(data, mask);
  }

  private static boolean validComparison(
      TableDiffSettings settings, List<String> leftKeys, List<String> rightKeys) {
    return !settings.unsafeOverride()
        && leftKeys != null
        && rightKeys != null
        && leftKeys.size() == rightKeys.size();
  }

  private static List<String> keys(String configured, Table table) {
    List<String> result;
    if (configured == null || configured.isBlank()) {
      result = defaultKeys(table);
    } else {
      result = parseColumns(configured);
      if (result != null && result.isEmpty()) {
        result = defaultKeys(table);
      }
    }
    return result;
  }

  private static List<String> defaultKeys(Table table) {
    List<Column> columns = table == null ? List.of() : listOrEmpty(table.getColumns());
    List<String> result =
        columns.stream()
            .filter(column -> column.getConstraint() == ColumnConstraint.PRIMARY_KEY)
            .map(Column::getName)
            .toList();
    if (result.isEmpty()) {
      result =
          columns.stream()
              .filter(
                  column ->
                      column.getConstraint() == ColumnConstraint.UNIQUE
                          || column.getConstraint() == ColumnConstraint.NOT_NULL_UNIQUE)
              .map(Column::getName)
              .toList();
    }
    return result;
  }

  private static boolean hasExtraColumnsOverride(String value) {
    boolean hasOverride = value != null && !value.isBlank();
    if (hasOverride) {
      final List<String> columns = parseColumns(value);
      hasOverride = columns == null || !columns.isEmpty();
    }
    return hasOverride;
  }

  private static List<String> parseColumns(String value) {
    List<String> result = null;
    try {
      final JsonNode node = PARAMETER_READER.readTree(value);
      if (node != null && node.isArray()) {
        final List<String> names = new ArrayList<>();
        for (final JsonNode name : node) {
          if (!name.isTextual() || name.textValue().isBlank()) {
            throw new IllegalArgumentException("Invalid TableDiff column name");
          }
          names.add(name.textValue());
        }
        if (new HashSet<>(names).size() == names.size()) {
          result = names;
        }
      }
    } catch (JsonProcessingException | IllegalArgumentException failure) {
      LOG.debug("Could not parse configured TableDiff key columns");
    }
    return result;
  }

  private static boolean plainKeys(
      List<String> keys, Table table, Map<String, List<ColumnState>> columns) {
    return keys.stream().allMatch(name -> plain(name, table, columns));
  }

  private static boolean validMarker(
      TableData data,
      Table left,
      Table right,
      Map<String, List<ColumnState>> leftColumns,
      Map<String, List<ColumnState>> rightColumns) {
    return left != null
        && right != null
        && !PIIMasker.hasPiiSensitiveTag(left)
        && !PIIMasker.hasPiiSensitiveTag(right)
        && !data.getColumns().isEmpty()
        && DIFF_TYPE.equals(data.getColumns().getFirst())
        && data.getColumns().stream().filter(DIFF_TYPE::equalsIgnoreCase).count() == 1
        && !leftColumns.containsKey(DIFF_TYPE_KEY)
        && !rightColumns.containsKey(DIFF_TYPE_KEY)
        && data.getRows().stream()
            .allMatch(row -> row.getFirst() instanceof String sign && DIFF_MARKERS.contains(sign));
  }

  private static TableData maskPositions(TableData data, List<Boolean> positions) {
    TableData masked = JsonUtils.deepCopy(data, TableData.class);
    for (int index = 0; index < positions.size(); index++) {
      if (positions.get(index)) {
        final String name = masked.getColumns().get(index);
        masked
            .getColumns()
            .set(index, name == null ? PIIMasker.MASKED_NAME : PIIMasker.flagMaskedName(name));
      }
    }
    for (List<Object> row : masked.getRows()) {
      for (int index = 0; index < row.size(); index++) {
        if (positions.get(index)) {
          row.set(index, PIIMasker.MASKED_VALUE);
        }
      }
    }
    return masked;
  }

  private static boolean plain(String name, Table table, Map<String, List<ColumnState>> columns) {
    List<ColumnState> matches =
        name == null ? List.of() : columns.getOrDefault(columnKey(name), List.of());
    return table != null
        && !PIIMasker.hasPiiSensitiveTag(table)
        && matches.size() == 1
        && !matches.getFirst().inheritedSensitive()
        && !PIIMasker.hasPiiSensitiveTag(matches.getFirst().column());
  }

  private static Map<String, List<ColumnState>> columns(Table table) {
    Map<String, List<ColumnState>> result = new HashMap<>();
    if (table != null) {
      collect(
          listOrEmpty(table.getColumns()), List.of(), PIIMasker.hasPiiSensitiveTag(table), result);
    }
    return result;
  }

  private static void collect(
      List<Column> columns,
      List<String> parent,
      boolean inherited,
      Map<String, List<ColumnState>> result) {
    for (Column column : columns) {
      if (column != null) {
        List<String> path = new ArrayList<>(parent);
        path.add(column.getName());
        addAliases(result, path, new ColumnState(column, inherited));
        collect(
            listOrEmpty(column.getChildren()),
            path,
            inherited || PIIMasker.hasDirectPiiSensitiveTag(column),
            result);
      }
    }
  }

  private static void addAliases(
      Map<String, List<ColumnState>> columns, List<String> path, ColumnState state) {
    final String qualifiedKey = columnKey(FullyQualifiedName.build(path.toArray(String[]::new)));
    columns.computeIfAbsent(qualifiedKey, ignored -> new ArrayList<>()).add(state);
    if (path.size() == 1) {
      final String localKey = columnKey(path.getFirst());
      if (!qualifiedKey.equals(localKey)) {
        columns.computeIfAbsent(localKey, ignored -> new ArrayList<>()).add(state);
      }
    }
  }

  private static String columnKey(String name) {
    return name.toLowerCase(Locale.ROOT);
  }
}
