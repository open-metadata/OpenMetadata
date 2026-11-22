package org.openmetadata.service.ontology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.schema.utils.JsonUtils;

class TableProfileFactsTest {
  @Test
  void aProfileWithoutSampleFieldsIsNotSampled() {
    final var facts = TableProfileFacts.from(profile("{\"timestamp\":42,\"rowCount\":1500.0}"));
    assertEquals(new TableProfileFacts(1500L, 42L, false), facts);
  }

  @Test
  void aPercentageBelowOneHundredIsSampledAndOneHundredIsNot() {
    assertTrue(TableProfileFacts.from(profile(percentage("10"))).sampled());
    assertTrue(TableProfileFacts.from(profile(percentage("99.5"))).sampled());
    assertFalse(TableProfileFacts.from(profile(percentage("100"))).sampled());
  }

  @Test
  void aSampleWithNoTypeIsReadAsAPercentage() {
    assertTrue(TableProfileFacts.from(profile("{\"timestamp\":1,\"profileSample\":50}")).sampled());
  }

  @Test
  void aRowSampleIsSampledOnlyWhenSmallerThanTheTable() {
    assertTrue(TableProfileFacts.from(profile(rows("100", "1000"))).sampled());
    assertFalse(TableProfileFacts.from(profile(rows("1000", "1000"))).sampled());
    assertTrue(TableProfileFacts.from(profile(rows("100", null))).sampled());
  }

  @Test
  void aMissingOrInexactRowCountIsAbsentNeverZero() {
    assertNull(TableProfileFacts.from(profile("{\"timestamp\":7}")).rowCount());
    assertNull(TableProfileFacts.from(profile("{\"timestamp\":7,\"rowCount\":12.5}")).rowCount());
    assertNull(TableProfileFacts.from(profile("{\"timestamp\":7,\"rowCount\":-3}")).rowCount());
    assertEquals(
        0L, TableProfileFacts.from(profile("{\"timestamp\":7,\"rowCount\":0}")).rowCount());
  }

  @Test
  void aProfileWithoutATimestampOrNoProfileYieldsNoFacts() {
    assertNull(TableProfileFacts.from(null));
    assertNull(TableProfileFacts.from(new TableProfile().withRowCount(9.0)));
  }

  private static String percentage(final String sample) {
    return "{\"timestamp\":1,\"rowCount\":10,\"profileSample\":"
        + sample
        + ",\"profileSampleType\":\"PERCENTAGE\"}";
  }

  private static String rows(final String sample, final String rowCount) {
    return "{\"timestamp\":1,"
        + (rowCount == null ? "" : "\"rowCount\":" + rowCount + ",")
        + "\"profileSample\":"
        + sample
        + ",\"profileSampleType\":\"ROWS\"}";
  }

  private static TableProfile profile(final String json) {
    return JsonUtils.readValue(json, TableProfile.class);
  }
}
