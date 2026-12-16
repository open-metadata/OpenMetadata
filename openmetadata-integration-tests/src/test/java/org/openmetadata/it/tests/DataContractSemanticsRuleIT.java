package org.openmetadata.it.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.openmetadata.it.bootstrap.SharedEntities;
import org.openmetadata.it.factories.DatabaseSchemaTestFactory;
import org.openmetadata.it.factories.TableTestFactory;
import org.openmetadata.it.util.SdkClients;
import org.openmetadata.it.util.TestNamespace;
import org.openmetadata.it.util.TestNamespaceExtension;
import org.openmetadata.schema.api.data.CreateDataContract;
import org.openmetadata.schema.api.domains.CreateDataProduct;
import org.openmetadata.schema.api.domains.CreateDomain;
import org.openmetadata.schema.entity.data.DataContract;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.entity.datacontract.SchemaValidation;
import org.openmetadata.schema.entity.datacontract.SemanticsValidation;
import org.openmetadata.schema.entity.domains.DataProduct;
import org.openmetadata.schema.entity.domains.Domain;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.SemanticsRule;
import org.openmetadata.sdk.client.OpenMetadataClient;
import org.openmetadata.service.Entity;

/**
 * Runs the semantic rules the contract editor builds against a real table. Each rule is the exact
 * JSON Logic the editor sends for a field, operator and value (asserted by the browser tests in
 * openmetadata-ui/src/main/resources/ui/src/test/browser/data-contracts/), and each test checks
 * that a run passes it for one state of the table and fails it for another, or the other way
 * round. These are the server halves of playwright/e2e/Pages/DataContractsSemanticRules.spec.ts
 * and of the semantics checks in DataContracts.spec.ts.
 */
@ExtendWith(TestNamespaceExtension.class)
@Execution(ExecutionMode.CONCURRENT)
class DataContractSemanticsRuleIT {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String FQN = "{\"var\":\"fullyQualifiedName\"}";
  private static final String DESCRIBED = "A table with a description";
  private static final long DAY = 86_400_000L;

  // ---------------------------------------------------------------- Owners

  @Test
  void ownerIs(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Table table = table(ns, null);
    setOwners(table, shared.TEAM1.getId(), Entity.TEAM);
    DataContract contract = contract(ns, table, has("owners", is(fqn(shared.TEAM1))));
    assertPasses(contract, true);

    setOwners(table, shared.TEAM2.getId(), Entity.TEAM);
    assertPasses(contract, false);
  }

  @Test
  void ownerIsNot(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Table table = table(ns, null);
    setOwners(table, shared.USER2.getId(), Entity.USER);
    DataContract contract = contract(ns, table, hasNo("owners", is(fqn(shared.USER1))));
    assertPasses(contract, true);

    setOwners(table, shared.USER1.getId(), Entity.USER);
    assertPasses(contract, false);
  }

  @Test
  void ownerAnyIn(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Table table = table(ns, null);
    setOwners(table, shared.USER2.getId(), Entity.USER);
    DataContract contract = contract(ns, table, has("owners", in(fqn(shared.USER1))));
    assertPasses(contract, false);

    setOwners(table, shared.USER1.getId(), Entity.USER);
    assertPasses(contract, true);
  }

  @Test
  void ownerNotIn(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Table table = table(ns, null);
    setOwners(table, shared.USER2.getId(), Entity.USER);
    DataContract contract = contract(ns, table, hasNo("owners", in(fqn(shared.USER1))));
    assertPasses(contract, true);

    setOwners(table, shared.USER1.getId(), Entity.USER);
    assertPasses(contract, false);
  }

  @Test
  void ownerIsSet(TestNamespace ns) {
    Table table = table(ns, null);
    DataContract contract = contract(ns, table, has("owners", IS_SET));
    assertPasses(contract, false);

    setOwners(table, SharedEntities.get().USER2.getId(), Entity.USER);
    assertPasses(contract, true);
  }

  @Test
  void ownerIsNotSet(TestNamespace ns) {
    Table table = table(ns, null);
    DataContract contract = contract(ns, table, hasNo("owners", IS_SET));
    assertPasses(contract, true);

    setOwners(table, SharedEntities.get().USER2.getId(), Entity.USER);
    assertPasses(contract, false);
  }

  // ----------------------------------------------------------- Description

  @Test
  void descriptionContains(TestNamespace ns) {
    Table table = table(ns, DESCRIBED);
    DataContract contract =
        contract(ns, table, and("{\"in\":[\"description\",{\"var\":\"description\"}]}"));
    assertPasses(contract, true);

    patch(table, "replace", "/description", text("New Contract Rules Setting"));
    assertPasses(contract, false);
  }

  @Test
  void descriptionNotContains(TestNamespace ns) {
    Table table = table(ns, DESCRIBED);
    DataContract contract =
        contract(ns, table, and("{\"!\":{\"in\":[\"description\",{\"var\":\"description\"}]}}"));
    assertPasses(contract, false);

    patch(table, "replace", "/description", text("New Contract Rules Setting"));
    assertPasses(contract, true);
  }

  @Test
  void descriptionIsSet(TestNamespace ns) {
    Table table = table(ns, DESCRIBED);
    DataContract contract = contract(ns, table, and("{\"!=\":[{\"var\":\"description\"},null]}"));
    assertPasses(contract, true);

    patch(table, "remove", "/description", null);
    assertPasses(contract, false);
  }

  @Test
  void descriptionIsNotSet(TestNamespace ns) {
    Table table = table(ns, DESCRIBED);
    DataContract contract = contract(ns, table, and("{\"==\":[{\"var\":\"description\"},null]}"));
    assertPasses(contract, false);

    patch(table, "remove", "/description", null);
    assertPasses(contract, true);
  }

  // --------------------------------------------------------------- Domains

  @Test
  void domainIs(TestNamespace ns) {
    Domain d1 = domain(ns, "d1");
    Domain d2 = domain(ns, "d2");
    Table table = table(ns, null);
    setDomain(table, d1);
    DataContract contract = contract(ns, table, has("domains", is(d1.getFullyQualifiedName())));
    assertPasses(contract, true);

    setDomain(table, d2);
    assertPasses(contract, false);
  }

  @Test
  void domainIsNot(TestNamespace ns) {
    Domain d1 = domain(ns, "d1");
    Domain d2 = domain(ns, "d2");
    Table table = table(ns, null);
    setDomain(table, d1);
    DataContract contract = contract(ns, table, hasNo("domains", is(d2.getFullyQualifiedName())));
    assertPasses(contract, true);

    setDomain(table, d2);
    assertPasses(contract, false);
  }

  @Test
  void domainAnyIn(TestNamespace ns) {
    Domain d1 = domain(ns, "d1");
    Domain d2 = domain(ns, "d2");
    Table table = table(ns, null);
    setDomain(table, d1);
    DataContract contract = contract(ns, table, has("domains", in(d1.getFullyQualifiedName())));
    assertPasses(contract, true);

    setDomain(table, d2);
    assertPasses(contract, false);
  }

  @Test
  void domainNotIn(TestNamespace ns) {
    Domain d1 = domain(ns, "d1");
    Domain d2 = domain(ns, "d2");
    Table table = table(ns, null);
    setDomain(table, d2);
    DataContract contract = contract(ns, table, hasNo("domains", in(d1.getFullyQualifiedName())));
    assertPasses(contract, true);

    setDomain(table, d1);
    assertPasses(contract, false);
  }

  @Test
  void domainIsSet(TestNamespace ns) {
    Domain d1 = domain(ns, "d1");
    Table table = table(ns, null);
    setDomain(table, d1);
    DataContract contract = contract(ns, table, has("domains", IS_SET));
    assertPasses(contract, true);

    patch(table, "replace", "/domains", MAPPER.createArrayNode());
    assertPasses(contract, false);
  }

  @Test
  void domainIsNotSet(TestNamespace ns) {
    Domain d1 = domain(ns, "d1");
    Table table = table(ns, null);
    DataContract contract = contract(ns, table, hasNo("domains", IS_SET));
    assertPasses(contract, true);

    setDomain(table, d1);
    assertPasses(contract, false);
  }

  // --------------------------------------------------------------- Version

  @Test
  void versionIs(TestNamespace ns) {
    Table table = table(ns, null);
    DataContract contract = contract(ns, table, version("==", 99.9));
    assertPasses(contract, false);

    setRule(contract, version("==", current(table).getVersion()));
    assertPasses(contract, true);
  }

  @Test
  void versionIsNot(TestNamespace ns) {
    Table table = table(ns, null);
    DataContract contract = contract(ns, table, version("!=", 99.9));
    assertPasses(contract, true);

    setRule(contract, version("!=", current(table).getVersion()));
    assertPasses(contract, false);
  }

  @Test
  void versionLessThan(TestNamespace ns) {
    DataContract contract = contract(ns, table(ns, null), version("<", 99.9));
    assertPasses(contract, true);

    setRule(contract, version("<", 0.01));
    assertPasses(contract, false);
  }

  @Test
  void versionGreaterThan(TestNamespace ns) {
    DataContract contract = contract(ns, table(ns, null), version(">", 99.9));
    assertPasses(contract, false);

    setRule(contract, version(">", 0.01));
    assertPasses(contract, true);
  }

  @Test
  void versionLessThanOrEqual(TestNamespace ns) {
    DataContract contract = contract(ns, table(ns, null), version("<=", 99.9));
    assertPasses(contract, true);

    setRule(contract, version("<=", 0.01));
    assertPasses(contract, false);
  }

  @Test
  void versionGreaterThanOrEqual(TestNamespace ns) {
    DataContract contract = contract(ns, table(ns, null), version(">=", 99.9));
    assertPasses(contract, false);

    setRule(contract, version(">=", 0.01));
    assertPasses(contract, true);
  }

  // ---------------------------------------------------------- Data products

  @Test
  void dataProductIs(TestNamespace ns) {
    ProductSetup setup = products(ns);
    setDataProduct(setup.table, setup.dp1);
    DataContract contract = contract(ns, setup.table, has("dataProducts", is(fqn(setup.dp1))));
    assertPasses(contract, true);

    setDataProduct(setup.table, setup.dp2);
    assertPasses(contract, false);
  }

  @Test
  void dataProductIsNot(TestNamespace ns) {
    ProductSetup setup = products(ns);
    setDataProduct(setup.table, setup.dp2);
    DataContract contract = contract(ns, setup.table, hasNo("dataProducts", is(fqn(setup.dp1))));
    assertPasses(contract, true);

    setDataProduct(setup.table, setup.dp1);
    assertPasses(contract, false);
  }

  @Test
  void dataProductAnyIn(TestNamespace ns) {
    ProductSetup setup = products(ns);
    setDataProduct(setup.table, setup.dp2);
    DataContract contract = contract(ns, setup.table, has("dataProducts", in(fqn(setup.dp1))));
    assertPasses(contract, false);

    setDataProduct(setup.table, setup.dp1);
    assertPasses(contract, true);
  }

  @Test
  void dataProductNotIn(TestNamespace ns) {
    ProductSetup setup = products(ns);
    setDataProduct(setup.table, setup.dp2);
    DataContract contract = contract(ns, setup.table, hasNo("dataProducts", in(fqn(setup.dp1))));
    assertPasses(contract, true);

    setDataProduct(setup.table, setup.dp1);
    assertPasses(contract, false);
  }

  @Test
  void dataProductIsSet(TestNamespace ns) {
    ProductSetup setup = products(ns);
    setDataProduct(setup.table, setup.dp1);
    DataContract contract = contract(ns, setup.table, has("dataProducts", IS_SET));
    assertPasses(contract, true);

    patch(setup.table, "replace", "/dataProducts", MAPPER.createArrayNode());
    assertPasses(contract, false);
  }

  @Test
  void dataProductIsNotSet(TestNamespace ns) {
    ProductSetup setup = products(ns);
    DataContract contract = contract(ns, setup.table, hasNo("dataProducts", IS_SET));
    assertPasses(contract, true);

    setDataProduct(setup.table, setup.dp1);
    assertPasses(contract, false);
  }

  // ---------------------------------------------------------- Display name

  @Test
  void displayNameIs(TestNamespace ns) {
    Table table = displayed(ns);
    DataContract contract = contract(ns, table, and(displayName("==", "\"Orders Daily\"")));
    assertPasses(contract, true);

    renameDisplay(table);
    assertPasses(contract, false);
  }

  @Test
  void displayNameIsNot(TestNamespace ns) {
    Table table = displayed(ns);
    DataContract contract = contract(ns, table, and(displayName("!=", "\"Orders Daily\"")));
    assertPasses(contract, false);

    renameDisplay(table);
    assertPasses(contract, true);
  }

  @Test
  void displayNameAnyIn(TestNamespace ns) {
    Table table = displayed(ns);
    DataContract contract = contract(ns, table, and(displayName("in", "[\"Orders Daily\"]")));
    assertPasses(contract, true);

    renameDisplay(table);
    assertPasses(contract, false);
  }

  @Test
  void displayNameNotIn(TestNamespace ns) {
    Table table = displayed(ns);
    DataContract contract =
        contract(ns, table, and("{\"!\":" + displayName("in", "[\"Orders Daily\"]") + "}"));
    assertPasses(contract, false);

    renameDisplay(table);
    assertPasses(contract, true);
  }

  @Test
  void displayNameIsSet(TestNamespace ns) {
    Table table = displayed(ns);
    DataContract contract = contract(ns, table, and(displayName("!=", "null")));
    assertPasses(contract, true);

    patch(table, "remove", "/displayName", null);
    assertPasses(contract, false);
  }

  @Test
  void displayNameIsNotSet(TestNamespace ns) {
    Table table = displayed(ns);
    DataContract contract = contract(ns, table, and(displayName("==", "null")));
    assertPasses(contract, false);

    patch(table, "remove", "/displayName", null);
    assertPasses(contract, true);
  }

  // ------------------------------------------------------------ Updated on

  @Test
  void updatedOnBetween(TestNamespace ns) {
    Table table = table(ns, null);
    Days days = days(table);
    DataContract contract = contract(ns, table, between(days.past, days.rangeEnd));
    assertPasses(contract, true);

    setRule(contract, between(days.future, days.rangeEnd));
    assertPasses(contract, false);
  }

  @Test
  void updatedOnNotBetween(TestNamespace ns) {
    Table table = table(ns, null);
    Days days = days(table);
    DataContract contract =
        contract(ns, table, and("{\"!\":" + range(days.past, days.rangeEnd) + "}"));
    assertPasses(contract, false);

    setRule(contract, and("{\"!\":" + range(days.future, days.rangeEnd) + "}"));
    assertPasses(contract, true);
  }

  @Test
  void updatedOnLessThan(TestNamespace ns) {
    Table table = table(ns, null);
    Days days = days(table);
    DataContract contract = contract(ns, table, updatedAt("<", days.past));
    assertPasses(contract, false);

    setRule(contract, updatedAt("<", days.future));
    assertPasses(contract, true);
  }

  @Test
  void updatedOnGreaterThan(TestNamespace ns) {
    Table table = table(ns, null);
    Days days = days(table);
    DataContract contract = contract(ns, table, updatedAt(">", days.past));
    assertPasses(contract, true);

    setRule(contract, updatedAt(">", days.future));
    assertPasses(contract, false);
  }

  @Test
  void updatedOnLessThanOrEqual(TestNamespace ns) {
    Table table = table(ns, null);
    Days days = days(table);
    DataContract contract = contract(ns, table, updatedAt("<=", days.future));
    assertPasses(contract, true);

    setRule(contract, updatedAt("<=", days.past));
    assertPasses(contract, false);
  }

  @Test
  void updatedOnGreaterThanOrEqual(TestNamespace ns) {
    Table table = table(ns, null);
    Days days = days(table);
    DataContract contract = contract(ns, table, updatedAt(">=", days.past));
    assertPasses(contract, true);

    setRule(contract, updatedAt(">=", days.future));
    assertPasses(contract, false);
  }

  // ----------------------------------------------- Tier, tags and glossary

  @Test
  void tierTagAndGlossaryTermContains(TestNamespace ns) {
    Table table = table(ns, null);
    DataContract contract = contract(ns, table, classifiedRule(false));
    assertPasses(contract, false);

    classify(table);
    assertPasses(contract, true);
  }

  @Test
  void tierTagAndGlossaryTermNotContains(TestNamespace ns) {
    Table table = table(ns, null);
    DataContract contract = contract(ns, table, classifiedRule(true));
    assertPasses(contract, true);

    classify(table);
    assertPasses(contract, false);
  }

  // ------------------------------------------------- Classification and Glossary

  @Test
  void classificationAnyIn(TestNamespace ns) {
    Table table = table(ns, null);
    DataContract contract = contract(ns, table, and(fromSharedPii()));
    assertPasses(contract, false);

    setTags(table, tier1Label(), MAPPER.valueToTree(SharedEntities.get().GLOSSARY1_TERM1_LABEL));
    assertPasses(contract, false);

    setTags(table, tier1Label(), MAPPER.valueToTree(SharedEntities.get().PERSONAL_DATA_TAG_LABEL));
    assertPasses(contract, true);
  }

  @Test
  void classificationNotIn(TestNamespace ns) {
    Table table = table(ns, null);
    DataContract contract = contract(ns, table, and("{\"!\":%s}".formatted(fromSharedPii())));
    assertPasses(contract, true);

    setTags(table, tier1Label());
    assertPasses(contract, true);

    setTags(table, MAPPER.valueToTree(SharedEntities.get().PII_SENSITIVE_TAG_LABEL));
    assertPasses(contract, false);
  }

  @Test
  void glossaryAnyIn(TestNamespace ns) {
    Table table = table(ns, null);
    DataContract contract = contract(ns, table, and(fromSharedGlossary()));
    assertPasses(contract, false);

    setTags(table, MAPPER.valueToTree(SharedEntities.get().PERSONAL_DATA_TAG_LABEL));
    assertPasses(contract, false);

    setTags(table, MAPPER.valueToTree(SharedEntities.get().GLOSSARY1_TERM1_LABEL));
    assertPasses(contract, true);
  }

  // ------------------------------------------------- The editor's lifecycle

  /** The first semantic of `Create Data Contract and validate`: owned by a user, and described. */
  @Test
  void ownersIsAndDescriptionIsSetFollowTheAsset(TestNamespace ns) {
    SharedEntities shared = SharedEntities.get();
    Table table = table(ns, DESCRIBED);
    String rule =
        "{\"and\":[{\"some\":[{\"var\":\"owners\"},"
            + is(fqn(shared.USER1))
            + "]},{\"!=\":[{\"var\":\"description\"},null]}]}";
    DataContract contract = contract(ns, table, rule);
    assertPasses(contract, false);

    setOwners(table, shared.USER1.getId(), Entity.USER);
    assertPasses(contract, true);
  }

  /** `Operation on Old Schema Columns Contract`: a renamed column fails the contract. */
  @Test
  void schemaFailsForRenamedColumnsUntilTheContractFollowsThem(TestNamespace ns) {
    Table table = table(ns, null);
    DataContract contract =
        client()
            .dataContracts()
            .create(
                new CreateDataContract()
                    .withName(ns.prefix("schema"))
                    .withEntity(table.getEntityReference())
                    .withSchema(table.getColumns()));
    assertEquals(0, schema(contract).getFailed());

    List<String> before = table.getColumns().stream().map(Column::getName).toList();
    for (int i = 0; i < before.size(); i++) {
      patch(table, "replace", "/columns/" + i + "/name", text("new_column_" + i));
    }
    SchemaValidation failed = schema(contract);
    assertEquals(before.size(), failed.getFailed());
    assertEquals(before, failed.getFailedFields());

    ArrayNode renamed = MAPPER.valueToTree(current(table).getColumns());
    patch(contract, "replace", "/schema", renamed);
    assertEquals(0, schema(contract).getFailed());
  }

  // ------------------------------------------------------------- Helpers

  private static final String IS_SET = "{\"!=\":[" + FQN + ",null]}";

  private static String is(String fqn) {
    return "{\"==\":[" + FQN + ",\"" + fqn + "\"]}";
  }

  private static String in(String fqn) {
    return "{\"in\":[" + FQN + ",[\"" + fqn + "\"]]}";
  }

  /** `{"and":[{"some":[{"var":field}, condition]}]}`, as the editor writes Is/Any in/Is Set. */
  private static String has(String field, String condition) {
    return and(some(field, condition));
  }

  /** The negation the editor writes for Is Not, Not in and Is Not Set. */
  private static String hasNo(String field, String condition) {
    return and("{\"!\":" + some(field, condition) + "}");
  }

  private static String some(String field, String condition) {
    return "{\"some\":[{\"var\":\"" + field + "\"}," + condition + "]}";
  }

  private static String and(String clause) {
    return "{\"and\":[" + clause + "]}";
  }

  private static String version(String operator, double value) {
    return and("{\"" + operator + "\":[{\"var\":\"version\"}," + value + "]}");
  }

  private static String displayName(String operator, String value) {
    return "{\"" + operator + "\":[{\"var\":\"displayName\"}," + value + "]}";
  }

  private static String updatedAt(String operator, long day) {
    return and("{\"" + operator + "\":[{\"var\":\"updatedAt\"}," + day + "]}");
  }

  private static String range(long from, long to) {
    return "{\"<=\":[" + from + ",{\"var\":\"updatedAt\"}," + to + "]}";
  }

  private static String between(long from, long to) {
    return and(range(from, to));
  }

  /** Tier, tag and glossary term rules joined, each negated for Not Contains. */
  private static String classifiedRule(boolean negated) {
    SharedEntities shared = SharedEntities.get();
    List<String> clauses =
        List.of(
                "Tier.Tier1",
                shared.PERSONAL_DATA_TAG.getFullyQualifiedName(),
                shared.GLOSSARY1_TERM1.getFullyQualifiedName())
            .stream()
            .map(fqn -> some("tags", "{\"contains\":[{\"var\":\"tagFQN\"},[\"" + fqn + "\"]]}"))
            .map(clause -> negated ? "{\"!\":" + clause + "}" : clause)
            .toList();
    return "{\"and\":[" + String.join(",", clauses) + "]}";
  }

  /** What the editor saves for "Classification Any in" the shared PII classification. */
  private static String fromSharedPii() {
    return fromParent(
        "Classification", SharedEntities.get().PII_CLASSIFICATION.getFullyQualifiedName());
  }

  /** What the editor saves for "Glossary Any in" the shared glossary. */
  private static String fromSharedGlossary() {
    return fromParent("Glossary", SharedEntities.get().GLOSSARY1.getFullyQualifiedName());
  }

  /** Plain JSON Logic: some tag label of `source` whose FQN starts with `parent.`. */
  private static String fromParent(String source, String parentFqn) {
    String prefix = "%s.".formatted(parentFqn);
    return """
        {"some":[{"var":"tags"},{"and":[{"==":[{"var":"source"},"%s"]},\
        {"or":[{"==":[{"substr":[{"var":"tagFQN"},0,%d]},%s]}]}]}]}"""
        .formatted(source, prefix.length(), MAPPER.getNodeFactory().textNode(prefix));
  }

  private static JsonNode tier1Label() {
    return MAPPER
        .createObjectNode()
        .put("tagFQN", "Tier.Tier1")
        .put("source", "Classification")
        .put("labelType", "Manual")
        .put("state", "Confirmed");
  }

  private static void setTags(Table table, JsonNode... labels) {
    ArrayNode tags = MAPPER.createArrayNode();
    for (JsonNode label : labels) {
      tags.add(label);
    }
    patch(table, "add", "/tags", tags);
  }

  private static void classify(Table table) {
    SharedEntities shared = SharedEntities.get();
    ArrayNode tags = MAPPER.createArrayNode();
    tags.addObject()
        .put("tagFQN", "Tier.Tier1")
        .put("source", "Classification")
        .put("labelType", "Manual")
        .put("state", "Confirmed");
    tags.add(MAPPER.valueToTree(shared.PERSONAL_DATA_TAG_LABEL));
    tags.add(MAPPER.valueToTree(shared.GLOSSARY1_TERM1_LABEL));
    patch(table, "add", "/tags", tags);
  }

  /** The UTC days the editor's date input sends, two days either side of the table's update. */
  private record Days(long past, long future, long rangeEnd) {}

  private static Days days(Table table) {
    long day =
        Instant.ofEpochMilli(table.getUpdatedAt())
            .atZone(ZoneOffset.UTC)
            .truncatedTo(ChronoUnit.DAYS)
            .toInstant()
            .toEpochMilli();
    return new Days(day - 2 * DAY, day + 2 * DAY, day + 5 * DAY);
  }

  private record ProductSetup(Table table, DataProduct dp1, DataProduct dp2) {}

  /** A table in a domain with two data products of that domain to choose from. */
  private static ProductSetup products(TestNamespace ns) {
    Domain domain = domain(ns, "dpd");
    Table table = table(ns, null);
    setDomain(table, domain);
    return new ProductSetup(table, dataProduct(ns, "dp1", domain), dataProduct(ns, "dp2", domain));
  }

  private static Table displayed(TestNamespace ns) {
    Table table = table(ns, null);
    patch(table, "add", "/displayName", text("Orders Daily"));
    return table;
  }

  private static void renameDisplay(Table table) {
    patch(table, "replace", "/displayName", text("new displayName updated"));
  }

  private static Table table(TestNamespace ns, String description) {
    String schema = DatabaseSchemaTestFactory.createSimple(ns).getFullyQualifiedName();
    return description == null
        ? TableTestFactory.createSimple(ns, schema)
        : TableTestFactory.createWithDescription(ns, schema, description);
  }

  private static Table current(Table table) {
    return client().tables().get(table.getId().toString());
  }

  private static Domain domain(TestNamespace ns, String name) {
    return ns.trackRoot(
        Entity.DOMAIN,
        client()
            .domains()
            .create(
                new CreateDomain()
                    .withName(ns.prefix(name))
                    .withDescription("Contract semantics")
                    .withDomainType(CreateDomain.DomainType.AGGREGATE)));
  }

  private static DataProduct dataProduct(TestNamespace ns, String name, Domain domain) {
    return client()
        .dataProducts()
        .create(
            new CreateDataProduct()
                .withName(ns.prefix(name))
                .withDescription("Contract semantics")
                .withDomains(List.of(domain.getFullyQualifiedName())));
  }

  private static String fqn(org.openmetadata.schema.EntityInterface entity) {
    return entity.getFullyQualifiedName();
  }

  private static DataContract contract(TestNamespace ns, Table table, String rule) {
    return client()
        .dataContracts()
        .create(
            new CreateDataContract()
                .withName(ns.prefix("contract"))
                .withEntity(table.getEntityReference())
                .withSemantics(
                    List.of(
                        new SemanticsRule()
                            .withName("rule")
                            .withDescription("What the table must hold")
                            .withEnabled(true)
                            .withRule(rule))));
  }

  private static void setRule(DataContract contract, String rule) {
    patch(contract, "replace", "/semantics/0/rule", text(rule));
  }

  /** Runs the contract and asserts its one semantic passed, or failed. */
  private static void assertPasses(DataContract contract, boolean passes) {
    SemanticsValidation semantics =
        client().dataContracts().validate(contract.getId()).getSemanticsValidation();
    assertEquals(passes ? 1 : 0, semantics.getPassed(), "passed");
    assertEquals(passes ? 0 : 1, semantics.getFailed(), "failed");
  }

  private static SchemaValidation schema(DataContract contract) {
    return client().dataContracts().validate(contract.getId()).getSchemaValidation();
  }

  private static void setOwners(Table table, java.util.UUID id, String type) {
    ArrayNode owners = MAPPER.createArrayNode();
    owners.addObject().put("id", id.toString()).put("type", type);
    patch(table, "add", "/owners", owners);
  }

  private static void setDomain(Table table, Domain domain) {
    ArrayNode domains = MAPPER.createArrayNode();
    domains.addObject().put("id", domain.getId().toString()).put("type", Entity.DOMAIN);
    patch(table, "add", "/domains", domains);
  }

  private static void setDataProduct(Table table, DataProduct product) {
    ArrayNode products = MAPPER.createArrayNode();
    products.addObject().put("id", product.getId().toString()).put("type", Entity.DATA_PRODUCT);
    patch(table, "add", "/dataProducts", products);
  }

  private static JsonNode text(String value) {
    return MAPPER.getNodeFactory().textNode(value);
  }

  private static void patch(Table table, String op, String path, JsonNode value) {
    client().tables().patch(table.getId(), operation(op, path, value));
  }

  private static void patch(DataContract contract, String op, String path, JsonNode value) {
    client().dataContracts().patch(contract.getId(), operation(op, path, value));
  }

  private static JsonNode operation(String op, String path, JsonNode value) {
    ArrayNode patch = MAPPER.createArrayNode();
    var operation = patch.addObject().put("op", op).put("path", path);
    if (value != null) {
      operation.set("value", value);
    }
    return patch;
  }

  private static OpenMetadataClient client() {
    return SdkClients.adminClient();
  }
}
