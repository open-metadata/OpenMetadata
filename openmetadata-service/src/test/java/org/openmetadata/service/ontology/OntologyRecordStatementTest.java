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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.openmetadata.service.ontology.OntologyMappingShapeModel.plan;
import static org.openmetadata.service.ontology.OntologyMappingShapeModel.read;
import static org.openmetadata.service.ontology.OntologyMappingShapeModel.sql;
import static org.openmetadata.service.ontology.OntologyMappingShapes.COLUMN_RELATION;
import static org.openmetadata.service.ontology.OntologyMappingShapes.COMPOSITE_KEY;
import static org.openmetadata.service.ontology.OntologyMappingShapes.FILTERED_IDENTITY;
import static org.openmetadata.service.ontology.OntologyMappingShapes.LINK_TABLE;
import static org.openmetadata.service.ontology.OntologyMappingShapes.REPEATED_CONTRIBUTION;
import static org.openmetadata.service.ontology.OntologyMappingShapes.UNFILTERED_IDENTITY;

import jakarta.ws.rs.ClientErrorException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.OntologyStatementEngineFamily;
import org.openmetadata.schema.type.OntologyBindingRole;
import org.openmetadata.schema.type.OntologyRowFilterOperator;
import org.openmetadata.service.exception.BadRequestException;
import org.openmetadata.service.ontology.OntologyConceptSqlGenerator.RecordStatement;
import org.openmetadata.service.ontology.OntologyMappingShapes.BindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.ColumnBindingSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.FilterSpec;
import org.openmetadata.service.ontology.OntologyMappingShapes.Shape;
import org.openmetadata.service.ontology.sql.FinishedStatement;
import org.openmetadata.service.ontology.sql.SqlEngineFamily;
import org.openmetadata.service.security.AuthorizationException;

/**
 * The statements that find the records of a class and open one record. Each starts from the
 * identity table of the class, whoever asks.
 */
class OntologyRecordStatementTest {
  private static final String POSTGRES = "Postgres";
  private static final String MYSQL = "Mysql";
  private static final String ACCOUNT = "https://example.org/compositeKey#Account";

  @Test
  void findListsTheKeyThenTheDisplayNameThenTheOtherColumnsOfTheIdentityTable() {
    final RecordStatement find = find(model(UNFILTERED_IDENTITY, POSTGRES), "Customer", null);

    assertEquals(
        "SELECT t0.id, t0.name, t0.email\nFROM shop.customers t0\nWHERE t0.id IS NOT NULL\nLIMIT 25",
        sql(find));
    assertEquals(
        List.of(
            "0 key Customer part 0",
            "1 displayName Customer customerName",
            "2 property Customer customerEmail"),
        plan(find));
    assertEquals(25, find.rowCap());
    assertFalse(find.extraRow());
  }

  @Test
  void findReadsOnlyTheIdentityTableAndAppliesItsRowFilter() {
    final RecordStatement people = find(model(FILTERED_IDENTITY, MYSQL), "Person", null);
    final RecordStatement customers = find(model(REPEATED_CONTRIBUTION, MYSQL), "Customer", null);

    assertEquals(
        "SELECT t0.`id`, t0.`name`\nFROM `shop`.`parties` t0\nWHERE t0.`id` IS NOT NULL\n"
            + "  AND t0.`kind` = 'person'\nLIMIT 25",
        sql(people));
    assertEquals(List.of("customers"), read(customers));
    assertEquals(
        List.of("0 key Customer part 0", "1 displayName Customer customerName"), plan(customers));
  }

  @Test
  void matchTextWithNoUppercaseLetterMatchesWithoutRegardToCase() {
    assertEquals(
        "SELECT t0.id, t0.name, t0.email\nFROM shop.customers t0\nWHERE t0.id IS NOT NULL\n"
            + "  AND LOWER(t0.name) LIKE '%hopper%' ESCAPE '!'\nLIMIT 25",
        sql(find(model(UNFILTERED_IDENTITY, POSTGRES), "Customer", "hopper")));
  }

  @Test
  void matchTextWithAnUppercaseLetterIsComparedAsItIsWritten() {
    assertEquals(
        "SELECT t0.id, t0.name, t0.email\nFROM shop.customers t0\nWHERE t0.id IS NOT NULL\n"
            + "  AND t0.name LIKE '%Hopper%' ESCAPE '!'\nLIMIT 25",
        sql(find(model(UNFILTERED_IDENTITY, POSTGRES), "Customer", "Hopper")));
  }

  @Test
  void emptyMatchTextMatchesEveryRecord() {
    final OntologyMappingShapeModel model = model(UNFILTERED_IDENTITY, POSTGRES);

    assertEquals(sql(find(model, "Customer", null)), sql(find(model, "Customer", "")));
  }

  @Test
  void matchTextThatIsTooLongOrHoldsAControlCharacterIsRefused() {
    final OntologyMappingShapeModel model = model(UNFILTERED_IDENTITY, POSTGRES);

    assertEquals(
        "Search text must have at most 256 characters",
        assertThrows(BadRequestException.class, () -> find(model, "Customer", "a".repeat(257)))
            .getMessage());
    assertEquals(
        "Search text must not hold a control character",
        assertThrows(BadRequestException.class, () -> find(model, "Customer", "a\nb"))
            .getMessage());
  }

  @Test
  void aClassThatBindsNoDisplayNameOnItsIdentityTableTakesNoMatchText() {
    final OntologyMappingShapeModel model = model(COLUMN_RELATION, POSTGRES);

    final ClientErrorException refused =
        assertThrows(ClientErrorException.class, () -> find(model, "Order", "ada"));

    assertEquals(409, refused.getResponse().getStatus());
    assertEquals(
        "Class https://example.org/columnRelation#Order binds no display name column on its"
            + " identity table, so it takes no match text",
        refused.getMessage());
  }

  @Test
  void openJoinsAContributingTableOnTheSubjectKeyByPosition() {
    final RecordStatement open = open(model(COMPOSITE_KEY, MYSQL), "Account", List.of("eu", 42));

    assertEquals(
        "SELECT t0.`tenant_id`, t0.`customer_id`, t0.`name`, t1.`tier`\n"
            + "FROM `shop`.`crm_customers` t0\n"
            + "LEFT JOIN `shop`.`crm_customer_profile` t1 ON t1.`tenant` = t0.`tenant_id`"
            + " AND t1.`customer` = t0.`customer_id`\n"
            + "WHERE t0.`tenant_id` = 'eu'\n  AND t0.`customer_id` = 42\nLIMIT 101",
        sql(open));
    assertEquals(
        List.of(
            "0 key Account part 0",
            "1 key Account part 1",
            "2 displayName Account accountName",
            "3 property Account accountTier"),
        plan(open));
    assertEquals(List.of("crm_customers", "crm_customer_profile"), read(open));
    assertEquals(100, open.rowCap());
    assertTrue(open.extraRow());
  }

  @Test
  void theRowFilterOfAContributingTableStaysInItsJoinSoThatARecordWithoutSuchARowStillOpens() {
    final OntologyMappingShapeModel model =
        new OntologyMappingShapeModel(
            COMPOSITE_KEY,
            POSTGRES,
            List.of(
                COMPOSITE_KEY.bindings().getFirst(),
                profile(
                    List.of("tenant", "customer"),
                    new FilterSpec("tier", OntologyRowFilterOperator.NOT_EQUALS, "none"))));

    assertEquals(
        "SELECT t0.tenant_id, t0.customer_id, t0.name, t1.tier\nFROM shop.crm_customers t0\n"
            + "LEFT JOIN shop.crm_customer_profile t1 ON t1.tenant = t0.tenant_id"
            + " AND t1.customer = t0.customer_id AND t1.tier <> 'none'\n"
            + "WHERE t0.tenant_id = 'eu'\n  AND t0.customer_id = 42\nLIMIT 101",
        sql(open(model, "Account", List.of("eu", 42))));
  }

  @Test
  void aContributingTableTheReaderMayNotViewLeavesTheStatementAndThePlan() {
    final RecordStatement open =
        open(
            model(COMPOSITE_KEY, POSTGRES).hide("crm_customer_profile"),
            "Account",
            List.of("eu", 42));

    assertEquals(
        "SELECT t0.tenant_id, t0.customer_id, t0.name\nFROM shop.crm_customers t0\n"
            + "WHERE t0.tenant_id = 'eu'\n  AND t0.customer_id = 42\nLIMIT 101",
        sql(open));
    assertEquals(
        List.of(
            "0 key Account part 0", "1 key Account part 1", "2 displayName Account accountName"),
        plan(open));
    assertEquals(List.of("crm_customers"), read(open));
  }

  @Test
  void aContributingTableThatAddsNoResultColumnIsNotJoined() {
    final RecordStatement open =
        open(model(LINK_TABLE, POSTGRES).omit("itemQuantity"), "Order", List.of(1));

    assertEquals(
        "SELECT t0.id, t0.channel\nFROM shop.orders t0\nWHERE t0.id = 1\nLIMIT 101", sql(open));
    assertEquals(List.of("0 key Order part 0", "1 property Order orderChannel"), plan(open));
    assertEquals(List.of("orders"), read(open));
  }

  @Test
  void aKeyTakesOneValueForEachColumnOfTheSubjectKey() {
    final OntologyMappingShapeModel model = model(COMPOSITE_KEY, POSTGRES);

    assertEquals(
        "The key has 2 columns but the request gives 1 value",
        assertThrows(BadRequestException.class, () -> open(model, "Account", List.of(42)))
            .getMessage());
    assertEquals(
        "The value for column customer_id does not parse as INT: a whole number is written in"
            + " ASCII digits, with a leading minus sign when negative and no leading zeros",
        assertThrows(BadRequestException.class, () -> open(model, "Account", List.of("eu", "x")))
            .getMessage());
    assertEquals(
        "The value for column tenant_id is null",
        assertThrows(
                BadRequestException.class, () -> open(model, "Account", Arrays.asList(null, 42)))
            .getMessage());
  }

  @Test
  void aValueWithAColonIsBareForAPersonAndEscapedForAReaderOfParameters() {
    final RecordStatement open =
        open(
            model(COMPOSITE_KEY, POSTGRES).hide("crm_customer_profile"),
            "Account",
            List.of("eu:west", 42));

    final FinishedStatement text = open.family().finish(open.text());

    assertEquals(
        "SELECT t0.tenant_id, t0.customer_id, t0.name\nFROM shop.crm_customers t0\n"
            + "WHERE t0.tenant_id = 'eu:west'\n  AND t0.customer_id = 42\nLIMIT 101",
        text.sql());
    assertEquals(
        "SELECT t0.tenant_id, t0.customer_id, t0.name\nFROM shop.crm_customers t0\n"
            + "WHERE t0.tenant_id = 'eu\\:west'\n  AND t0.customer_id = 42\nLIMIT 101",
        text.escapedSql());
  }

  @Test
  void aClassWithoutAnIdentityTableGivesNoStatement() {
    final OntologyMappingShapeModel unbound =
        new OntologyMappingShapeModel(
            COMPOSITE_KEY, POSTGRES, List.of(COMPOSITE_KEY.bindings().getLast()));
    final OntologyMappingShapeModel dropped =
        model(COMPOSITE_KEY, POSTGRES).delete("crm_customers");

    for (final OntologyMappingShapeModel model : List.of(unbound, dropped)) {
      final ClientErrorException refused =
          assertThrows(ClientErrorException.class, () -> find(model, "Account", null));
      assertEquals(409, refused.getResponse().getStatus());
      assertEquals("Class " + ACCOUNT + " has no identity table", refused.getMessage());
    }
  }

  @Test
  void anIdentityTableTheReaderMayNotViewIsRefusedWithoutBeingNamed() {
    final OntologyMappingShapeModel model = model(COMPOSITE_KEY, POSTGRES).hide("crm_customers");

    final AuthorizationException refused =
        assertThrows(AuthorizationException.class, () -> open(model, "Account", List.of("eu", 42)));

    assertEquals(
        "The identity table of class " + ACCOUNT + " is not visible to you", refused.getMessage());
  }

  @Test
  void aPropertyTheVersionLacksOrTheReaderMayNotViewLeavesThePlan() {
    final RecordStatement find =
        find(model(UNFILTERED_IDENTITY, POSTGRES).omit("customerName"), "Customer", null);

    assertEquals(
        "SELECT t0.id, t0.email\nFROM shop.customers t0\nWHERE t0.id IS NOT NULL\nLIMIT 25",
        sql(find));
    assertEquals(List.of("0 key Customer part 0", "1 property Customer customerEmail"), plan(find));
  }

  @Test
  void aBoundColumnThatLeftTheTableLeavesThePlanAndAKeyColumnThatLeftGivesNoStatement() {
    final OntologyMappingShapeModel model = model(UNFILTERED_IDENTITY, POSTGRES);
    model.table("customers").getColumns().removeIf(column -> column.getName().equals("email"));

    assertEquals(
        "SELECT t0.id, t0.name\nFROM shop.customers t0\nWHERE t0.id IS NOT NULL\nLIMIT 25",
        sql(find(model, "Customer", null)));

    model.table("customers").getColumns().removeIf(column -> column.getName().equals("id"));
    final ClientErrorException refused =
        assertThrows(ClientErrorException.class, () -> find(model, "Customer", null));
    assertEquals(409, refused.getResponse().getStatus());
    assertEquals(
        "Column id of warehouse.sales.shop.customers no longer exists", refused.getMessage());
  }

  @Test
  void aRowFilterThatNoLongerAppliesIsRefusedOnlyByAStatementThatReadsItsTable() {
    final OntologyMappingShapeModel model =
        new OntologyMappingShapeModel(
            COMPOSITE_KEY,
            POSTGRES,
            List.of(
                COMPOSITE_KEY.bindings().getFirst(),
                profile(
                    List.of("tenant", "customer"),
                    new FilterSpec("segment", OntologyRowFilterOperator.EQUALS, "retail"))));

    assertEquals(List.of("crm_customers"), read(find(model, "Account", null)));
    assertEquals(
        "The row filter of warehouse.sales.shop.crm_customer_profile no longer applies. A row"
            + " filter column must exist in the bound table",
        assertThrows(BadRequestException.class, () -> open(model, "Account", List.of("eu", 42)))
            .getMessage());
  }

  @Test
  void aStaleRowFilterOfAContributingTableThatAddsNoColumnChangesNothing() {
    final OntologyMappingShapeModel model =
        new OntologyMappingShapeModel(
            COMPOSITE_KEY,
            POSTGRES,
            List.of(
                COMPOSITE_KEY.bindings().getFirst(),
                profile(
                    List.of("tenant", "customer"),
                    new FilterSpec("segment", OntologyRowFilterOperator.EQUALS, "retail"))));

    final RecordStatement open = open(model.omit("accountTier"), "Account", List.of("eu", 42));

    assertEquals(
        "SELECT t0.tenant_id, t0.customer_id, t0.name\nFROM shop.crm_customers t0\n"
            + "WHERE t0.tenant_id = 'eu'\n  AND t0.customer_id = 42\nLIMIT 101",
        sql(open));
    assertEquals(List.of("crm_customers"), read(open));
  }

  @Test
  void aContributingTableWhoseKeyHasAnotherLengthGivesNoStatement() {
    final OntologyMappingShapeModel model =
        new OntologyMappingShapeModel(
            COMPOSITE_KEY,
            POSTGRES,
            List.of(COMPOSITE_KEY.bindings().getFirst(), profile(List.of("tenant"), null)));

    final ClientErrorException refused =
        assertThrows(ClientErrorException.class, () -> open(model, "Account", List.of("eu", 42)));

    assertEquals(409, refused.getResponse().getStatus());
    assertEquals(
        "The subject key of warehouse.sales.shop.crm_customer_profile has 1 columns and the key of"
            + " class "
            + ACCOUNT
            + " has 2",
        refused.getMessage());
  }

  @Test
  void aContributingTableInAnotherDatabaseGivesNoStatement() {
    final OntologyMappingShapeModel model = model(COMPOSITE_KEY, POSTGRES);
    model
        .table("crm_customer_profile")
        .setFullyQualifiedName("warehouse.marketing.shop.crm_customer_profile");

    final ClientErrorException refused =
        assertThrows(ClientErrorException.class, () -> open(model, "Account", List.of("eu", 42)));

    assertEquals(409, refused.getResponse().getStatus());
    assertEquals(
        "Table warehouse.marketing.shop.crm_customer_profile is in another database than the"
            + " identity table of class "
            + ACCOUNT,
        refused.getMessage());
  }

  @Test
  void aServiceTypeOutsideEveryEngineFamilyIsRefusedByName() {
    assertEquals(
        "SQL generation does not support Oracle",
        assertThrows(
                BadRequestException.class,
                () -> find(model(UNFILTERED_IDENTITY, "Oracle"), "Customer", null))
            .getMessage());
  }

  @Test
  void thePlanNamesEveryEngineFamilyThatWritesAStatement() {
    assertEquals(
        Arrays.stream(SqlEngineFamily.values())
            .map(family -> family.name().toLowerCase(Locale.ROOT))
            .toList(),
        Arrays.stream(OntologyStatementEngineFamily.values())
            .map(OntologyStatementEngineFamily::value)
            .toList());
  }

  private static OntologyMappingShapeModel model(final Shape shape, final String serviceType) {
    return new OntologyMappingShapeModel(shape, serviceType);
  }

  private static RecordStatement find(
      final OntologyMappingShapeModel model, final String type, final String matchText) {
    return OntologyConceptSqlGenerator.find(model.mapped(type), matchText);
  }

  private static RecordStatement open(
      final OntologyMappingShapeModel model, final String type, final List<?> key) {
    return OntologyConceptSqlGenerator.open(model.mapped(type), model.contributing(type), key);
  }

  /** The profile table of the composite key shape, bound with another key or row filter. */
  private static BindingSpec profile(final List<String> key, final FilterSpec filter) {
    return new BindingSpec(
        "Account",
        "crm_customer_profile",
        OntologyBindingRole.CONTRIBUTING,
        key,
        filter,
        List.of(new ColumnBindingSpec("accountTier", "tier", null)));
  }
}
