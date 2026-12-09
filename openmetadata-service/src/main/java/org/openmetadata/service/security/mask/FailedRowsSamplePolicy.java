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
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnConstraint;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.util.FullyQualifiedName;

/** Current catalog classification for failed-row samples, including built-in table comparisons. */
public final class FailedRowsSamplePolicy {
  private static final String DIFF_TYPE = "diffType";
  private static final Set<String> DIFF_MARKERS = Set.of("+", "-");
  private static final Set<String> UNSAFE_COMPARISON_OVERRIDES =
      Set.of("service2Url", "table1.keyColumns", "table1.extraColumns", "table2.extraColumns");
  private static final ObjectReader PARAMETER_READER =
      JsonUtils.getObjectMapper()
          .reader()
          .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .with(JsonReadFeature.ALLOW_SINGLE_QUOTES.mappedFeature());

  private FailedRowsSamplePolicy() {}

  private record ColumnState(Column column, boolean inheritedSensitive) {}

  /** Read and validate a saved failed-row sample. */
  public static TableData decode(String json) {
    JsonNode node = JsonUtils.readTree(json);
    if (!node.isObject()) {
      throw new IllegalArgumentException("Invalid failed-row sample JSON");
    }
    if (!node.path("columns").isArray() || !node.path("rows").isArray()) {
      throw new IllegalArgumentException("Invalid failed-row sample data");
    }
    TableData data = JsonUtils.readValue(node.toString(), TableData.class);
    if (data == null
        || data.getColumns() == null
        || data.getRows() == null
        || data.getColumns().stream().anyMatch(name -> name == null)
        || data.getRows().stream()
            .anyMatch(row -> row == null || row.size() != data.getColumns().size())) {
      throw new IllegalArgumentException("Invalid failed-row sample data");
    }
    return data;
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
              .anyMatch(name -> values.get(name) != null && !values.get(name).isBlank());
      return new TableDiffSettings(
          values.get("table2"),
          values.get("keyColumns"),
          values.get("table2.keyColumns"),
          unsafeOverride);
    }
  }

  public static TableData maskComparison(
      TableData data, Table left, Table right, TableDiffSettings settings) {
    Map<String, List<ColumnState>> leftColumns = columns(left);
    Map<String, List<ColumnState>> rightColumns = columns(right);
    List<String> leftKeys = keys(settings.keyColumns(), left);
    List<String> configuredRightKeys =
        settings.comparisonKeyColumns() == null
            ? List.of()
            : parseColumns(settings.comparisonKeyColumns());
    boolean alternateKeys = configuredRightKeys != null && !configuredRightKeys.isEmpty();
    List<String> rightKeys = alternateKeys ? configuredRightKeys : leftKeys;
    boolean valid = configuredRightKeys != null && validComparison(settings, leftKeys, rightKeys);
    boolean plainKeys =
        valid
            && plainKeys(leftKeys, left, leftColumns)
            && plainKeys(rightKeys, right, rightColumns);
    boolean marker = validMarker(data, left, right, leftColumns, rightColumns);
    List<Boolean> mask = new ArrayList<>();
    for (int position = 0; position < data.getColumns().size(); position++) {
      String name = data.getColumns().get(position);
      boolean key =
          alternateKeys && leftKeys != null && leftKeys.stream().anyMatch(name::equalsIgnoreCase);
      boolean show =
          position == 0 && DIFF_TYPE.equals(name)
              ? marker
              : valid
                  && (key
                      ? plainKeys
                      : plain(name, left, leftColumns) && plain(name, right, rightColumns));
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

  private static List<String> parseColumns(String value) {
    List<String> result = null;
    try {
      JsonNode node = PARAMETER_READER.readTree(value);
      if (node != null && node.isArray()) {
        List<String> names = new ArrayList<>();
        for (JsonNode name : node) {
          if (!name.isTextual() || name.textValue().isBlank()) {
            throw new IllegalArgumentException("Invalid TableDiff column name");
          }
          names.add(name.textValue());
        }
        if (new HashSet<>(names).size() == names.size()) {
          result = names;
        }
      }
    } catch (JsonProcessingException | IllegalArgumentException ignored) {
      result = null;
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
        && !directSensitive(left.getTags())
        && !directSensitive(right.getTags())
        && !data.getColumns().isEmpty()
        && DIFF_TYPE.equals(data.getColumns().getFirst())
        && data.getColumns().stream().filter(DIFF_TYPE::equalsIgnoreCase).count() == 1
        && !leftColumns.containsKey(DIFF_TYPE)
        && !rightColumns.containsKey(DIFF_TYPE)
        && data.getRows().stream()
            .allMatch(row -> row.getFirst() instanceof String sign && DIFF_MARKERS.contains(sign));
  }

  private static TableData maskPositions(TableData data, List<Boolean> positions) {
    TableData masked = JsonUtils.deepCopy(data, TableData.class);
    for (int index = 0; index < positions.size(); index++) {
      if (positions.get(index)) {
        masked.getColumns().set(index, PIIMasker.flagMaskedName(masked.getColumns().get(index)));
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
    List<ColumnState> matches = name == null ? List.of() : columns.getOrDefault(name, List.of());
    return table != null
        && !directSensitive(table.getTags())
        && matches.size() == 1
        && !matches.getFirst().inheritedSensitive()
        && !PIIMasker.hasPiiSensitiveTag(matches.getFirst().column());
  }

  private static Map<String, List<ColumnState>> columns(Table table) {
    Map<String, List<ColumnState>> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    if (table != null) {
      collect(listOrEmpty(table.getColumns()), List.of(), directSensitive(table.getTags()), result);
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
            inherited || directSensitive(column.getTags()),
            result);
      }
    }
  }

  private static void addAliases(
      Map<String, List<ColumnState>> columns, List<String> path, ColumnState state) {
    String qualified = FullyQualifiedName.build(path.toArray(String[]::new));
    columns.computeIfAbsent(qualified, ignored -> new ArrayList<>()).add(state);
    if (path.size() == 1 && !qualified.equalsIgnoreCase(path.getFirst())) {
      columns.computeIfAbsent(path.getFirst(), ignored -> new ArrayList<>()).add(state);
    }
  }

  private static boolean directSensitive(List<TagLabel> tags) {
    return listOrEmpty(tags).stream()
        .anyMatch(tag -> PIIMasker.SENSITIVE_PII_TAG.equals(tag.getTagFQN()));
  }
}
