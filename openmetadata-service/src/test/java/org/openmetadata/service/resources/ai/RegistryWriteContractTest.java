package org.openmetadata.service.resources.ai;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import jakarta.json.Json;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.ApplicationType;
import org.openmetadata.schema.entity.ai.BiasMetrics;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.exception.BadRequestException;

class RegistryWriteContractTest {
  @Test
  void legacyScoreCanBeRetainedOrRepairedButNotReplacedWithAnotherInvalidScore() {
    final var original =
        new AIApplication()
            .withId(UUID.randomUUID())
            .withName("legacy")
            .withApplicationType(ApplicationType.Agent)
            .withBiasMetrics(new BiasMetrics().withOverallBiasScore(2.0));
    final var addMethod =
        Json.createPatchBuilder().add("/biasMetrics/evaluationMethod", "review").build();
    final var badScore =
        Json.createPatchBuilder().replace("/biasMetrics/overallBiasScore", 3).build();
    final var repair =
        Json.createPatchBuilder().replace("/biasMetrics/overallBiasScore", 1).build();
    assertDoesNotThrow(
        () ->
            RegistryWriteContract.APPLICATION.validatePatch(
                original,
                JsonUtils.applyPatch(original, addMethod, AIApplication.class),
                addMethod));
    assertThrows(
        BadRequestException.class,
        () ->
            RegistryWriteContract.APPLICATION.validatePatch(
                original, JsonUtils.applyPatch(original, badScore, AIApplication.class), badScore));
    assertDoesNotThrow(
        () ->
            RegistryWriteContract.APPLICATION.validatePatch(
                original, JsonUtils.applyPatch(original, repair, AIApplication.class), repair));
  }
}
