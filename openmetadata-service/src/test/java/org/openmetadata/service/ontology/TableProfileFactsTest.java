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
  void aRowSampleIsComparedWithTheRawRowCountEvenWhenItIsNotAWholeNumber() {
    final var small = TableProfileFacts.from(profile(rowsOf("100", "1000.5")));
    assertTrue(small.sampled());
    assertNull(small.rowCount());
    assertFalse(TableProfileFacts.from(profile(rowsOf("2000", "1000.5"))).sampled());
  }

  @Test
  void ofTwoProfilesTheLaterWinsAndATieGoesToTheLargerRowCountInEitherOrder() {
    final var older = new TableProfileFacts(99L, 10L, false);
    final var newer = new TableProfileFacts(5L, 20L, true);
    assertEquals(newer, TableProfileFacts.latest(older, newer));
    assertEquals(newer, TableProfileFacts.latest(newer, older));
    final var small = new TableProfileFacts(5L, 20L, false);
    final var large = new TableProfileFacts(50L, 20L, false);
    final var uncounted = new TableProfileFacts(null, 20L, false);
    assertEquals(large, TableProfileFacts.latest(small, large));
    assertEquals(large, TableProfileFacts.latest(large, small));
    assertEquals(small, TableProfileFacts.latest(uncounted, small));
    assertEquals(small, TableProfileFacts.latest(small, uncounted));
    final var whole = new TableProfileFacts(5L, 20L, false);
    assertEquals(newer, TableProfileFacts.latest(whole, newer));
    assertEquals(newer, TableProfileFacts.latest(newer, whole));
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

  private static String rowsOf(final String sample, final String rowCount) {
    return "{\"timestamp\":1,\"rowCount\":"
        + rowCount
        + ",\"profileSample\":"
        + sample
        + ",\"profileSampleType\":\"ROWS\"}";
  }

  private static TableProfile profile(final String json) {
    return JsonUtils.readValue(json, TableProfile.class);
  }
}
