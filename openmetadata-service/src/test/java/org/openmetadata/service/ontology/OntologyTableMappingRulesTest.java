/*
 *  Copyright 2026 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.api.data.OntologyStatementVersionRead;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyBindingAssetType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyColumnBinding;
import org.openmetadata.schema.type.OntologyColumnJoin;
import org.openmetadata.schema.type.OntologyJoinColumnPair;
import org.openmetadata.schema.type.OntologyJoinStatus;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.schema.type.OntologyRowFilter;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.OntologyConceptBindingDAO.BindingRow;
import org.openmetadata.service.ontology.OntologyTableMapping.Applies;
import org.openmetadata.service.ontology.OntologyTableMapping.Broken;
import org.openmetadata.service.ontology.OntologyTableMapping.ClassMapping;
import org.openmetadata.service.ontology.OntologyTableMapping.TableBinding;
import org.openmetadata.service.ontology.OntologyTableMappingRules.Facts;

class OntologyTableMappingRulesTest {
  private static final String NS = "https://example.org/";
  private static final OntologyStatementVersionRead VERSION =
      new OntologyStatementVersionRead().withKind(OntologyStatementVersion.DRAFT);

  /** A small world that each test fills in and reads through {@link #build}. */
  private static final class World {
    private long next = 1;
    private final List<BindingRow> rows = new ArrayList<>();
    private final Map<UUID, Table> tables = new HashMap<>();
    private final Set<UUID> viewableTables = new HashSet<>();
    private final Map<UUID, OntologyConcept> classes = new HashMap<>();
    private final Set<UUID> viewableClasses = new HashSet<>();
    private final Map<UUID, OntologyProperty> properties = new HashMap<>();
    private final Set<UUID> viewableProperties = new HashSet<>();
    private final Map<String, Set<String>> parents = new HashMap<>();

    UUID id() {
      return new UUID(0, next++);
    }

    OntologyConcept type(final String name) {
      final OntologyConcept type =
          new OntologyConcept().withId(id()).withName(name).withIri(URI.create(NS + name));
      classes.put(type.getId(), type);
      viewableClasses.add(type.getId());
      return type;
    }

    OntologyConcept hiddenType(final String name) {
      final OntologyConcept type = type(name);
      viewableClasses.remove(type.getId());
      return type;
    }

    Table table(final String name, final String... columns) {
      final List<Column> list = new ArrayList<>();
      for (final String column : columns) {
        list.add(new Column().withName(column).withDataType(ColumnDataType.INT));
      }
      final Table table =
          new Table()
              .withId(id())
              .withName(name)
              .withFullyQualifiedName("svc.db.public." + name)
              .withColumns(list);
      tables.put(table.getId(), table);
      viewableTables.add(table.getId());
      return table;
    }

    Table hiddenTable(final String name, final String... columns) {
      final Table table = table(name, columns);
      viewableTables.remove(table.getId());
      return table;
    }

    OntologyProperty data(final String name) {
      return property(name, OntologyPropertyKind.DATA, List.of());
    }

    OntologyProperty relation(final String name, final String... range) {
      return property(
          name,
          OntologyPropertyKind.OBJECT,
          List.of(range).stream().map(iri -> URI.create(NS + iri)).toList());
    }

    private OntologyProperty property(
        final String name, final OntologyPropertyKind kind, final List<URI> range) {
      final OntologyProperty property =
          new OntologyProperty()
              .withId(id())
              .withName(name)
              .withIri(URI.create(NS + name))
              .withKind(kind)
              .withRange(range);
      properties.put(property.getId(), property);
      viewableProperties.add(property.getId());
      return property;
    }

    OntologyProperty hiddenProperty(final String name) {
      final OntologyProperty property = data(name);
      viewableProperties.remove(property.getId());
      return property;
    }

    void bind(
        final OntologyConcept type,
        final Table table,
        final OntologyBindingRole role,
        final String key,
        final OntologyColumnBinding... columns) {
      bind(type, table, role, key, null, columns);
    }

    void bind(
        final OntologyConcept type,
        final Table table,
        final OntologyBindingRole role,
        final String key,
        final OntologyRowFilter filter,
        final OntologyColumnBinding... columns) {
      rows.add(
          new BindingRow(
              type.getId(),
              table.getId(),
              OntologyBindingAssetType.TABLE,
              "hash",
              List.of(columns),
              role,
              key == null ? null : List.of(List.of(key)),
              filter));
    }

    OntologyTableMapping build() {
      return OntologyTableMappingRules.build(
          new Facts(
              VERSION,
              rows,
              tables,
              viewableTables,
              classes,
              viewableClasses,
              properties,
              viewableProperties,
              parents));
    }
  }

  private static OntologyColumnBinding column(final OntologyProperty property, final String path) {
    return new OntologyColumnBinding()
        .withPropertyId(property.getId())
        .withColumnPath(List.of(path));
  }

  private static OntologyColumnBinding link(
      final OntologyProperty relation,
      final String path,
      final Table target,
      final OntologyJoinStatus status) {
    return column(relation, path)
        .withJoin(
            new OntologyColumnJoin()
                .withTargetAssetId(target.getId())
                .withStatus(status)
                .withOn(
                    List.of(
                        new OntologyJoinColumnPair()
                            .withChild(List.of(path))
                            .withParent(List.of("id")))));
  }

  private static List<String> names(final ClassMapping mapping) {
    return mapping.tables().stream().map(bound -> bound.table().fullyQualifiedName()).toList();
  }

  @Test
  void aClassListsItsIdentityTableThenContributingTablesByNameThenUnassignedTablesByName() {
    final World world = new World();
    final OntologyConcept customer = world.type("Customer");
    world.bind(customer, world.table("zeta", "id"), OntologyBindingRole.IDENTITY, "id");
    world.bind(customer, world.table("mid", "id"), OntologyBindingRole.CONTRIBUTING, "id");
    world.bind(customer, world.table("beta", "id"), null, null);
    world.bind(customer, world.table("alpha", "id"), OntologyBindingRole.CONTRIBUTING, "id");
    world.bind(customer, world.table("aaa", "id"), null, null);

    final OntologyTableMapping mapping = world.build();

    assertEquals(1, mapping.classes().size());
    assertEquals(NS + "Customer", mapping.classes().getFirst().iri().toString());
    assertEquals(
        List.of(
            "svc.db.public.zeta",
            "svc.db.public.alpha",
            "svc.db.public.mid",
            "svc.db.public.aaa",
            "svc.db.public.beta"),
        names(mapping.classes().getFirst()));
    assertEquals(
        Arrays.asList(
            OntologyBindingRole.IDENTITY,
            OntologyBindingRole.CONTRIBUTING,
            OntologyBindingRole.CONTRIBUTING,
            null,
            null),
        mapping.classes().getFirst().tables().stream().map(TableBinding::role).toList());
    assertEquals(0, mapping.hiddenTables());
    assertEquals(0, mapping.hiddenClasses());
    assertEquals(0, mapping.hiddenProperties());
  }

  @Test
  void classesComeInIriOrderAndColumnsInBindingOrder() {
    final World world = new World();
    final OntologyProperty name = world.data("name");
    final OntologyProperty age = world.data("age");
    final Table people = world.table("people", "id", "age", "name");
    world.bind(
        world.type("Zebra"),
        people,
        OntologyBindingRole.IDENTITY,
        "id",
        column(name, "name"),
        column(age, "age"));
    world.bind(world.type("Ant"), world.table("ants", "id"), OntologyBindingRole.IDENTITY, "id");

    final OntologyTableMapping mapping = world.build();

    assertEquals(
        List.of(NS + "Ant", NS + "Zebra"),
        mapping.classes().stream().map(type -> type.iri().toString()).toList());
    assertEquals(
        List.of(NS + "name", NS + "age"),
        mapping.classes().get(1).tables().getFirst().dataColumns().stream()
            .map(data -> data.propertyIri().toString())
            .toList());
    assertEquals(
        List.of(List.of("name"), List.of("age")),
        mapping.classes().get(1).tables().getFirst().dataColumns().stream()
            .map(data -> data.columnPath())
            .toList());
    assertEquals(List.of(List.of("id")), mapping.classes().get(1).tables().getFirst().subjectKey());
  }

  @Test
  void aHiddenIdentityTableIsCountedAndTheContributingTableStaysListed() {
    final World world = new World();
    final OntologyConcept customer = world.type("Customer");
    world.bind(customer, world.hiddenTable("hidden_id", "id"), OntologyBindingRole.IDENTITY, "id");
    world.bind(customer, world.table("notes", "id"), OntologyBindingRole.CONTRIBUTING, "id");

    final OntologyTableMapping mapping = world.build();

    assertEquals(List.of("svc.db.public.notes"), names(mapping.classes().getFirst()));
    assertEquals(1, mapping.hiddenTables());
    assertEquals(0, mapping.hiddenClasses());
    assertEquals(0, mapping.hiddenProperties());
  }

  @Test
  void aHiddenContributingTableIsCountedAndTheIdentityTableStaysListed() {
    final World world = new World();
    final OntologyConcept customer = world.type("Customer");
    world.bind(customer, world.table("customers", "id"), OntologyBindingRole.IDENTITY, "id");
    world.bind(customer, world.hiddenTable("secret", "id"), OntologyBindingRole.CONTRIBUTING, "id");

    final OntologyTableMapping mapping = world.build();

    assertEquals(List.of("svc.db.public.customers"), names(mapping.classes().getFirst()));
    assertEquals(1, mapping.hiddenTables());
  }

  @Test
  void aClassWhoseTablesAreAllHiddenIsListedWithNoTables() {
    final World world = new World();
    world.bind(
        world.type("Customer"),
        world.hiddenTable("secret", "id"),
        OntologyBindingRole.IDENTITY,
        "id");

    final OntologyTableMapping mapping = world.build();

    assertEquals(1, mapping.classes().size());
    assertEquals(List.of(), mapping.classes().getFirst().tables());
    assertEquals(1, mapping.hiddenTables());
  }

  @Test
  void aHiddenClassIsCountedLeftOutAndItsTablesAreCountedWhenHidden() {
    final World world = new World();
    world.bind(
        world.type("Customer"), world.table("customers", "id"), OntologyBindingRole.IDENTITY, "id");
    final OntologyConcept secret = world.hiddenType("Secret");
    world.bind(secret, world.table("secrets", "id"), OntologyBindingRole.IDENTITY, "id");
    world.bind(secret, world.hiddenTable("vault", "id"), OntologyBindingRole.CONTRIBUTING, "id");

    final OntologyTableMapping mapping = world.build();

    assertEquals(
        List.of(NS + "Customer"),
        mapping.classes().stream().map(type -> type.iri().toString()).toList());
    assertEquals(1, mapping.hiddenClasses());
    assertEquals(1, mapping.hiddenTables());
    assertEquals(0, mapping.hiddenProperties());
  }

  @Test
  void aHiddenPropertyIsCountedOnceWhateverNumberOfColumnsBindItAndLeftOutOfTheColumns() {
    final World world = new World();
    final OntologyProperty visible = world.data("name");
    final OntologyProperty secret = world.hiddenProperty("salary");
    final OntologyConcept customer = world.type("Customer");
    world.bind(
        customer,
        world.table("customers", "id", "name", "pay", "bonus"),
        OntologyBindingRole.IDENTITY,
        "id",
        column(visible, "name"),
        column(secret, "pay"),
        column(secret, "bonus"));

    final OntologyTableMapping mapping = world.build();

    final TableBinding bound = mapping.classes().getFirst().tables().getFirst();
    assertEquals(List.of(NS + "name"), iris(bound));
    assertEquals(List.of(), bound.absentFromVersion());
    assertEquals(1, mapping.hiddenProperties());
    assertEquals(0, mapping.hiddenTables());
    assertEquals(0, mapping.hiddenClasses());
  }

  private static List<String> iris(final TableBinding bound) {
    return bound.dataColumns().stream().map(data -> data.propertyIri().toString()).toList();
  }

  @Test
  void aHiddenPropertyBoundOnAViewableTableOfAHiddenClassIsCounted() {
    final World world = new World();
    final OntologyProperty secret = world.hiddenProperty("secretValue");
    world.bind(
        world.hiddenType("SecretKind"),
        world.table("secret_rows", "id", "secret_val"),
        OntologyBindingRole.IDENTITY,
        "id",
        column(secret, "secret_val"));

    final OntologyTableMapping mapping = world.build();

    assertEquals(List.of(), mapping.classes());
    assertEquals(0, mapping.hiddenTables());
    assertEquals(1, mapping.hiddenClasses());
    assertEquals(1, mapping.hiddenProperties());
  }

  @Test
  void aPropertyOfAHiddenTableIsNotCounted() {
    final World world = new World();
    final OntologyProperty secret = world.hiddenProperty("salary");
    world.bind(
        world.type("Customer"),
        world.hiddenTable("customers", "id", "pay"),
        OntologyBindingRole.IDENTITY,
        "id",
        column(secret, "pay"));

    final OntologyTableMapping mapping = world.build();

    assertEquals(0, mapping.hiddenProperties());
    assertEquals(1, mapping.hiddenTables());
  }

  @Test
  void nothingHiddenAppearsInTheValueItsTextOrItsJson() {
    final World world = new World();
    final OntologyProperty secretProperty = world.hiddenProperty("salary");
    final OntologyConcept secretClass = world.hiddenType("Classified");
    final OntologyConcept customer = world.type("Customer");
    final Table secretTable = world.hiddenTable("vault_ledger", "id", "pay");
    world.bind(
        customer,
        world.table("customers", "id", "pay"),
        OntologyBindingRole.IDENTITY,
        "id",
        column(secretProperty, "pay"));
    world.bind(customer, secretTable, OntologyBindingRole.CONTRIBUTING, "id");
    world.bind(
        secretClass, world.table("classified_rows", "id"), OntologyBindingRole.IDENTITY, "id");

    final OntologyTableMapping mapping = world.build();
    final String text = mapping.toString();
    final String json = JsonUtils.pojoToJson(mapping);

    assertEquals(1, mapping.hiddenTables());
    assertEquals(1, mapping.hiddenClasses());
    assertEquals(1, mapping.hiddenProperties());
    for (final String shown : List.of(text, json)) {
      assertFalse(shown.contains("vault_ledger"));
      assertFalse(shown.contains(secretTable.getId().toString()));
      assertFalse(shown.contains("Classified"));
      assertFalse(shown.contains(secretClass.getId().toString()));
      assertFalse(shown.contains("salary"));
      assertFalse(shown.contains(secretProperty.getId().toString()));
      assertFalse(shown.contains("classified_rows"));
    }
  }

  @Test
  void aFilterWhoseColumnWasDroppedGivesTheReasonAndNoValue() {
    final World world = new World();
    world.bind(
        world.type("Customer"),
        world.table("customers", "id"),
        OntologyBindingRole.IDENTITY,
        "id",
        new OntologyRowFilter()
            .withColumn(List.of("region"))
            .withOperator(OntologyRowFilterOperator.EQUALS)
            .withValue("eu-secret"));

    final OntologyTableMapping mapping = world.build();

    final Broken broken =
        assertInstanceOf(
            Broken.class, mapping.classes().getFirst().tables().getFirst().rowFilter());
    assertEquals(
        "The row filter of table svc.db.public.customers names a column that the table no longer"
            + " has",
        broken.reason());
    assertFalse(mapping.toString().contains("eu-secret"));
    assertFalse(JsonUtils.pojoToJson(mapping).contains("eu-secret"));
  }

  @Test
  void aFilterWhoseValueNoLongerParsesGivesTheReasonAndNoValue() {
    final World world = new World();
    world.bind(
        world.type("Customer"),
        world.table("customers", "id", "region"),
        OntologyBindingRole.IDENTITY,
        "id",
        new OntologyRowFilter()
            .withColumn(List.of("region"))
            .withOperator(OntologyRowFilterOperator.EQUALS)
            .withValue("not-a-number-secret"));

    final OntologyTableMapping mapping = world.build();

    final Broken broken =
        assertInstanceOf(
            Broken.class, mapping.classes().getFirst().tables().getFirst().rowFilter());
    assertEquals(
        "A value of the row filter of table svc.db.public.customers no longer parses as the data"
            + " type of column region",
        broken.reason());
    assertFalse(mapping.toString().contains("not-a-number-secret"));
    assertFalse(JsonUtils.pojoToJson(mapping).contains("not-a-number-secret"));
  }

  @Test
  void aFilterThatStillAppliesIsParsedAndABindingWithNoFilterHasNone() {
    final World world = new World();
    final OntologyConcept customer = world.type("Customer");
    world.bind(
        customer,
        world.table("customers", "id", "region"),
        OntologyBindingRole.IDENTITY,
        "id",
        new OntologyRowFilter()
            .withColumn(List.of("region"))
            .withOperator(OntologyRowFilterOperator.GREATER_THAN)
            .withValue(7));
    world.bind(customer, world.table("notes", "id"), OntologyBindingRole.CONTRIBUTING, "id");

    final OntologyTableMapping mapping = world.build();

    final List<TableBinding> tables = mapping.classes().getFirst().tables();
    final Applies applies = assertInstanceOf(Applies.class, tables.get(0).rowFilter());
    assertEquals(List.of("region"), applies.filter().column());
    assertEquals(OntologyRowFilterOperator.GREATER_THAN, applies.filter().operator());
    assertEquals(1, applies.filter().values().size());
    assertNull(tables.get(1).rowFilter());
    assertEquals(
        "{\"filter\":{\"column\":[\"region\"],\"operator\":\"greaterThan\","
            + "\"values\":[{\"type\":\"INT\",\"source\":\"7\"}]}}",
        JsonUtils.pojoToJson(tables.get(0).rowFilter()));
  }

  @Test
  void aRelationColumnCarriesItsJoinStatusTargetPairsAndTheClassesThatIdentifyTheTarget() {
    final World world = new World();
    final OntologyProperty placed = world.relation("placedBy");
    final OntologyProperty approved = world.relation("approvedBy");
    final Table customers = world.table("customers", "id");
    world.bind(world.type("Customer"), customers, OntologyBindingRole.IDENTITY, "id");
    world.bind(
        world.type("Order"),
        world.table("orders", "id", "customer_id", "approver_id"),
        OntologyBindingRole.IDENTITY,
        "id",
        link(placed, "customer_id", customers, OntologyJoinStatus.CONFIRMED),
        link(approved, "approver_id", customers, OntologyJoinStatus.INFERRED));

    final OntologyTableMapping mapping = world.build();

    final TableBinding orders = mapping.classes().get(1).tables().getFirst();
    assertEquals(NS + "Order", mapping.classes().get(1).iri().toString());
    assertEquals(2, orders.relationColumns().size());
    final var first = orders.relationColumns().get(0);
    assertEquals(NS + "placedBy", first.relationIri().toString());
    assertEquals(List.of("customer_id"), first.columnPath());
    assertEquals(OntologyJoinStatus.CONFIRMED, first.join().status());
    assertEquals(customers.getId(), first.join().targetTableId());
    assertEquals(
        List.of(List.of("customer_id")), first.join().on().stream().map(p -> p.child()).toList());
    assertEquals(List.of(List.of("id")), first.join().on().stream().map(p -> p.parent()).toList());
    assertEquals(
        List.of(NS + "Customer"),
        first.join().objectClasses().stream().map(URI::toString).toList());
    assertEquals(OntologyJoinStatus.INFERRED, orders.relationColumns().get(1).join().status());
    assertEquals(List.of(), orders.dataColumns());
  }

  @Test
  void aTableThatIdentifiesTwoClassesGivesOnlyTheOnesInTheDeclaredRange() {
    final World world = new World();
    final OntologyProperty placedBy = world.relation("placedBy", "Customer");
    final Table parties = world.table("parties", "id");
    world.bind(world.type("Customer"), parties, OntologyBindingRole.IDENTITY, "id");
    world.bind(world.type("Supplier"), parties, OntologyBindingRole.IDENTITY, "id");
    world.bind(
        world.type("Order"),
        world.table("orders", "id", "party_id"),
        OntologyBindingRole.IDENTITY,
        "id",
        link(placedBy, "party_id", parties, OntologyJoinStatus.CONFIRMED));

    final OntologyTableMapping mapping = world.build();

    final TableBinding orders = mapping.classes().get(1).tables().getFirst();
    assertEquals(
        List.of(NS + "Customer"),
        orders.relationColumns().getFirst().join().objectClasses().stream()
            .map(URI::toString)
            .toList());
  }

  @Test
  void aRelationWithNoDeclaredRangeGivesEveryClassThatIdentifiesTheTargetInIriOrder() {
    final World world = new World();
    final OntologyProperty placedBy = world.relation("placedBy");
    final Table parties = world.table("parties", "id");
    world.bind(world.type("Supplier"), parties, OntologyBindingRole.IDENTITY, "id");
    world.bind(world.type("Customer"), parties, OntologyBindingRole.IDENTITY, "id");
    world.bind(
        world.type("Order"),
        world.table("orders", "id", "party_id"),
        OntologyBindingRole.IDENTITY,
        "id",
        link(placedBy, "party_id", parties, OntologyJoinStatus.CONFIRMED));

    final OntologyTableMapping mapping = world.build();

    final TableBinding orders = mapping.classes().get(1).tables().getFirst();
    assertEquals(
        List.of(NS + "Customer", NS + "Supplier"),
        orders.relationColumns().getFirst().join().objectClasses().stream()
            .map(URI::toString)
            .toList());
  }

  @Test
  void aRangeThatNamesASuperclassKeepsItsSubclassesAndDropsTheUnrelated() {
    final World world = new World();
    final OntologyProperty managedBy = world.relation("managedBy", "Person");
    world.parents.put(NS + "Employee", Set.of(NS + "Person"));
    final Table staff = world.table("staff", "id");
    world.bind(world.type("Employee"), staff, OntologyBindingRole.IDENTITY, "id");
    world.bind(world.type("Robot"), staff, OntologyBindingRole.IDENTITY, "id");
    world.bind(
        world.type("Team"),
        world.table("teams", "id", "manager_id"),
        OntologyBindingRole.IDENTITY,
        "id",
        link(managedBy, "manager_id", staff, OntologyJoinStatus.CONFIRMED));

    final OntologyTableMapping mapping = world.build();

    final TableBinding teams = mapping.classes().get(2).tables().getFirst();
    assertEquals(NS + "Team", mapping.classes().get(2).iri().toString());
    assertEquals(
        List.of(NS + "Employee"),
        teams.relationColumns().getFirst().join().objectClasses().stream()
            .map(URI::toString)
            .toList());
  }

  @Test
  void aRangeClassWithNoIdentityBindingOnTheTargetGivesAnEmptyList() {
    final World world = new World();
    final OntologyProperty placedBy = world.relation("placedBy", "Customer");
    final Table parties = world.table("parties", "id");
    world.bind(world.type("Customer"), parties, OntologyBindingRole.CONTRIBUTING, "id");
    world.bind(
        world.type("Order"),
        world.table("orders", "id", "party_id"),
        OntologyBindingRole.IDENTITY,
        "id",
        link(placedBy, "party_id", parties, OntologyJoinStatus.CONFIRMED));

    final OntologyTableMapping mapping = world.build();

    assertEquals(
        List.of(),
        mapping
            .classes()
            .get(1)
            .tables()
            .getFirst()
            .relationColumns()
            .getFirst()
            .join()
            .objectClasses());
  }

  @Test
  void aJoinOntoAHiddenTableIsCountedAndNotListedAndOntoADeletedTableIsNeither() {
    final World world = new World();
    final OntologyProperty placedBy = world.relation("placedBy");
    final OntologyProperty shippedTo = world.relation("shippedTo");
    final Table vault = world.hiddenTable("vault", "id");
    final Table gone = world.table("gone", "id");
    world.tables.remove(gone.getId());
    world.bind(
        world.type("Order"),
        world.table("orders", "id", "a", "b"),
        OntologyBindingRole.IDENTITY,
        "id",
        link(placedBy, "a", vault, OntologyJoinStatus.CONFIRMED),
        link(shippedTo, "b", gone, OntologyJoinStatus.CONFIRMED));

    final OntologyTableMapping mapping = world.build();

    assertEquals(List.of(), mapping.classes().getFirst().tables().getFirst().relationColumns());
    assertEquals(1, mapping.hiddenTables());
    assertFalse(JsonUtils.pojoToJson(mapping).contains(vault.getId().toString()));
  }

  @Test
  void aRelationColumnStoredBeforeJoinsExistedIsListedWithNoJoin() {
    final World world = new World();
    final OntologyProperty placedBy = world.relation("placedBy");
    world.bind(
        world.type("Order"),
        world.table("orders", "id", "a"),
        OntologyBindingRole.IDENTITY,
        "id",
        column(placedBy, "a"));

    final OntologyTableMapping mapping = world.build();

    final var relation =
        mapping.classes().getFirst().tables().getFirst().relationColumns().getFirst();
    assertEquals(NS + "placedBy", relation.relationIri().toString());
    assertNull(relation.join());
  }

  @Test
  void aClassWithNoBoundTableIsLeftOutAndADeletedTableIsCountedNowhere() {
    final World world = new World();
    world.type("Unbound");
    final Table gone = world.table("gone", "id");
    world.tables.remove(gone.getId());
    world.bind(world.type("OnlyDeleted"), gone, OntologyBindingRole.IDENTITY, "id");
    world.bind(
        world.type("Customer"), world.table("customers", "id"), OntologyBindingRole.IDENTITY, "id");

    final OntologyTableMapping mapping = world.build();

    assertEquals(
        List.of(NS + "Customer"),
        mapping.classes().stream().map(type -> type.iri().toString()).toList());
    assertEquals(0, mapping.hiddenTables());
    assertEquals(0, mapping.hiddenClasses());
  }

  @Test
  void aPropertyTheVersionLacksIsListedByColumnPathAndAColumnTheTableLostIsListedApart() {
    final World world = new World();
    final OntologyProperty lacking = world.data("retired");
    world.properties.remove(lacking.getId());
    final OntologyProperty name = world.data("name");
    world.bind(
        world.type("Customer"),
        world.table("customers", "id", "old"),
        OntologyBindingRole.IDENTITY,
        "id",
        column(lacking, "old"),
        column(name, "dropped"));

    final OntologyTableMapping mapping = world.build();

    final TableBinding bound = mapping.classes().getFirst().tables().getFirst();
    assertEquals(List.of(List.of("old")), bound.absentFromVersion());
    assertEquals(List.of(List.of("dropped")), bound.missingColumns());
    assertEquals(List.of(), bound.dataColumns());
    assertEquals(0, mapping.hiddenProperties());
    assertFalse(JsonUtils.pojoToJson(mapping).contains(lacking.getId().toString()));
  }

  @Test
  void aColumnTheTableLostIsNotListedWhenItsPropertyIsHidden() {
    final World world = new World();
    final OntologyProperty secret = world.hiddenProperty("secret");
    final OntologyProperty name = world.data("name");
    world.bind(
        world.type("Customer"),
        world.table("customers", "id"),
        OntologyBindingRole.IDENTITY,
        "id",
        column(secret, "secret_column"),
        column(name, "dropped"));

    final OntologyTableMapping mapping = world.build();

    final TableBinding bound = mapping.classes().getFirst().tables().getFirst();
    assertEquals(List.of(List.of("dropped")), bound.missingColumns());
    assertFalse(JsonUtils.pojoToJson(mapping).contains("secret_column"));
  }

  @Test
  void theTableCarriesItsIdNameServiceTypeAndColumns() {
    final World world = new World();
    final Table customers = world.table("customers", "id", "name");
    world.bind(world.type("Customer"), customers, OntologyBindingRole.IDENTITY, "id");

    final OntologyTableMapping.TableRef ref =
        world.build().classes().getFirst().tables().getFirst().table();

    assertEquals(customers.getId(), ref.id());
    assertEquals("svc.db.public.customers", ref.fullyQualifiedName());
    assertNull(ref.serviceType());
    assertEquals(List.of("id", "name"), ref.columns().stream().map(Column::getName).toList());
  }
}
