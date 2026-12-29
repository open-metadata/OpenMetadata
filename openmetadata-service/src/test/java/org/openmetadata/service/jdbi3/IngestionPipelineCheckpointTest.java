package org.openmetadata.service.jdbi3;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.exception.BadRequestException;

class IngestionPipelineCheckpointTest {
  @Test
  void ordinarySuccessNeedsOnlyRunAndEmptyWarnings() {
    assertDoesNotThrow(
        () -> IngestionPipelineRepository.parseCheckpoint(JsonUtils.readTree(snapshot("{}"))));
  }

  @Test
  void completedTablePreservesWarningCounts() {
    var checkpoint =
        IngestionPipelineRepository.parseCheckpoint(
            JsonUtils.readTree(snapshot("{\"sampler\":2}")));
    assertEquals(
        2L,
        JsonUtils.readTree(JsonUtils.pojoToJson(checkpoint))
            .get("warnings")
            .get("sampler")
            .longValue());
  }

  @ParameterizedTest
  @ValueSource(strings = {"-1", "1.5", "9223372036854775808", "null", "\"1\"", "true"})
  void invalidWarningCountsAreRejected(String value) {
    assertThrows(
        BadRequestException.class,
        () ->
            IngestionPipelineRepository.parseCheckpoint(
                JsonUtils.readTree(snapshot("{\"sampler\":" + value + "}"))));
  }

  @Test
  void unknownFieldsAreRejected() {
    assertThrows(
        BadRequestException.class,
        () ->
            IngestionPipelineRepository.parseCheckpoint(
                JsonUtils.readTree(snapshot("{}").replace("\"warnings\"", "\"rawError\""))));
    assertThrows(
        BadRequestException.class,
        () ->
            IngestionPipelineRepository.parseCheckpoint(
                JsonUtils.readTree(
                    snapshot("{}").replace("\"warnings\"", "\"completed\":true,\"warnings\""))));
  }

  @Test
  void missingWarningsAreRejected() {
    assertThrows(
        BadRequestException.class,
        () ->
            IngestionPipelineRepository.parseCheckpoint(
                JsonUtils.readTree("{\"runId\":\"" + UUID.randomUUID() + "\"}")));
  }

  private String snapshot(String warnings) {
    return "{\"runId\":\"" + UUID.randomUUID() + "\",\"warnings\":" + warnings + "}";
  }
}
