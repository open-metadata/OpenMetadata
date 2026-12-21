package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.ClientErrorException;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyAssetBinding;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyColumnJoin;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;

class OntologyBindingRulesTest {
  private static final long MAX_REVISION = 9_007_199_254_740_991L;
  private static final String ROLE_AND_KEY =
      "A role and a subject key are set together. A binding with a role names its key columns, and a binding without a role names none";
  private static final String KEY_SIZE = "A subject key takes 1 to 16 distinct columns";
  private static final String COLUMN_PATH =
      "Column paths require 1 to 32 nonblank name segments of at most 256 characters";
  private static final String TABLES_ONLY =
      "Only table bindings take a role, a subject key or a row filter";
  private static final String FILTER_VALUE =
      "A row filter compares with a string of at most 1024 characters, a number or a boolean. `in` takes a list of 1 to 100 of them, and `isNull` and `isNotNull` take no value";
  private static final String FILTER_SHAPE =
      "A row filter requires a column and a supported operator";
  private static final String JOIN_SHAPE =
      "A join requires a target table, a status and 1 to 16 distinct column pairs";
  private static final String DUPLICATE_COLUMNS =
      "Duplicate property and column bindings are not allowed";

  @Test
  void staleChangedWritesConflictAndTheRevisionAdvancesByOne() {
    assertEquals(5L, OntologyBindingRules.nextRevision(4L, 4L));
    final var stale =
        assertThrows(ClientErrorException.class, () -> OntologyBindingRules.nextRevision(4L, 0L));
    assertEquals(409, stale.getResponse().getStatus());
    assertThrows(ClientErrorException.class, () -> OntologyBindingRules.nextRevision(4L, 5L));
    assertThrows(
        ClientErrorException.class,
        () -> OntologyBindingRules.nextRevision(MAX_REVISION, MAX_REVISION));
  }

  @Test
  void equivalentColumnOrderIsTheSameBinding() {
    final var first = column();
    final var second = column();
    assertTrue(OntologyBindingRules.sameColumns(List.of(first, second), List.of(second, first)));
    assertTrue(OntologyBindingRules.sameColumns(null, List.of()));
    assertFalse(OntologyBindingRules.sameColumns(List.of(first), List.of(first, second)));
    final var otherPath =
        new OntologyColumnBinding()
            .withPropertyId(first.getPropertyId())
            .withColumnPath(List.of("other"));
    assertFalse(OntologyBindingRules.sameColumns(List.of(first), List.of(otherPath)));
  }

  @Test
  void columnCapacityIsPerConceptAndAssetsAreUncapped() {
    assertDoesNotThrow(() -> OntologyBindingRules.requireColumnCapacity(500));
    final var failure =
        assertThrows(
            BadRequestException.class, () -> OntologyBindingRules.requireColumnCapacity(501));
    assertEquals("Concept bindings exceed the 500 column limit", failure.getMessage());
    IntStream.range(0, 150)
        .forEach(index -> assertDoesNotThrow(() -> OntologyBindingRules.validate(asset())));
  }

  @Test
  void exactNestedSegmentsDoNotConfuseDotsQuotesAndCaseWithFqnSyntax() {
    final var leaf = new Column().withName("quoted\"name").withDataType(ColumnDataType.STRING);
    final var parent =
        new Column()
            .withName("customer.address")
            .withDataType(ColumnDataType.STRUCT)
            .withChildren(List.of(leaf));
    final var table = new Table().withColumns(List.of(parent));
    assertSame(
        leaf,
        OntologyBindingRules.resolveColumn(table, List.of("customer.address", "quoted\"name")));
    assertNull(OntologyBindingRules.resolveColumn(table, List.of("customer", "address")));
    assertNull(OntologyBindingRules.resolveColumn(table, List.of("Customer.address")));
    assertNull(OntologyBindingRules.resolveColumn(table, List.of("deleted")));
  }

  @Test
  void propertyMustBeDataOrObjectAndInTheSameOntologyWithAnApplicableDomain() {
    final var owner = new EntityReference().withId(UUID.randomUUID());
    final var concept = new OntologyConcept().withOntology(owner).withIri(URI.create("urn:Child"));
    final var property =
        new OntologyProperty()
            .withOntology(owner)
            .withKind(OntologyPropertyKind.DATA)
            .withDomain(List.of(URI.create("urn:Parent")));
    final var ancestors = Set.of("urn:Child", "urn:Parent");
    assertTrue(OntologyBindingRules.isApplicable(concept, property, ancestors));
    assertFalse(OntologyBindingRules.isApplicable(concept, property, Set.of("urn:Child")));
    assertTrue(
        OntologyBindingRules.isApplicable(
            concept, property.withKind(OntologyPropertyKind.OBJECT), ancestors));
    assertFalse(
        OntologyBindingRules.isApplicable(
            concept, property.withKind(OntologyPropertyKind.ANNOTATION), ancestors));
    assertFalse(
        OntologyBindingRules.isApplicable(
            concept,
            property
                .withKind(OntologyPropertyKind.DATA)
                .withOntology(new EntityReference().withId(UUID.randomUUID())),
            ancestors));
    assertFalse(
        OntologyBindingRules.isApplicable(
            concept, property.withOntology(owner).withDeleted(true), ancestors));
  }

  @Test
  void rejectsMalformedAndOversizedAssociations() {
    assertThrows(BadRequestException.class, () -> OntologyBindingRules.validate(null));
    assertThrows(
        BadRequestException.class, () -> OntologyBindingRules.validate(asset().withAssetId(null)));
    assertThrows(
        BadRequestException.class,
        () ->
            OntologyBindingRules.validate(
                asset()
                    .withAssetType(OntologyBindingAssetType.DASHBOARD)
                    .withColumns(List.of(column()))));
    final var duplicate = column();
    assertThrows(
        BadRequestException.class,
        () -> OntologyBindingRules.validate(asset().withColumns(List.of(duplicate, duplicate))));
    assertDoesNotThrow(() -> OntologyBindingRules.validate(asset().withColumns(columns(100))));
    assertThrows(
        BadRequestException.class,
        () -> OntologyBindingRules.validate(asset().withColumns(columns(101))));
    for (final var path :
        List.of(
            List.<String>of(),
            List.of(" "),
            List.of("x\u0000y"),
            List.of("x".repeat(257)),
            IntStream.range(0, 33).mapToObj(index -> "x").toList())) {
      assertThrows(
          BadRequestException.class,
          () ->
              OntologyBindingRules.validate(
                  asset().withColumns(List.of(column().withColumnPath(path)))));
    }
  }

  @Test
  void aRoleAndASubjectKeyAreSetTogether() {
    assertDoesNotThrow(() -> OntologyBindingRules.validate(identity(key("tenant"), key("id"))));
    assertDoesNotThrow(
        () ->
            OntologyBindingRules.validate(
                asset().withRole(OntologyBindingRole.CONTRIBUTING).withSubjectKey(keys(16))));
    assertRejected(ROLE_AND_KEY, asset().withRole(OntologyBindingRole.IDENTITY));
    assertRejected(
        ROLE_AND_KEY, asset().withRole(OntologyBindingRole.IDENTITY).withSubjectKey(List.of()));
    assertRejected(ROLE_AND_KEY, asset().withSubjectKey(List.of(key("id"))));
    assertRejected(KEY_SIZE, identity(key("id"), key("id")));
    assertRejected(
        KEY_SIZE, asset().withRole(OntologyBindingRole.IDENTITY).withSubjectKey(keys(17)));
    assertRejected(COLUMN_PATH, identity(key(" ")));
    assertRejected(COLUMN_PATH, identity(List.of()));
  }

  @Test
  void onlyATableBindingTakesARoleAKeyOrAFilter() {
    final var dashboard = asset().withAssetType(OntologyBindingAssetType.DASHBOARD);
    assertDoesNotThrow(() -> OntologyBindingRules.validate(dashboard));
    assertRejected(
        TABLES_ONLY, identity(key("id")).withAssetType(OntologyBindingAssetType.DASHBOARD));
    assertRejected(
        TABLES_ONLY,
        asset()
            .withAssetType(OntologyBindingAssetType.TOPIC)
            .withRowFilter(filter(OntologyRowFilterOperator.IS_NULL, null)));
  }

  @Test
  void aRowFilterTakesTheValueItsOperatorNeeds() {
    for (final Object value : List.of("DELETED", "", 7, 2.5, true, "x".repeat(1024))) {
      assertDoesNotThrow(
          () -> OntologyBindingRules.validate(filtered(OntologyRowFilterOperator.EQUALS, value)));
    }
    for (final Object value : List.of("x".repeat(1025), "a\u0000b", List.of("a"), Map.of("a", 1))) {
      assertRejected(FILTER_VALUE, filtered(OntologyRowFilterOperator.NOT_EQUALS, value));
    }
    for (final var comparison :
        List.of(
            OntologyRowFilterOperator.EQUALS,
            OntologyRowFilterOperator.NOT_EQUALS,
            OntologyRowFilterOperator.LESS_THAN,
            OntologyRowFilterOperator.LESS_THAN_OR_EQUALS,
            OntologyRowFilterOperator.GREATER_THAN,
            OntologyRowFilterOperator.GREATER_THAN_OR_EQUALS)) {
      assertDoesNotThrow(() -> OntologyBindingRules.validate(filtered(comparison, 10)));
      assertRejected(FILTER_VALUE, filtered(comparison, null));
    }
  }

  @Test
  void aListFilterTakesOneToAHundredValuesAndANullCheckTakesNone() {
    assertDoesNotThrow(
        () ->
            OntologyBindingRules.validate(
                filtered(OntologyRowFilterOperator.IN, List.of("EU", 44, false))));
    assertDoesNotThrow(
        () ->
            OntologyBindingRules.validate(
                filtered(OntologyRowFilterOperator.IN, Collections.nCopies(100, "EU"))));
    for (final Object value :
        List.of(
            "EU",
            List.of(),
            Collections.nCopies(101, "EU"),
            List.of(List.of("EU")),
            List.of("a\u0000b"))) {
      assertRejected(FILTER_VALUE, filtered(OntologyRowFilterOperator.IN, value));
    }
    assertRejected(FILTER_VALUE, filtered(OntologyRowFilterOperator.IN, null));
    for (final var check :
        List.of(OntologyRowFilterOperator.IS_NULL, OntologyRowFilterOperator.IS_NOT_NULL)) {
      assertDoesNotThrow(() -> OntologyBindingRules.validate(filtered(check, null)));
      assertRejected(FILTER_VALUE, filtered(check, "x"));
    }
  }

  @Test
  void aRowFilterNamesOneColumnAndOneOperator() {
    assertRejected(FILTER_SHAPE, filtered(null, "x"));
    assertRejected(
        COLUMN_PATH,
        asset()
            .withRowFilter(
                new OntologyRowFilter()
                    .withOperator(OntologyRowFilterOperator.IS_NULL)
                    .withColumn(List.of())));
    assertRejected(
        COLUMN_PATH,
        asset()
            .withRowFilter(
                new OntologyRowFilter()
                    .withOperator(OntologyRowFilterOperator.EQUALS)
                    .withColumn(List.of("status", " "))
                    .withValue("x")));
  }

  @Test
  void aJoinNamesItsTargetItsStatusAndItsColumnPairs() {
    assertDoesNotThrow(
        () -> OntologyBindingRules.validate(joined(join(pair("customer_id", "id")))));
    assertDoesNotThrow(() -> OntologyBindingRules.validate(joined(join(pairs(16)))));
    assertRejected(JOIN_SHAPE, joined(join(pair("customer_id", "id")).withTargetAssetId(null)));
    assertRejected(JOIN_SHAPE, joined(join(pair("customer_id", "id")).withStatus(null)));
    assertRejected(JOIN_SHAPE, joined(join()));
    assertRejected(JOIN_SHAPE, joined(join(pairs(17))));
    assertRejected(JOIN_SHAPE, joined(join(pair("customer_id", "id"), pair("customer_id", "id"))));
    assertRejected(COLUMN_PATH, joined(join(pair("customer_id", " "))));
    assertRejected(COLUMN_PATH, joined(join(pair("", "id"))));
  }

  @Test
  void aRelationColumnNeedsAJoinAndADataColumnTakesNone() {
    final var relation = new OntologyProperty().withKind(OntologyPropertyKind.OBJECT);
    final var attribute = new OntologyProperty().withKind(OntologyPropertyKind.DATA);
    final var withJoin = column().withJoin(join(pair("customer_id", "id")));
    assertDoesNotThrow(() -> OntologyBindingRules.requireJoinFor(relation, withJoin));
    assertDoesNotThrow(() -> OntologyBindingRules.requireJoinFor(attribute, column()));
    assertEquals(
        "A column bound to an OBJECT property requires a join to the table that holds the related records",
        assertThrows(
                BadRequestException.class,
                () -> OntologyBindingRules.requireJoinFor(relation, column()))
            .getMessage());
    assertEquals(
        "Only a column bound to an OBJECT property takes a join",
        assertThrows(
                BadRequestException.class,
                () -> OntologyBindingRules.requireJoinFor(attribute, withJoin))
            .getMessage());
  }

  @Test
  void onePropertyBoundTwiceToOneColumnIsADuplicateWhateverItsJoin() {
    final var plain = column();
    final var joined =
        new OntologyColumnBinding()
            .withPropertyId(plain.getPropertyId())
            .withColumnPath(plain.getColumnPath())
            .withJoin(join(pair("value", "id")));
    assertRejected(DUPLICATE_COLUMNS, asset().withColumns(List.of(plain, joined)));
  }

  @Test
  void aWriteThatRepeatsTheStoredBindingIsTheSameBinding() {
    final var relation = column().withJoin(join(pair("customer_id", "id")));
    final var requested =
        identity(key("tenant"), key("id"))
            .withRowFilter(filter(OntologyRowFilterOperator.NOT_EQUALS, "DELETED"))
            .withColumns(List.of(relation));
    final var stored =
        new BindingRow(
            UUID.randomUUID(),
            requested.getAssetId(),
            OntologyBindingAssetType.TABLE,
            "hash",
            List.of(relation),
            OntologyBindingRole.IDENTITY,
            List.of(key("tenant"), key("id")),
            filter(OntologyRowFilterOperator.NOT_EQUALS, "DELETED"));
    assertTrue(OntologyBindingRules.sameBinding(stored, requested));
    assertFalse(
        OntologyBindingRules.sameBinding(
            stored, copy(requested).withRole(OntologyBindingRole.CONTRIBUTING)));
    assertFalse(
        OntologyBindingRules.sameBinding(
            stored, copy(requested).withSubjectKey(List.of(key("id"), key("tenant")))));
    assertFalse(
        OntologyBindingRules.sameBinding(
            stored,
            copy(requested)
                .withRowFilter(filter(OntologyRowFilterOperator.NOT_EQUALS, "ARCHIVED"))));
    assertFalse(OntologyBindingRules.sameBinding(stored, copy(requested).withRowFilter(null)));
    final var confirmed =
        new OntologyColumnBinding()
            .withPropertyId(relation.getPropertyId())
            .withColumnPath(relation.getColumnPath())
            .withJoin(
                join(pair("customer_id", "id"))
                    .withTargetAssetId(relation.getJoin().getTargetAssetId())
                    .withStatus(OntologyJoinStatus.CONFIRMED));
    assertFalse(
        OntologyBindingRules.sameBinding(stored, copy(requested).withColumns(List.of(confirmed))));
  }

  @Test
  void aRowWrittenBeforeRolesExistedEqualsARequestThatAssignsNothing() {
    final var requested = asset();
    final var stored =
        new BindingRow(
            UUID.randomUUID(),
            requested.getAssetId(),
            OntologyBindingAssetType.TABLE,
            "hash",
            List.of());
    assertTrue(OntologyBindingRules.sameBinding(stored, requested));
    assertTrue(OntologyBindingRules.sameBinding(stored, copy(requested).withSubjectKey(null)));
    assertFalse(
        OntologyBindingRules.sameBinding(
            stored,
            copy(requested)
                .withRole(OntologyBindingRole.IDENTITY)
                .withSubjectKey(List.of(key("id")))));
  }

  @Test
  void revisionMustBePresentAndExactlyRepresentable() {
    for (final Long invalid : new Long[] {null, -1L, MAX_REVISION + 1}) {
      assertThrows(BadRequestException.class, () -> OntologyBindingRules.requireRevision(invalid));
    }
    assertDoesNotThrow(() -> OntologyBindingRules.requireRevision(MAX_REVISION));
  }

  private static OntologyAssetBinding asset() {
    return new OntologyAssetBinding()
        .withAssetId(UUID.randomUUID())
        .withAssetType(OntologyBindingAssetType.TABLE)
        .withColumns(List.of());
  }

  private static OntologyColumnBinding column() {
    return new OntologyColumnBinding()
        .withPropertyId(UUID.randomUUID())
        .withColumnPath(List.of("value"));
  }

  private static List<OntologyColumnBinding> columns(int count) {
    return IntStream.range(0, count).mapToObj(index -> column()).toList();
  }

  private static void assertRejected(final String message, final OntologyAssetBinding asset) {
    assertEquals(
        message,
        assertThrows(BadRequestException.class, () -> OntologyBindingRules.validate(asset))
            .getMessage());
  }

  @SafeVarargs
  private static OntologyAssetBinding identity(final List<String>... key) {
    return asset().withRole(OntologyBindingRole.IDENTITY).withSubjectKey(List.of(key));
  }

  private static List<String> key(final String column) {
    return List.of(column);
  }

  private static List<List<String>> keys(final int count) {
    return IntStream.range(0, count).mapToObj(index -> key("k" + index)).toList();
  }

  private static OntologyRowFilter filter(
      final OntologyRowFilterOperator operator, final Object value) {
    return new OntologyRowFilter()
        .withColumn(List.of("status"))
        .withOperator(operator)
        .withValue(value);
  }

  private static OntologyAssetBinding filtered(
      final OntologyRowFilterOperator operator, final Object value) {
    return asset().withRowFilter(filter(operator, value));
  }

  private static OntologyAssetBinding joined(final OntologyColumnJoin join) {
    return asset().withColumns(List.of(column().withJoin(join)));
  }

  private static OntologyColumnJoin join(final OntologyJoinColumnPair... pairs) {
    return new OntologyColumnJoin()
        .withTargetAssetId(UUID.randomUUID())
        .withStatus(OntologyJoinStatus.INFERRED)
        .withOn(List.of(pairs));
  }

  private static OntologyJoinColumnPair pair(final String child, final String parent) {
    return new OntologyJoinColumnPair().withChild(List.of(child)).withParent(List.of(parent));
  }

  private static OntologyJoinColumnPair[] pairs(final int count) {
    return IntStream.range(0, count)
        .mapToObj(index -> pair("c" + index, "p" + index))
        .toArray(OntologyJoinColumnPair[]::new);
  }

  private static OntologyAssetBinding copy(final OntologyAssetBinding asset) {
    return new OntologyAssetBinding()
        .withAssetId(asset.getAssetId())
        .withAssetType(asset.getAssetType())
        .withColumns(asset.getColumns())
        .withRole(asset.getRole())
        .withSubjectKey(asset.getSubjectKey())
        .withRowFilter(asset.getRowFilter());
  }
}
