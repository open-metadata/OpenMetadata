package org.openmetadata.service.security.policyevaluator;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

class ServiceOwnerPolicyTest {
  private static final String SEED = "/json/data/policy/ServiceOwnerPolicy.json";

  @Test
  void serviceRulesCoverEveryRegisteredServiceAndPreserveSeparateGrants() throws IOException {
    final List<CompiledRule> rules = CompiledRule.enforcedRules(loadPolicy());
    final List<CompiledRule> services =
        rules.stream()
            .filter(rule -> !rule.getResources().contains(Entity.INGESTION_PIPELINE))
            .toList();
    assertThat(services)
        .extracting(Rule::getEffect)
        .containsExactlyInAnyOrder(Rule.Effect.ALLOW, Rule.Effect.DENY);
    assertThat(services)
        .allSatisfy(
            rule -> {
              assertThat(rule.getResources())
                  .containsExactlyInAnyOrderElementsOf(Entity.getServiceEntityTypes());
              final List<MetadataOperation> expected =
                  rule.getEffect() == Rule.Effect.ALLOW
                      ? List.of(
                          MetadataOperation.VIEW_ALL,
                          MetadataOperation.EDIT_ALL,
                          MetadataOperation.DELETE,
                          MetadataOperation.TRIGGER)
                      : List.of(
                          MetadataOperation.EDIT_ALL,
                          MetadataOperation.DELETE,
                          MetadataOperation.TRIGGER);
              assertThat(rule.getOperations()).containsExactlyInAnyOrderElementsOf(expected);
            });
  }

  @Test
  void pipelineCreateHasAnOwnershipGrantAndNoVetoOnSeparateGrants() throws IOException {
    final List<CompiledRule> rules = CompiledRule.enforcedRules(loadPolicy());
    assertThat(rules)
        .filteredOn(rule -> rule.appliesTo(Entity.INGESTION_PIPELINE, MetadataOperation.CREATE))
        .singleElement()
        .satisfies(
            rule -> {
              assertThat(rule.getEffect()).isEqualTo(Rule.Effect.ALLOW);
              assertThat(rule.getCondition()).isNotBlank();
            });
  }

  private static Policy loadPolicy() throws IOException {
    final Policy policy;
    try (final InputStream input = ServiceOwnerPolicyTest.class.getResourceAsStream(SEED)) {
      assertThat(input).as(SEED).isNotNull();
      policy =
          JsonUtils.readValue(
              new String(input.readAllBytes(), StandardCharsets.UTF_8), Policy.class);
    }
    return policy;
  }
}
