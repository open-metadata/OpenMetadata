package org.openmetadata.it.platform.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.it.util.ScratchDatabase;
import org.openmetadata.it.util.ScratchTables;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;
import org.openmetadata.service.migration.utils.v220.CollaborationPolicyRules;

/**
 * Seeding creates a policy only when it is missing, so the 2.2.0 step gives the policies of an
 * installed catalog the rule on commenting and suggesting that a new catalog is seeded with. The
 * step finds the policies by their seeded names, so each test runs it on copies of them in its own
 * scratch database.
 */
class CollaborationPolicyMigrationIT {
  private static final String POLICIES = "policy_entity";

  @ParameterizedTest
  @ValueSource(strings = {"DataConsumerPolicy", "DataStewardPolicy", "ApplicationBotPolicy"})
  void anUpgradedPolicyGetsTheRuleOfANewOneOnce(String policy) {
    ScratchDatabase.withDatabase(
        handle -> {
          copy(handle, policy);
          List<Rule> seeded = rules(handle, policy);
          store(handle, policy, seeded.stream().filter(isOnCollaboration().negate()).toList());
          assertEquals(seeded.size() - 1, rules(handle, policy).size());

          migrate(handle);
          migrate(handle);

          assertEquals(seeded, rules(handle, policy));
        });
  }

  @ParameterizedTest
  @ValueSource(strings = {"DataConsumerPolicy", "DataStewardPolicy", "ApplicationBotPolicy"})
  void anAdministratorsOwnRuleIsKept(String policy) {
    ScratchDatabase.withDatabase(
        handle -> {
          copy(handle, policy);
          List<Rule> commentOnly =
              rules(handle, policy).stream()
                  .map(rule -> isOnCollaboration().test(rule) ? commentsOnly(rule) : rule)
                  .toList();
          store(handle, policy, commentOnly);

          migrate(handle);

          assertEquals(commentOnly, rules(handle, policy));
        });
  }

  private static Rule commentsOnly(Rule rule) {
    return rule.withName("Comments only").withOperations(List.of(MetadataOperation.COMMENT));
  }

  private static Predicate<Rule> isOnCollaboration() {
    return rule -> rule.getOperations().contains(MetadataOperation.COLLABORATE_ALL);
  }

  private static void migrate(Handle handle) {
    CollaborationPolicyRules.migrate(handle, ScratchDatabase.dialect());
  }

  private static void copy(Handle handle, String policy) {
    ScratchTables.create(handle, POLICIES);
    ScratchTables.copyRows(handle, POLICIES, "name", List.of(policy));
  }

  private static ObjectNode read(Handle handle, String policy) {
    return (ObjectNode)
        JsonUtils.readTree(
            handle
                .createQuery("SELECT json FROM policy_entity WHERE name = :name")
                .bind("name", policy)
                .mapTo(String.class)
                .one());
  }

  private static List<Rule> rules(Handle handle, String policy) {
    return JsonUtils.readObjects(read(handle, policy).get("rules").toString(), Rule.class).stream()
        .sorted(Comparator.comparing(Rule::getName))
        .toList();
  }

  private static void store(Handle handle, String policy, List<Rule> rules) {
    ObjectNode json = read(handle, policy);
    json.set("rules", (ArrayNode) JsonUtils.valueToTree(rules));
    String value =
        ScratchDatabase.dialect() == ConnectionType.MYSQL ? ":json" : "CAST(:json AS jsonb)";
    handle
        .createUpdate("UPDATE policy_entity SET json = " + value + " WHERE name = :name")
        .bind("json", json.toString())
        .bind("name", policy)
        .execute();
  }
}
