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

package org.openmetadata.service.datacontract.odcs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.RefreshFrequency;

/**
 * Pins the null-safety of {@link ODCSFreshness#describe} and {@link
 * ODCSFreshness#isSameFrequency}: a {@link RefreshFrequency} with a null unit is a valid state
 * produced by {@link ODCSSlaMapper} when an ODCS SLA freshness property omits its optional unit.
 */
class ODCSFreshnessTest {

  @Test
  void describeFormatsIntervalAndUnitWhenTheUnitIsPresent() {
    assertEquals(
        "6 hour(s)",
        ODCSFreshness.describe(
            new RefreshFrequency().withInterval(6).withUnit(RefreshFrequency.Unit.HOUR)));
    assertEquals(
        "1 day(s)",
        ODCSFreshness.describe(
            new RefreshFrequency().withInterval(1).withUnit(RefreshFrequency.Unit.DAY)));
  }

  @Test
  void describeOmitsTheUnitWhenItIsNullInsteadOfCrashing() {
    assertEquals(
        "6", ODCSFreshness.describe(new RefreshFrequency().withInterval(6).withUnit(null)));
    assertEquals(
        "1", ODCSFreshness.describe(new RefreshFrequency().withInterval(1).withUnit(null)));
  }

  @Test
  void isSameFrequencyReturnsTrueForEqualIntervalAndUnit() {
    assertTrue(
        ODCSFreshness.isSameFrequency(
            new RefreshFrequency().withInterval(6).withUnit(RefreshFrequency.Unit.HOUR),
            new RefreshFrequency().withInterval(6).withUnit(RefreshFrequency.Unit.HOUR)));
  }

  @Test
  void isSameFrequencyReturnsFalseForDifferentIntervals() {
    assertFalse(
        ODCSFreshness.isSameFrequency(
            new RefreshFrequency().withInterval(6).withUnit(RefreshFrequency.Unit.HOUR),
            new RefreshFrequency().withInterval(1).withUnit(RefreshFrequency.Unit.HOUR)));
  }

  @Test
  void isSameFrequencyReturnsFalseForDifferentUnits() {
    assertFalse(
        ODCSFreshness.isSameFrequency(
            new RefreshFrequency().withInterval(6).withUnit(RefreshFrequency.Unit.HOUR),
            new RefreshFrequency().withInterval(6).withUnit(RefreshFrequency.Unit.DAY)));
  }

  @Test
  void isSameFrequencyIsFalseForNullUnitVersusNonNullUnit() {
    assertFalse(
        ODCSFreshness.isSameFrequency(
            new RefreshFrequency().withInterval(6).withUnit(null),
            new RefreshFrequency().withInterval(6).withUnit(RefreshFrequency.Unit.HOUR)));
  }

  @Test
  void isSameFrequencyIsTrueForNullUnitOnBothSidesWithEqualInterval() {
    assertTrue(
        ODCSFreshness.isSameFrequency(
            new RefreshFrequency().withInterval(6).withUnit(null),
            new RefreshFrequency().withInterval(6).withUnit(null)));
  }
}
