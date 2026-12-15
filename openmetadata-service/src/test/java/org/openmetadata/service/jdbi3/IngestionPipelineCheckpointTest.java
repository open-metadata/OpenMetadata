package org.openmetadata.service.jdbi3;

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
  void omittedCountersAreZeroAndHistoricalErrorsSurvive() {
    var checkpoint =
        IngestionPipelineRepository.parseCheckpoint(JsonUtils.readTree(snapshot("{\"errors\":2}")));
    assertEquals(2L, checkpoint.getSteps().get("sampler").getErrors());
    assertEquals(0L, checkpoint.getSteps().get("sampler").getRecords());
  }

  @ParameterizedTest
  @ValueSource(strings = {"-1", "1.5", "9223372036854775808", "null", "\"1\"", "true"})
  void invalidCountersCannotGrantCompletion(String value) {
    assertThrows(
        BadRequestException.class,
        () ->
            IngestionPipelineRepository.parseCheckpoint(
                JsonUtils.readTree(snapshot("{\"records\":" + value + "}"))));
  }

  @Test
  void unknownFieldsAreRejected() {
    assertThrows(
        BadRequestException.class,
        () ->
            IngestionPipelineRepository.parseCheckpoint(
                JsonUtils.readTree(snapshot("{\"sample\":1}"))));
    assertThrows(
        BadRequestException.class,
        () ->
            IngestionPipelineRepository.parseCheckpoint(
                JsonUtils.readTree(
                    snapshot("{}")
                        .replace(
                            "\"completed\":true", "\"completed\":true,\"rawError\":\"secret\""))));
  }

  private String snapshot(String counts) {
    return "{\"runId\":\""
        + UUID.randomUUID()
        + "\",\"completed\":true,\"steps\":{\"sampler\":"
        + counts
        + "}}";
  }
}
