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

package org.openmetadata.service.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.flywaydb.core.api.configuration.ClassicConfiguration;
import org.flywaydb.core.internal.database.postgresql.PostgreSQLParser;
import org.flywaydb.core.internal.parser.Parser;
import org.flywaydb.core.internal.parser.ParsingContext;
import org.flywaydb.core.internal.resource.filesystem.FileSystemResource;
import org.flywaydb.core.internal.sqlscript.SqlStatementIterator;
import org.flywaydb.database.mysql.MySQLParser;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * Runs the shipped statement that gives {@code OrganizationPolicy-NoOwner-Rule} its list of data
 * asset types, read from the post data migration with the runner's own parser, against stored
 * policies on MySQL and PostgreSQL. A rule still reading as shipped gets the seed's resources and
 * description and nothing else changes; every other shape is left as stored; a second run changes
 * nothing. ADR:2026-12-02-only-data-assets-can-be-claimed-by-default
 */
@Testcontainers(disabledWithoutDocker = true)
class OrganizationPolicyClaimSqlMigrationTest {
  private static final String VERSION = "2.0.11";
  private static final String PASSWORD = "claim-rule-test";
  private static final String DATABASE = "claim_rule_test";
  private static final String POLICY = "OrganizationPolicy";
  private static final String COPY = "OrganizationPolicyCopy";
  private static final String CLAIM_RULE = "OrganizationPolicy-NoOwner-Rule";
  private static final String SEED = "json/data/policy/OrganizationPolicy.json";
  private static final String MYSQL_DIALECT = "mysql";
  private static final String POSTGRES_DIALECT = "postgres";
  private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

  @Container
  static final GenericContainer<?> MYSQL =
      new GenericContainer<>(DockerImageName.parse("mysql:8.4.13"))
          .withEnv("MYSQL_DATABASE", DATABASE)
          .withEnv("MYSQL_ROOT_PASSWORD", PASSWORD)
          .withExposedPorts(3306);

  @Container
  static final GenericContainer<?> POSTGRES =
      new GenericContainer<>(DockerImageName.parse("postgres:15"))
          .withEnv("POSTGRES_DB", DATABASE)
          .withEnv("POSTGRES_PASSWORD", PASSWORD)
          .withExposedPorts(5432);

  private record Shape(String description, String policyName, JsonNode rules, boolean narrowed) {
    @Override
    public String toString() {
      return description;
    }
  }

  static Stream<Arguments> shapes() {
    return Stream.of(MYSQL_DIALECT, POSTGRES_DIALECT)
        .flatMap(
            dialect -> Stream.concat(narrowed(), untouched()).map(s -> Arguments.of(dialect, s)));
  }

  private static Stream<Shape> narrowed() {
    return Stream.of(
        narrowed("seed form, seed order", rules(owner(), claim(), viewAll())),
        narrowed("API form, sorted by name", rules(claimOn("All"), owner(), viewAll())),
        narrowed("upper case", rules(owner(), claimOn("ALL"), viewAll())),
        narrowed("mixed case, rule last", rules(owner(), viewAll(), claimOn("aLL"))),
        narrowed("a deny rule between", rules(owner(), denyTables(), claim(), viewAll())),
        narrowed("another rule edited", rules(viewAllOn("table"), claim())),
        narrowed("only the claim rule", rules(claim())),
        narrowed(
            "description edited", rules(owner(), claimWith(r -> r.put("description", "Ours")))),
        narrowed("description absent", rules(owner(), claimWith(r -> r.remove("description")))),
        narrowed("an extra key on the rule", rules(claimWith(r -> r.put("note", "kept")))),
        narrowed("a stray string next to the rule", rules(owner(), claim()).add("stray")));
  }

  private static Stream<Shape> untouched() {
    return Stream.of(
        untouched(
            "another condition", claimWith(r -> r.put("condition", "noOwner() && hasDomain()"))),
        untouched("condition in other case", claimWith(r -> r.put("condition", "NoOwner()"))),
        untouched(
            "condition with a trailing space", claimWith(r -> r.put("condition", "noOwner() "))),
        untouched("condition absent", claimWith(r -> r.remove("condition"))),
        untouched("condition null", claimWith(r -> r.putNull("condition"))),
        untouched("another resource", claimWith(r -> r.set("resources", strings("all", "table")))),
        untouched("one named resource", claimWith(r -> r.set("resources", strings("table")))),
        untouched("resource with a space", claimWith(r -> r.set("resources", strings("all ")))),
        untouched("resources empty", claimWith(r -> r.set("resources", strings()))),
        untouched("resources absent", claimWith(r -> r.remove("resources"))),
        untouched("resources a string", claimWith(r -> r.put("resources", "all"))),
        untouched("resources an object", claimWith(r -> r.set("resources", JSON.objectNode()))),
        untouched(
            "another operation",
            claimWith(r -> r.set("operations", strings("EditOwners", "EditTags")))),
        untouched(
            "operation twice",
            claimWith(r -> r.set("operations", strings("EditOwners", "EditOwners")))),
        untouched("operation absent", claimWith(r -> r.remove("operations"))),
        untouched("effect deny", claimWith(r -> r.put("effect", "deny"))),
        untouched("effect in other case", claimWith(r -> r.put("effect", "Allow"))),
        untouched("effect absent", claimWith(r -> r.remove("effect"))),
        untouched("name in lower case", claimWith(r -> r.put("name", CLAIM_RULE.toLowerCase()))),
        new Shape("rule missing", POLICY, rules(owner(), viewAll()), false),
        new Shape("two rules of that name", POLICY, rules(claim(), owner(), claim()), false),
        new Shape(
            "two rules of that name, first customised",
            POLICY,
            rules(claimWith(r -> r.put("condition", "hasDomain()")), claim()),
            false),
        new Shape("rules empty", POLICY, rules(), false),
        new Shape("rules absent", POLICY, null, false),
        new Shape("rules null", POLICY, JSON.nullNode(), false),
        new Shape("rules an object", POLICY, claim(), false),
        new Shape("rules a string", POLICY, JSON.textNode("rules"), false),
        new Shape("policy name in lower case", "organizationpolicy", rules(claim()), false),
        new Shape("policy name in upper case", "ORGANIZATIONPOLICY", rules(claim()), false),
        new Shape("policy name with a trailing space", POLICY + " ", rules(claim()), false),
        new Shape("a copy of the policy", COPY, rules(owner(), claim(), viewAll()), false));
  }

  @ParameterizedTest(name = "{0}: {1}")
  @MethodSource("shapes")
  void narrowsOnlyAClaimRuleStillAsShipped(final String dialect, final Shape shape) {
    try (Handle handle = open(dialect)) {
      createPolicyTable(handle, dialect);
      final JsonNode stored = insertPolicy(handle, dialect, shape.policyName(), shape.rules());
      final String statement = migrationStatement(dialect);

      final int firstRun = handle.execute(statement);
      final JsonNode afterFirstRun = read(handle, dialect, stored);
      final int secondRun = handle.execute(statement);

      assertEquals(shape.narrowed() ? 1 : 0, firstRun, "Rows changed by the first run");
      assertEquals(shape.narrowed() ? narrowedFrom(stored) : stored, afterFirstRun);
      assertEquals(0, secondRun, "Rows changed by the second run");
      assertEquals(afterFirstRun, read(handle, dialect, stored));
    }
  }

  /** The stored document with only the claim rule's resources and description taken from the seed. */
  private static JsonNode narrowedFrom(final JsonNode stored) {
    final ObjectNode expected = stored.deepCopy();
    final JsonNode seedRule = seedClaimRule();
    for (JsonNode rule : expected.get("rules")) {
      if (CLAIM_RULE.equals(rule.path("name").asText(null))) {
        ((ObjectNode) rule).set("resources", seedRule.get("resources"));
        ((ObjectNode) rule).set("description", seedRule.get("description"));
      }
    }
    return expected;
  }

  private static JsonNode seedClaimRule() {
    try (InputStream seed =
        OrganizationPolicyClaimSqlMigrationTest.class.getClassLoader().getResourceAsStream(SEED)) {
      assertNotNull(seed, SEED + " is not on the classpath");
      for (JsonNode rule :
          JsonUtils.readTree(new String(seed.readAllBytes(), StandardCharsets.UTF_8))
              .get("rules")) {
        if (CLAIM_RULE.equals(rule.get("name").asText())) {
          return rule;
        }
      }
      throw new AssertionError(CLAIM_RULE + " is not seeded");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Shape narrowed(final String description, final ArrayNode rules) {
    return new Shape(description, POLICY, rules, true);
  }

  private static Shape untouched(final String description, final ObjectNode claimRule) {
    return new Shape(description, POLICY, rules(owner(), claimRule, viewAll()), false);
  }

  private static ArrayNode rules(final JsonNode... rules) {
    final ArrayNode array = JSON.arrayNode();
    for (JsonNode rule : rules) {
      array.add(rule);
    }
    return array;
  }

  private static ArrayNode strings(final String... values) {
    final ArrayNode array = JSON.arrayNode();
    for (String value : values) {
      array.add(value);
    }
    return array;
  }

  private static ObjectNode rule(
      final String name, final String description, final String resource, final String operation) {
    final ObjectNode rule = JSON.objectNode();
    rule.put("name", name);
    rule.put("description", description);
    rule.put("effect", "allow");
    rule.set("resources", strings(resource));
    rule.set("operations", strings(operation));
    return rule;
  }

  /** The claim rule as releases before this change seed it. */
  private static ObjectNode claim() {
    return claimOn("all");
  }

  private static ObjectNode claimOn(final String all) {
    return rule(
            CLAIM_RULE,
            "Allow any one to set the owner of an entity that has no owner set.",
            all,
            "EditOwners")
        .put("condition", "noOwner()");
  }

  private static ObjectNode claimWith(final Consumer<ObjectNode> change) {
    final ObjectNode rule = claimOn("All");
    change.accept(rule);
    return rule;
  }

  private static ObjectNode owner() {
    return rule(
            "OrganizationPolicy-Owner-Rule",
            "Allow all the operations on an entity for the owner.",
            "all",
            "All")
        .put("condition", "isOwner()");
  }

  private static ObjectNode viewAll() {
    return viewAllOn("all");
  }

  private static ObjectNode viewAllOn(final String resource) {
    return rule(
        "OrganizationPolicy-ViewAll-Rule",
        "Allow all users to discover data assets.",
        resource,
        "ViewAll");
  }

  private static ObjectNode denyTables() {
    return rule("OrganizationPolicy-DenyTables-Rule", "Deny deleting tables.", "table", "Delete")
        .put("effect", "deny");
  }

  private static Handle open(final String dialect) {
    return MYSQL_DIALECT.equals(dialect)
        ? Jdbi.create(
                "jdbc:mysql://%s:%d/%s?allowPublicKeyRetrieval=true&useSSL=false"
                    .formatted(MYSQL.getHost(), MYSQL.getMappedPort(3306), DATABASE),
                "root",
                PASSWORD)
            .open()
        : Jdbi.create(
                "jdbc:postgresql://%s:%d/%s"
                    .formatted(POSTGRES.getHost(), POSTGRES.getMappedPort(5432), DATABASE),
                "postgres",
                PASSWORD)
            .open();
  }

  private static void createPolicyTable(final Handle handle, final String dialect) {
    handle.execute("DROP TABLE IF EXISTS policy_entity");
    handle.execute(POSTGRES_DIALECT.equals(dialect) ? POSTGRES_POLICY_TABLE : MYSQL_POLICY_TABLE);
  }

  private static final String MYSQL_POLICY_TABLE =
      """
      CREATE TABLE policy_entity (
        id VARCHAR(36) GENERATED ALWAYS AS (json ->> '$.id') STORED NOT NULL,
        json JSON NOT NULL,
        fqnHash VARCHAR(768) NOT NULL,
        name VARCHAR(256) GENERATED ALWAYS AS (json ->> '$.name') NOT NULL,
        PRIMARY KEY (id),
        UNIQUE (fqnHash))
      """;

  private static final String POSTGRES_POLICY_TABLE =
      """
      CREATE TABLE policy_entity (
        id VARCHAR(36) GENERATED ALWAYS AS (json ->> 'id') STORED NOT NULL,
        json JSONB NOT NULL,
        fqnHash VARCHAR(768) NOT NULL,
        name VARCHAR(256) GENERATED ALWAYS AS (json ->> 'name') STORED NOT NULL,
        PRIMARY KEY (id),
        UNIQUE (fqnHash))
      """;

  private static JsonNode insertPolicy(
      final Handle handle, final String dialect, final String name, final JsonNode rules) {
    final ObjectNode policy = JSON.objectNode();
    policy.put("id", UUID.randomUUID().toString());
    policy.put("name", name);
    policy.put("fullyQualifiedName", name);
    policy.put("provider", "system");
    if (rules != null) {
      policy.set("rules", rules);
    }
    final String value = POSTGRES_DIALECT.equals(dialect) ? "CAST(:json AS JSONB)" : ":json";
    handle
        .createUpdate("INSERT INTO policy_entity (json, fqnHash) VALUES (" + value + ", :fqnHash)")
        .bind("json", JsonUtils.pojoToJson(policy))
        .bind("fqnHash", UUID.randomUUID().toString())
        .execute();
    return policy;
  }

  private static JsonNode read(final Handle handle, final String dialect, final JsonNode policy) {
    final String text =
        POSTGRES_DIALECT.equals(dialect) ? "CAST(json AS TEXT)" : "CAST(json AS CHAR)";
    final String json =
        handle
            .createQuery("SELECT " + text + " FROM policy_entity WHERE id = :id")
            .bind("id", policy.get("id").asText())
            .mapTo(String.class)
            .one();
    return JsonUtils.readTree(json);
  }

  /** Parsed from the shipped file with the parser and settings the 2.0 runner uses. */
  private static String migrationStatement(final String dialect) {
    final Parser parser =
        MYSQL_DIALECT.equals(dialect)
            ? new MySQLParser(new ClassicConfiguration(), new ParsingContext())
            : new PostgreSQLParser(new ClassicConfiguration(), new ParsingContext());
    final List<String> statements = new ArrayList<>();
    try (SqlStatementIterator iterator =
        parser.parse(
            new FileSystemResource(
                null, migrationFile(dialect).toString(), StandardCharsets.UTF_8, true))) {
      iterator.forEachRemaining(statement -> statements.add(statement.getSql()));
    }
    final List<String> claimRule =
        statements.stream().filter(sql -> sql.contains(CLAIM_RULE)).toList();
    assertEquals(1, claimRule.size(), "Expected one statement for " + CLAIM_RULE);
    return claimRule.get(0);
  }

  private static Path migrationFile(final String dialect) {
    Path current = Path.of("").toAbsolutePath();
    while (current != null && !Files.isDirectory(current.resolve("bootstrap/sql/migrations"))) {
      current = current.getParent();
    }
    assertNotNull(current, "Could not find the repository root");
    return current.resolve(
        "bootstrap/sql/migrations/native/%s/%s/postDataMigrationSQLScript.sql"
            .formatted(VERSION, dialect));
  }
}
