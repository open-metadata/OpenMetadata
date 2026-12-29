package org.openmetadata.service.security.mask;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.TestCaseParameterValue;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.security.mask.FailedRowsSamplePolicy.TableDiffSettings;

class FailedRowsSamplePolicyTest {
  @Test
  void requiresPresentArraysAndRectangularRows() {
    assertFalse(
        FailedRowsSamplePolicy.hasValidShape(new TableData().withColumns(null).withRows(List.of())),
        "Missing columns should be rejected");
    assertFalse(
        FailedRowsSamplePolicy.hasValidShape(new TableData().withColumns(List.of()).withRows(null)),
        "Missing rows should be rejected");
    assertFalse(
        FailedRowsSamplePolicy.hasValidShape(
            new TableData().withColumns(List.of("id")).withRows(Collections.singletonList(null))),
        "A null row should be rejected");
    assertFalse(
        FailedRowsSamplePolicy.hasValidShape(
            new TableData().withColumns(List.of("id")).withRows(List.of(List.of()))),
        "A short row should be rejected");
    assertFalse(
        FailedRowsSamplePolicy.hasValidShape(
            new TableData().withColumns(List.of("id")).withRows(List.of(List.of("1", "extra")))),
        "A long row should be rejected");
    assertTrue(
        FailedRowsSamplePolicy.hasValidShape(
            new TableData()
                .withColumns(Collections.singletonList(null))
                .withRows(List.of(Collections.singletonList(null)))),
        "A null header and a null cell should be accepted");
    assertTrue(
        FailedRowsSamplePolicy.hasValidShape(
            new TableData().withColumns(List.of()).withRows(List.of())),
        "An empty sample should be accepted");
  }

  @Test
  void showsCurrentPlainAndMasksSensitiveMissingAndComputedOutputs() {
    Table table = table(column("id", false), column("secret", true));
    TableData sample = data("id", "SECRET", "removed", "count");
    assertEquals(
        List.of("id-value", PIIMasker.MASKED_VALUE, PIIMasker.MASKED_VALUE, PIIMasker.MASKED_VALUE),
        FailedRowsSamplePolicy.mask(sample, table).getRows().getFirst());
    assertEquals(List.of("id", "SECRET", "removed", "count"), sample.getColumns());
  }

  @Test
  void masksUnnamedOutputAndKeepsPlainOutputVisible() {
    final Table table = table(column("id", false));
    final TableData sample =
        new TableData()
            .withColumns(Arrays.asList(null, "id"))
            .withRows(List.of(List.of("unnamed-value", "id-value")));

    final TableData result = FailedRowsSamplePolicy.mask(sample, table);

    assertEquals(List.of(PIIMasker.MASKED_NAME, "id"), result.getColumns());
    assertEquals(List.of(PIIMasker.MASKED_VALUE, "id-value"), result.getRows().getFirst());
  }

  @Test
  void masksUnnamedComparisonOutputAndKeepsPlainAlternateKeyVisible() {
    final Table left = table(column("id", false));
    final Table right = table(column("comparison_key", false));
    final TableData sample =
        new TableData()
            .withColumns(Arrays.asList(null, "id"))
            .withRows(List.of(List.of("unnamed-value", "id-value")));
    final TableDiffSettings settings =
        TableDiffSettings.fromParameters(
            List.of(
                param("keyColumns", "['id']"), param("table2.keyColumns", "['comparison_key']")));

    final TableData result = FailedRowsSamplePolicy.maskComparison(sample, left, right, settings);

    assertEquals(List.of(PIIMasker.MASKED_NAME, "id"), result.getColumns());
    assertEquals(List.of(PIIMasker.MASKED_VALUE, "id-value"), result.getRows().getFirst());
  }

  @Test
  void usesCurrentNamesAfterRemovalAndSameNameReplacement() {
    TableData sample = data("status");
    assertEquals(
        PIIMasker.MASKED_VALUE,
        FailedRowsSamplePolicy.mask(sample, table()).getRows().getFirst().getFirst());
    assertEquals(
        "status-value",
        FailedRowsSamplePolicy.mask(sample, table(column("status", false)))
            .getRows()
            .getFirst()
            .getFirst());
  }

  @Test
  void masksNestedParentsChildrenAndAmbiguousNames() {
    Table table =
        table(
            column("parent", false)
                .withChildren(List.of(column("secret", true), column("plain", false))),
            column("parent.plain", false));
    assertEquals(
        List.of(PIIMasker.MASKED_VALUE, PIIMasker.MASKED_VALUE, PIIMasker.MASKED_VALUE),
        FailedRowsSamplePolicy.mask(data("parent", "parent.secret", "parent.plain"), table)
            .getRows()
            .getFirst());
  }

  @Test
  void resolvesRawAndQuotedAliasesWithoutDuplicatingTheSameColumn() {
    Table table = table(column("literal.dot", false), column("ID", false));
    assertEquals(
        List.of("LITERAL.DOT-value", "\"literal.dot\"-value", "id-value"),
        FailedRowsSamplePolicy.mask(data("LITERAL.DOT", "\"literal.dot\"", "id"), table)
            .getRows()
            .getFirst());
    table.setColumns(List.of(column("ID", false), column("id", false)));
    assertEquals(
        PIIMasker.MASKED_VALUE,
        FailedRowsSamplePolicy.mask(data("Id"), table).getRows().getFirst().getFirst());
  }

  @Test
  void matchesRootLowercaseNamesAndMasksAmbiguousMatches() {
    final String catalogName = "D\u0130M";
    final String sampledName = "di\u0307m";
    final Table table = table(column(catalogName, false));
    final TableData sample = data(sampledName);

    assertEquals(
        sampledName + "-value",
        FailedRowsSamplePolicy.mask(sample, table).getRows().getFirst().getFirst());

    table.setColumns(List.of(column(catalogName, false), column(sampledName, false)));
    assertEquals(
        PIIMasker.MASKED_VALUE,
        FailedRowsSamplePolicy.mask(sample, table).getRows().getFirst().getFirst());
  }

  @Test
  void matchesAlternateKeysUsingRootLowercaseNames() {
    final String catalogName = "D\u0130M";
    final String sampledName = "di\u0307m";
    final Table left = table(column(catalogName, false));
    final Table right = table(column("comparison_key", false));
    final TableDiffSettings settings =
        TableDiffSettings.fromParameters(
            List.of(
                param("keyColumns", "[\"" + catalogName + "\"]"),
                param("table2.keyColumns", "[\"comparison_key\"]")));

    assertEquals(
        sampledName + "-value",
        FailedRowsSamplePolicy.maskComparison(data(sampledName), left, right, settings)
            .getRows()
            .getFirst()
            .getFirst());
  }

  @Test
  void sensitiveDescendantsDoNotMaskPlainSiblingsButDirectAncestorsDo() {
    Table table =
        table(
            column("parent", false)
                .withChildren(List.of(column("secret", true), column("plain", false))),
            column("sensitive", true).withChildren(List.of(column("child", false))));
    assertEquals(
        List.of(
            PIIMasker.MASKED_VALUE,
            PIIMasker.MASKED_VALUE,
            "PARENT.PLAIN-value",
            PIIMasker.MASKED_VALUE),
        FailedRowsSamplePolicy.mask(
                data("parent", "parent.secret", "PARENT.PLAIN", "sensitive.child"), table)
            .getRows()
            .getFirst());
  }

  @Test
  void comparisonChecksBothTablesAndPreservesOnlyBuiltInSigns() {
    Table left = table(column("id", false), column("status", false));
    Table right = table(column("id", false), column("status", true));
    TableData sample =
        new TableData()
            .withColumns(List.of("diffType", "id", "status"))
            .withRows(List.of(List.of("+", 42, "synthetic"), List.of("-", 43, "synthetic")));
    TableData result =
        FailedRowsSamplePolicy.maskComparison(
            sample, left, right, TableDiffSettings.fromParameters(List.of()));
    assertEquals(List.of("+", 42, PIIMasker.MASKED_VALUE), result.getRows().getFirst());
    assertEquals(List.of("-", 43, PIIMasker.MASKED_VALUE), result.getRows().getLast());
    assertEquals(List.of("diffType", "id", "status"), sample.getColumns());
  }

  @Test
  void invalidOrCollidingMarkerMasksTheWholeMarkerColumn() {
    Table left = table(column("id", false));
    Table right = table(column("id", false));
    TableData sample =
        new TableData()
            .withColumns(List.of("diffType", "id"))
            .withRows(List.of(List.of("+", 42), List.of("sensitive", 43)));
    assertEquals(
        PIIMasker.MASKED_VALUE,
        FailedRowsSamplePolicy.maskComparison(
                sample, left, right, TableDiffSettings.fromParameters(List.of()))
            .getRows()
            .getFirst()
            .getFirst());
    right.setColumns(List.of(column("id", false), column("DiFfTyPe", false)));
    sample.setRows(List.of(List.of("+", 42)));
    assertEquals(
        PIIMasker.MASKED_VALUE,
        FailedRowsSamplePolicy.maskComparison(
                sample, left, right, TableDiffSettings.fromParameters(List.of()))
            .getRows()
            .getFirst()
            .getFirst());
  }

  @Test
  void comparisonKeysAreClassifiedAsAGroupWithoutAssumingOrder() {
    Table left = table(column("id", false), column("tenant", false), column("status", false));
    Table right =
        table(
            column("id", false),
            column("tenant", false),
            column("ssn", true),
            column("tenant_key", false),
            column("status", false));
    List<TestCaseParameterValue> params =
        List.of(
            param("keyColumns", "['id', 'tenant']"),
            param("table2.keyColumns", "[\"ssn\",\"tenant_key\"]"));
    assertEquals(
        List.of(PIIMasker.MASKED_VALUE, PIIMasker.MASKED_VALUE, "status-value"),
        FailedRowsSamplePolicy.maskComparison(
                data("id", "tenant", "status"),
                left,
                right,
                TableDiffSettings.fromParameters(params))
            .getRows()
            .getFirst());
    right.getColumns().get(2).setTags(List.of());
    assertEquals(
        List.of("id-value", "tenant-value", "status-value"),
        FailedRowsSamplePolicy.maskComparison(
                data("id", "tenant", "status"),
                left,
                right,
                TableDiffSettings.fromParameters(params))
            .getRows()
            .getFirst());
  }

  @Test
  void ordinaryCompositeKeysKeepPlainMembersVisibleWithEmptyAlternateKeys() {
    Table left = table(column("id", false), column("tenant", false));
    Table right = table(column("id", false), column("tenant", true));
    for (String alternate : List.of("[]", "[ ]")) {
      List<TestCaseParameterValue> parameters =
          List.of(param("keyColumns", "['id', 'tenant']"), param("table2.keyColumns", alternate));
      assertEquals(
          List.of("id-value", PIIMasker.MASKED_VALUE),
          FailedRowsSamplePolicy.maskComparison(
                  data("id", "tenant"), left, right, TableDiffSettings.fromParameters(parameters))
              .getRows()
              .getFirst());
    }
    assertEquals(
        List.of("id-value", PIIMasker.MASKED_VALUE),
        FailedRowsSamplePolicy.maskComparison(
                data("id", "tenant"),
                left,
                right,
                TableDiffSettings.fromParameters(List.of(param("keyColumns", "['id', 'tenant']"))))
            .getRows()
            .getFirst());
  }

  @Test
  void comparisonAcceptsTrailingCommasAndEmptyExtraColumns() {
    final Table left = table(column("id", false));
    final Table right = table(column("comparison_key", false));
    final TableDiffSettings settings =
        TableDiffSettings.fromParameters(
            List.of(
                param("keyColumns", "['id',]"),
                param("table2.keyColumns", "[\"comparison_key\",]"),
                param("table1.extraColumns", "[]"),
                param("table2.extraColumns", "[ ]")));

    assertEquals(
        List.of("id-value"),
        FailedRowsSamplePolicy.maskComparison(data("id"), left, right, settings)
            .getRows()
            .getFirst());
  }

  @Test
  void comparisonMasksUnresolvedSourcesUnsafeOverridesAndMalformedParameters() {
    Table table = table(column("id", false));
    TableData sample = data("id");
    assertEquals(
        PIIMasker.MASKED_VALUE,
        FailedRowsSamplePolicy.maskComparison(
                sample, table, null, TableDiffSettings.fromParameters(List.of()))
            .getRows()
            .getFirst()
            .getFirst());
    for (List<TestCaseParameterValue> params :
        List.of(
            List.of(param("service2Url", "different database")),
            List.of(param("table2.extraColumns", "['secret']")),
            List.of(param("table1.extraColumns", "[] []")),
            List.of(param("keyColumns", "not an array")),
            List.of(param("keyColumns", "['id',] []")),
            List.of(param("keyColumns", "['id']"), param("table2.keyColumns", "['id','other']")))) {
      assertEquals(
          PIIMasker.MASKED_VALUE,
          FailedRowsSamplePolicy.maskComparison(
                  sample, table, table, TableDiffSettings.fromParameters(params))
              .getRows()
              .getFirst()
              .getFirst());
    }
  }

  @Test
  void comparisonSettingsRejectAmbiguousAndMalformedRecords() {
    for (List<TestCaseParameterValue> parameters :
        List.of(
            List.of(param("table2", "first"), param("table2", "second")),
            List.of(param("keyColumns", "['id']"), param("keyColumns", "['id']")),
            List.of(new TestCaseParameterValue()),
            Arrays.asList((TestCaseParameterValue) null))) {
      assertThrows(
          IllegalArgumentException.class, () -> TableDiffSettings.fromParameters(parameters));
    }
  }

  @Test
  void comparisonSettingsPreserveNullableValues() {
    TableDiffSettings settings =
        TableDiffSettings.fromParameters(
            List.of(
                param("table2", "comparison"),
                param("keyColumns", null),
                param("table2.keyColumns", null),
                param("service2Url", null)));
    assertEquals(new TableDiffSettings("comparison", null, null, false), settings);
    assertEquals(
        new TableDiffSettings(null, null, null, false), TableDiffSettings.fromParameters(null));
  }

  @Test
  void tableSensitivityAndMissingTablesMaskEveryValue() {
    Table table = table(column("id", false));
    table.setTags(List.of(new TagLabel().withTagFQN(PIIMasker.SENSITIVE_PII_TAG)));
    assertEquals(
        PIIMasker.MASKED_VALUE,
        FailedRowsSamplePolicy.mask(data("id"), table).getRows().getFirst().getFirst());
    assertEquals(
        PIIMasker.MASKED_VALUE,
        FailedRowsSamplePolicy.mask(data("id"), null).getRows().getFirst().getFirst());
    TableData sample =
        new TableData().withColumns(List.of("diffType", "id")).withRows(List.of(List.of("+", 1)));
    assertEquals(
        List.of(PIIMasker.MASKED_VALUE, PIIMasker.MASKED_VALUE),
        FailedRowsSamplePolicy.maskComparison(
                sample, table, table, TableDiffSettings.fromParameters(List.of()))
            .getRows()
            .getFirst());
  }

  private static Table table(Column... columns) {
    return new Table()
        .withId(UUID.randomUUID())
        .withName("synthetic")
        .withColumns(List.of(columns));
  }

  private static Column column(String name, boolean sensitive) {
    return new Column()
        .withName(name)
        .withDataType(ColumnDataType.STRING)
        .withTags(
            sensitive
                ? List.of(new TagLabel().withTagFQN(PIIMasker.SENSITIVE_PII_TAG))
                : List.of());
  }

  private static TableData data(String... columns) {
    List<Object> row = new ArrayList<>();
    for (String column : columns) {
      row.add(column + "-value");
    }
    return new TableData().withColumns(List.of(columns)).withRows(List.of(row));
  }

  private static TestCaseParameterValue param(String name, String value) {
    return new TestCaseParameterValue().withName(name).withValue(value);
  }
}
