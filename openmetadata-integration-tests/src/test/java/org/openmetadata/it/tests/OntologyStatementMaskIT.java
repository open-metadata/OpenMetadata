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
package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.openmetadata.it.tests.OntologyMappingFixtures.admin;
import static org.openmetadata.it.tests.OntologyMappingFixtures.binding;
import static org.openmetadata.it.tests.OntologyMappingFixtures.column;
import static org.openmetadata.it.tests.OntologyMappingFixtures.put;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.DatabaseTestFactory;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.schema.api.data.CreateOntologyProperty;
import org.openmetadata.schema.api.data.OntologyFindStatementRequest;
import org.openmetadata.schema.api.data.OntologyOpenStatementRequest;
import org.openmetadata.schema.api.data.OntologyStatementColumn;
import org.openmetadata.schema.api.data.OntologyStatementMask;
import org.openmetadata.schema.api.data.OntologyStatementMaskedColumns;
import org.openmetadata.schema.api.data.OntologyStatementPlan;
import org.openmetadata.schema.api.data.OntologyStatementVersion;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.api.services.CreateDatabaseService.DatabaseServiceType;
import org.openmetadata.schema.entity.data.DatabaseSchema;
import org.openmetadata.schema.entity.data.Ontology;
import org.openmetadata.schema.entity.data.OntologyConcept;
import org.openmetadata.schema.entity.data.OntologyProperty;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.services.DatabaseService;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyPropertyKind;
import org.openmetadata.sdk.network.HttpMethod;
import org.openmetadata.service.Entity;

/** The statement endpoints withhold the columns that a request's mask names. */
class OntologyStatementMaskIT {
  private static final TestNamespace NAMESPACE = new TestNamespace("OntologyStatementMaskIT");
  private static final URI XSD_STRING = URI.create("http://www.w3.org/2001/XMLSchema#string");
  private static OntologyConcept type;
  private static Table table;

  @BeforeAll
  static void bindAClassToATableWithAnEmailColumn() {
    final Ontology ontology = BaseOntologyApprovalIT.createOntology(NAMESPACE, "statementMask");
    final DatabaseService service =
        NAMESPACE.trackRoot(
            Entity.DATABASE_SERVICE,
            admin()
                .databaseServices()
                .create(
                    new CreateDatabaseService()
                        .withName(NAMESPACE.prefix("svc"))
                        .withServiceType(DatabaseServiceType.Postgres)));
    final DatabaseSchema schema =
        DatabaseSchemaTestFactory.create(
            DatabaseTestFactory.create(NAMESPACE, service.getFullyQualifiedName())
                .getFullyQualifiedName(),
            "sales");
    table =
        OntologyMappingFixtures.table(
            schema,
            "people",
            column("id", ColumnDataType.INT),
            column("name", ColumnDataType.VARCHAR),
            column("email", ColumnDataType.VARCHAR));
    type =
        BaseOntologyApprovalIT.declareClass(
            ontology, "Person", URI.create("https://example.org/mask#Person"));
    put(
        admin(),
        type,
        binding(table, OntologyBindingRole.IDENTITY, "id")
            .withColumns(
                List.of(
                    column(property(ontology, "personName", true), "name"),
                    column(property(ontology, "personEmail", false), "email"))),
        0L);
  }

  @AfterAll
  static void deleteWhatTheClassCreated() {
    BaseOntologyIT.deleteRoots(NAMESPACE);
  }

  @Test
  void findWithNoMaskReturnsEveryColumnAndMarksNone() {
    final OntologyStatementPlan plan = find(null);

    assertEquals(
        "SELECT t0.id, t0.name, t0.email\nFROM "
            + from()
            + " t0\nWHERE t0.id IS NOT NULL\nLIMIT 25",
        plan.getSql());
    assertEquals(List.of(false, false, false), masked(plan));
    assertEquals(List.of(true, false, false), keys(plan));
  }

  @Test
  void findWithAMaskedColumnWritesNullForItAndKeepsTheOthers() {
    final OntologyStatementPlan plan =
        find(
            new OntologyStatementMask()
                .withColumns(
                    List.of(
                        new OntologyStatementMaskedColumns()
                            .withTable(table.getId())
                            .withNames(List.of("email")))));

    assertEquals(
        "SELECT t0.id, t0.name, NULL AS email\nFROM "
            + from()
            + " t0\n"
            + "WHERE t0.id IS NOT NULL\nLIMIT 25",
        plan.getSql());
    assertEquals(List.of(false, false, true), masked(plan));
  }

  @Test
  void openWithAMaskedTableNullsEveryColumnButTheKey() {
    final OntologyStatementPlan plan =
        statement(
            "open",
            new OntologyOpenStatementRequest()
                .withVersion(OntologyStatementVersion.DRAFT)
                .withKey(List.of(7))
                .withMask(new OntologyStatementMask().withTables(List.of(table.getId()))));

    assertEquals(
        "SELECT t0.id, NULL AS name, NULL AS email\nFROM "
            + from()
            + " t0\n"
            + "WHERE t0.id = 7\nLIMIT 101",
        plan.getSql());
    assertEquals(List.of(true, true, true), masked(plan));
    assertEquals(List.of(true, false, false), keys(plan));
  }

  private static String from() {
    return "sales.people";
  }

  private static OntologyProperty property(
      final Ontology ontology, final String name, final boolean displayName) {
    return admin()
        .ontologyProperties()
        .create(
            new CreateOntologyProperty()
                .withName(name)
                .withOntology(ontology.getFullyQualifiedName())
                .withKind(OntologyPropertyKind.DATA)
                .withDomain(List.of(type.getIri()))
                .withRange(List.of(XSD_STRING))
                .withIsDisplayName(displayName));
  }

  private static OntologyStatementPlan find(final OntologyStatementMask mask) {
    return statement(
        "find",
        new OntologyFindStatementRequest()
            .withVersion(OntologyStatementVersion.DRAFT)
            .withMask(mask));
  }

  private static OntologyStatementPlan statement(final String kind, final Object request) {
    return admin()
        .getHttpClient()
        .execute(
            HttpMethod.POST,
            "/v1/ontologyConcepts/" + type.getId() + "/statements/" + kind,
            request,
            OntologyStatementPlan.class);
  }

  private static List<Boolean> masked(final OntologyStatementPlan plan) {
    return plan.getColumns().stream().map(OntologyStatementColumn::getMasked).toList();
  }

  private static List<Boolean> keys(final OntologyStatementPlan plan) {
    return plan.getColumns().stream().map(OntologyStatementColumn::getKey).toList();
  }
}
