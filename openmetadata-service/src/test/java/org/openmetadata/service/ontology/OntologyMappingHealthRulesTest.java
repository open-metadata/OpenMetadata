package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.OntologyMappingHealthEntry;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyColumnJoin;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.ontology.OntologyMappingHealthRules.BoundTable;
import org.openmetadata.service.ontology.OntologyMappingHealthRules.Context;
import org.openmetadata.service.ontology.OntologyMappingHealthRules.Identity;
import org.openmetadata.service.ontology.OntologyMappingHealthRules.MappedRelation;
import org.openmetadata.service.ontology.OntologyMappingHealthRules.Progress;

class OntologyMappingHealthRulesTest {
  private static final EntityReference SALES = database("sales");
  private static final EntityReference MARKETING = database("marketing");
  private static final EntityReference CUSTOMER = reference("ontologyConcept", "Customer");
  private static final EntityReference ORDER = reference("ontologyConcept", "Order");
  private static final Table CUSTOMERS =
      table(
          "customers",
          SALES,
          column("tenant", ColumnDataType.VARCHAR),
          column("id", ColumnDataType.BIGINT));
  private static final Table ADDRESSES =
      table(
          "addresses",
          SALES,
          column("tenant_code", ColumnDataType.INT),
          column("customer_id", ColumnDataType.INT));
  private static final Table LEADS = table("leads", MARKETING, column("id", ColumnDataType.UUID));

  @Test
  void aClassWithTablesAndNoIdentityTableIsReportedOnceAndEachUnassignedTableOnItsOwn() {
    final var page =
        check(
            List.of(
                bound(CUSTOMER, row(CUSTOMER, CUSTOMERS, null, null)),
                bound(CUSTOMER, row(CUSTOMER, ADDRESSES, null, null))),
            context(null, Map.of()),
            Progress.start());

    assertEquals(
        List.of(
            "noIdentityTable Customer -",
            "unassignedBinding Customer customers",
            "unassignedBinding Customer addresses"),
        summary(page.entries()));
    assertEquals(Set.of(CUSTOMER.getId()), page.progress().settledConcepts());
  }

  @Test
  void aClassCheckedOnAnEarlierPageIsNotReportedAgain() {
    final var page =
        check(
            List.of(bound(CUSTOMER, row(CUSTOMER, ADDRESSES, null, null))),
            context(null, Map.of()),
            new Progress(Set.of(CUSTOMER.getId()), List.of(CUSTOMERS)));

    assertEquals(List.of("unassignedBinding Customer addresses"), summary(page.entries()));
  }

  @Test
  void anIdentityTableTheCallerCannotViewStillCountsAndIsNeverNamed() {
    final var hidden =
        new Identity(row(CUSTOMER, CUSTOMERS, OntologyBindingRole.IDENTITY, 2), null);
    final var contributing =
        row(CUSTOMER, ADDRESSES, OntologyBindingRole.CONTRIBUTING, List.of(List.of("customer_id")));

    final var page =
        check(
            List.of(bound(CUSTOMER, contributing)),
            context(null, Map.of(CUSTOMER.getId(), hidden)),
            Progress.start());

    assertEquals(List.of(), page.entries());
  }

  @Test
  void aContributingKeyOfAnotherLengthIsReportedWithBothLengths() {
    final var contributing =
        row(CUSTOMER, ADDRESSES, OntologyBindingRole.CONTRIBUTING, List.of(List.of("customer_id")));

    final var entries =
        check(List.of(bound(CUSTOMER, contributing)), context(null, identities()), Progress.start())
            .entries();

    assertEquals(List.of("keyLengthMismatch Customer addresses"), summary(entries));
    assertEquals(1, entries.getFirst().getKeyLength());
    assertEquals(2, entries.getFirst().getRelatedKeyLength());
    assertEquals(CUSTOMERS.getId(), entries.getFirst().getRelatedAsset().getId());
  }

  @Test
  void pairedKeyColumnsOfDifferentKindsAreReportedAndTypesOfOneFamilyAreNot() {
    final var contributing =
        row(
            CUSTOMER,
            ADDRESSES,
            OntologyBindingRole.CONTRIBUTING,
            List.of(List.of("tenant_code"), List.of("customer_id")));

    final var entries =
        check(List.of(bound(CUSTOMER, contributing)), context(null, identities()), Progress.start())
            .entries();

    assertEquals(List.of("keyTypeMismatch Customer addresses"), summary(entries));
    final var mismatch = entries.getFirst();
    assertEquals(List.of("tenant_code"), mismatch.getColumnPath());
    assertEquals(ColumnDataType.INT, mismatch.getDataType());
    assertEquals(List.of("tenant"), mismatch.getRelatedColumnPath());
    assertEquals(ColumnDataType.VARCHAR, mismatch.getRelatedDataType());
    assertEquals(CUSTOMERS.getId(), mismatch.getRelatedAsset().getId());
  }

  @Test
  void aKeyColumnThatNoLongerExistsIsNoTypeFinding() {
    final var contributing =
        row(
            CUSTOMER,
            ADDRESSES,
            OntologyBindingRole.CONTRIBUTING,
            List.of(List.of("dropped"), List.of("customer_id")));

    assertEquals(
        List.of(),
        check(List.of(bound(CUSTOMER, contributing)), context(null, identities()), Progress.start())
            .entries());
  }

  @Test
  void aRelationColumnWithoutAJoinIsReportedAndAnAttributeColumnIsNot() {
    final var placedBy = property("placedBy", OntologyPropertyKind.OBJECT);
    final var total = property("total", OntologyPropertyKind.DATA);
    final var identity =
        row(
            ORDER,
            ADDRESSES,
            OntologyBindingRole.IDENTITY,
            List.of(List.of("customer_id")),
            binding(placedBy, "customer_id", null),
            binding(total, "tenant_code", null));

    final var entries =
        check(
                List.of(bound(ORDER, identity)),
                new Context(
                    null,
                    Map.of(ORDER.getId(), new Identity(identity, ADDRESSES)),
                    Map.of(placedBy.getId(), placedBy, total.getId(), total),
                    Map.of()),
                Progress.start())
            .entries();

    assertEquals(List.of("relationColumnWithoutJoin Order addresses"), summary(entries));
    assertEquals(placedBy.getId(), entries.getFirst().getProperty().getId());
    assertEquals(List.of("customer_id"), entries.getFirst().getColumnPath());
  }

  @Test
  void anInferredJoinIsReportedUntilItIsConfirmed() {
    final var placedBy = property("placedBy", OntologyPropertyKind.OBJECT);
    final var inferred = join(OntologyJoinStatus.INFERRED, CUSTOMERS, "customer_id", "id");
    final var confirmed = join(OntologyJoinStatus.CONFIRMED, CUSTOMERS, "customer_id", "id");

    final var open = joinEntries(placedBy, inferred, Map.of(CUSTOMERS.getId(), CUSTOMERS));
    assertEquals(List.of("joinNotConfirmed Order addresses"), summary(open));
    assertEquals(CUSTOMERS.getId(), open.getFirst().getRelatedAsset().getId());
    assertEquals(placedBy.getId(), open.getFirst().getProperty().getId());
    assertEquals(List.of("customer_id"), open.getFirst().getColumnPath());

    assertEquals(List.of(), joinEntries(placedBy, confirmed, Map.of(CUSTOMERS.getId(), CUSTOMERS)));

    final var hiddenTarget = joinEntries(placedBy, inferred, Map.of());
    assertEquals(List.of("joinNotConfirmed Order addresses"), summary(hiddenTarget));
    assertNull(hiddenTarget.getFirst().getRelatedAsset());
  }

  @Test
  void joinColumnsOfDifferentKindsAreReported() {
    final var placedBy = property("placedBy", OntologyPropertyKind.OBJECT);
    final var join = join(OntologyJoinStatus.CONFIRMED, CUSTOMERS, "customer_id", "tenant");

    final var entries = joinEntries(placedBy, join, Map.of(CUSTOMERS.getId(), CUSTOMERS));

    assertEquals(List.of("joinTypeMismatch Order addresses"), summary(entries));
    final var mismatch = entries.getFirst();
    assertEquals(List.of("customer_id"), mismatch.getColumnPath());
    assertEquals(ColumnDataType.INT, mismatch.getDataType());
    assertEquals(List.of("tenant"), mismatch.getRelatedColumnPath());
    assertEquals(ColumnDataType.VARCHAR, mismatch.getRelatedDataType());
    assertEquals(CUSTOMERS.getId(), mismatch.getRelatedAsset().getId());
    assertEquals(placedBy.getId(), mismatch.getProperty().getId());
  }

  @Test
  void aTableOutsideTheMappingSourceIsReportedWithItsDatabase() {
    final var page =
        check(
            List.of(
                bound(CUSTOMER, row(CUSTOMER, CUSTOMERS, OntologyBindingRole.IDENTITY, 2)),
                bound(ORDER, row(ORDER, LEADS, OntologyBindingRole.IDENTITY, 1))),
            context(SALES, bothIdentities()),
            Progress.start());

    assertEquals(List.of("outsideMappingSource Order leads"), summary(page.entries()));
    assertEquals(List.of(MARKETING), page.entries().getFirst().getDatabases());
  }

  @Test
  void withoutAMappingSourceTablesInTwoDatabasesAreReportedWithBothDatabases() {
    final var page =
        check(
            List.of(
                bound(CUSTOMER, row(CUSTOMER, CUSTOMERS, OntologyBindingRole.IDENTITY, 2)),
                bound(ORDER, row(ORDER, LEADS, OntologyBindingRole.IDENTITY, 1))),
            context(null, bothIdentities()),
            Progress.start());

    assertEquals(List.of("multipleDatabases - -"), summary(page.entries()));
    assertEquals(List.of(SALES, MARKETING), page.entries().getFirst().getDatabases());
    assertEquals(List.of(CUSTOMERS, LEADS), page.progress().databaseWitnesses());
  }

  @Test
  void aDatabaseFirstFoundOnALaterPageIsReportedWithTheOnesFoundBefore() {
    final var leads = List.of(bound(ORDER, row(ORDER, LEADS, OntologyBindingRole.IDENTITY, 1)));
    final var identities =
        Map.of(
            ORDER.getId(), new Identity(row(ORDER, LEADS, OntologyBindingRole.IDENTITY, 1), LEADS));

    final var second =
        check(leads, context(null, identities), new Progress(Set.of(), List.of(CUSTOMERS)));
    assertEquals(List.of("multipleDatabases - -"), summary(second.entries()));
    assertEquals(List.of(SALES, MARKETING), second.entries().getFirst().getDatabases());

    final var third =
        check(leads, context(null, identities), new Progress(Set.of(), List.of(CUSTOMERS, LEADS)));
    assertEquals(List.of(), third.entries());

    final var single = check(leads, context(null, identities), Progress.start());
    assertEquals(List.of(), single.entries());
  }

  @Test
  void typesOfOneFamilyPairAndOtherTypesPairOnlyWithThemselves() {
    assertTrue(OntologyMappingHealthRules.sameFamily(ColumnDataType.INT, ColumnDataType.BIGINT));
    assertTrue(OntologyMappingHealthRules.sameFamily(ColumnDataType.DECIMAL, ColumnDataType.INT));
    assertTrue(OntologyMappingHealthRules.sameFamily(ColumnDataType.VARCHAR, ColumnDataType.TEXT));
    assertTrue(
        OntologyMappingHealthRules.sameFamily(ColumnDataType.TIMESTAMP, ColumnDataType.DATETIME));
    assertTrue(OntologyMappingHealthRules.sameFamily(ColumnDataType.UUID, ColumnDataType.UUID));
    assertFalse(OntologyMappingHealthRules.sameFamily(ColumnDataType.INT, ColumnDataType.VARCHAR));
    assertFalse(OntologyMappingHealthRules.sameFamily(ColumnDataType.UUID, ColumnDataType.STRING));
    assertFalse(
        OntologyMappingHealthRules.sameFamily(ColumnDataType.DATE, ColumnDataType.TIMESTAMP));
    assertFalse(OntologyMappingHealthRules.sameFamily(ColumnDataType.BOOLEAN, ColumnDataType.INT));
  }

  private static OntologyMappingHealthRules.Page check(
      final List<BoundTable> tables, final Context context, final Progress earlier) {
    return OntologyMappingHealthRules.check(tables, context, earlier);
  }

  /** The findings for an Order class whose identity table carries one relation column. */
  private static List<OntologyMappingHealthEntry> joinEntries(
      final OntologyProperty property,
      final OntologyColumnJoin join,
      final Map<UUID, Table> joinTargets) {
    final var identity =
        row(
            ORDER,
            ADDRESSES,
            OntologyBindingRole.IDENTITY,
            List.of(List.of("customer_id")),
            binding(property, "customer_id", join));
    return check(
            List.of(bound(ORDER, identity)),
            new Context(
                null,
                Map.of(ORDER.getId(), new Identity(identity, ADDRESSES)),
                Map.of(property.getId(), property),
                joinTargets),
            Progress.start())
        .entries();
  }

  /** The Customer class with `customers` as its identity table, keyed by tenant then id. */
  private static Map<UUID, Identity> identities() {
    return Map.of(
        CUSTOMER.getId(),
        new Identity(row(CUSTOMER, CUSTOMERS, OntologyBindingRole.IDENTITY, 2), CUSTOMERS));
  }

  /** Customer with `customers` and Order with `leads`, each as its class's identity table. */
  private static Map<UUID, Identity> bothIdentities() {
    return Map.of(
        CUSTOMER.getId(),
        new Identity(row(CUSTOMER, CUSTOMERS, OntologyBindingRole.IDENTITY, 2), CUSTOMERS),
        ORDER.getId(),
        new Identity(row(ORDER, LEADS, OntologyBindingRole.IDENTITY, 1), LEADS));
  }

  private static Context context(
      final EntityReference mappingSource, final Map<UUID, Identity> identities) {
    return new Context(mappingSource, identities, Map.of(), Map.of());
  }

  private static List<String> summary(final List<OntologyMappingHealthEntry> entries) {
    return entries.stream()
        .map(
            entry ->
                "%s %s %s"
                    .formatted(
                        entry.getType().value(),
                        entry.getConcept() == null ? "-" : entry.getConcept().getName(),
                        entry.getAsset() == null ? "-" : entry.getAsset().getName()))
        .toList();
  }

  private static BoundTable bound(final EntityReference concept, final BindingRow row) {
    final Table table =
        List.of(CUSTOMERS, ADDRESSES, LEADS).stream()
            .filter(candidate -> candidate.getId().equals(row.assetId()))
            .findFirst()
            .orElseThrow();
    return new BoundTable(row, concept, table);
  }

  /** A row whose key is the first {@code keyColumns} columns of the table, in column order. */
  private static BindingRow row(
      final EntityReference concept,
      final Table table,
      final OntologyBindingRole role,
      final int keyColumns) {
    return row(
        concept,
        table,
        role,
        table.getColumns().stream()
            .limit(keyColumns)
            .map(column -> List.of(column.getName()))
            .toList());
  }

  private static BindingRow row(
      final EntityReference concept,
      final Table table,
      final OntologyBindingRole role,
      final List<List<String>> key,
      final OntologyColumnBinding... columns) {
    return new BindingRow(
        concept.getId(),
        table.getId(),
        OntologyBindingAssetType.TABLE,
        "hash",
        List.of(columns),
        role,
        key,
        null);
  }

  @Test
  void anUnmappedRelationBetweenTwoMappedClassesIsReportedOnce() {
    final OntologyProperty deliveredTo = property("delivered To", OntologyPropertyKind.OBJECT);
    final Table orders = table("orders", SALES, column("id", ColumnDataType.BIGINT));
    final Table regions = table("regions", SALES, column("id", ColumnDataType.BIGINT));
    final Identity orderIdentity =
        new Identity(
            row(ORDER, orders, OntologyBindingRole.IDENTITY, List.of(List.of("id"))), orders);
    final Identity regionIdentity =
        new Identity(
            row(CUSTOMER, regions, OntologyBindingRole.IDENTITY, List.of(List.of("id"))), regions);
    final var context =
        new Context(
            SALES,
            Map.of(ORDER.getId(), orderIdentity),
            Map.of(),
            Map.of(),
            List.of(new MappedRelation(ORDER.getId(), deliveredTo, regionIdentity, false)));

    final var page =
        check(
            List.of(
                new BoundTable(orderIdentity.row(), ORDER, orders),
                bound(
                    ORDER,
                    row(
                        ORDER,
                        ADDRESSES,
                        OntologyBindingRole.CONTRIBUTING,
                        List.of(List.of("customer_id"))))),
            context,
            Progress.start());

    assertEquals(List.of("relationWithoutJoin Order orders"), summary(page.entries()));
    assertEquals(deliveredTo.getId(), page.entries().getFirst().getProperty().getId());
    assertEquals(regions.getId(), page.entries().getFirst().getRelatedAsset().getId());
  }

  @Test
  void aRelationWithAnExistingJoinOrBindingIsNotReportedAsRelationWithoutJoin() {
    final OntologyProperty deliveredTo = property("delivered To", OntologyPropertyKind.OBJECT);
    final Table orders = table("orders", SALES, column("id", ColumnDataType.BIGINT));
    final Table regions = table("regions", SALES, column("id", ColumnDataType.BIGINT));
    final Identity orderIdentity =
        new Identity(
            row(ORDER, orders, OntologyBindingRole.IDENTITY, List.of(List.of("id"))), orders);
    final Identity regionIdentity =
        new Identity(
            row(CUSTOMER, regions, OntologyBindingRole.IDENTITY, List.of(List.of("id"))), regions);
    final var context =
        new Context(
            SALES,
            Map.of(ORDER.getId(), orderIdentity),
            Map.of(),
            Map.of(),
            List.of(new MappedRelation(ORDER.getId(), deliveredTo, regionIdentity, true)));

    final var page =
        check(
            List.of(new BoundTable(orderIdentity.row(), ORDER, orders)), context, Progress.start());

    assertEquals(List.of(), page.entries());
  }

  @Test
  void anUnmappedRelationWithAHiddenTargetTableOmitsTheTargetTable() {
    final OntologyProperty deliveredTo = property("delivered To", OntologyPropertyKind.OBJECT);
    final Table orders = table("orders", SALES, column("id", ColumnDataType.BIGINT));
    final Table regions = table("regions", SALES, column("id", ColumnDataType.BIGINT));
    final Identity orderIdentity =
        new Identity(
            row(ORDER, orders, OntologyBindingRole.IDENTITY, List.of(List.of("id"))), orders);
    final Identity hiddenRegionIdentity =
        new Identity(
            row(CUSTOMER, regions, OntologyBindingRole.IDENTITY, List.of(List.of("id"))), null);
    final var context =
        new Context(
            SALES,
            Map.of(ORDER.getId(), orderIdentity),
            Map.of(),
            Map.of(),
            List.of(new MappedRelation(ORDER.getId(), deliveredTo, hiddenRegionIdentity, false)));

    final var page =
        check(
            List.of(new BoundTable(orderIdentity.row(), ORDER, orders)), context, Progress.start());

    assertEquals(List.of("relationWithoutJoin Order orders"), summary(page.entries()));
    assertNull(page.entries().getFirst().getRelatedAsset());
  }

  private static OntologyColumnBinding binding(
      final OntologyProperty property, final String column, final OntologyColumnJoin join) {
    return new OntologyColumnBinding()
        .withPropertyId(property.getId())
        .withColumnPath(List.of(column))
        .withJoin(join);
  }

  private static OntologyColumnJoin join(
      final OntologyJoinStatus status,
      final Table target,
      final String child,
      final String parent) {
    return new OntologyColumnJoin()
        .withTargetAssetId(target.getId())
        .withStatus(status)
        .withOn(
            List.of(
                new OntologyJoinColumnPair()
                    .withChild(List.of(child))
                    .withParent(List.of(parent))));
  }

  private static OntologyProperty property(final String name, final OntologyPropertyKind kind) {
    return new OntologyProperty().withId(UUID.randomUUID()).withName(name).withKind(kind);
  }

  private static Table table(
      final String name, final EntityReference database, final Column... columns) {
    return new Table()
        .withId(UUID.randomUUID())
        .withName(name)
        .withFullyQualifiedName("service." + database.getName() + ".public." + name)
        .withDatabase(database)
        .withColumns(List.of(columns));
  }

  private static Column column(final String name, final ColumnDataType type) {
    return new Column().withName(name).withDataType(type);
  }

  private static EntityReference database(final String name) {
    return reference("database", name);
  }

  private static EntityReference reference(final String type, final String name) {
    return new EntityReference().withId(UUID.randomUUID()).withType(type).withName(name);
  }
}
