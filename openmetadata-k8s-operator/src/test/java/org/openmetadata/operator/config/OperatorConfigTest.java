/*
 *  Copyright 2021 Collate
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

package org.openmetadata.operator.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import org.junit.jupiter.api.Test;

class OperatorConfigTest {

  private static final String GRACE = "PROGRESS_GRACE_SECONDS";
  private static final String INTERVAL = "PROGRESS_CHECK_INTERVAL_SECONDS";

  @Test
  void progressCheckDefaultsToAFiveMinuteGraceCheckedEveryThirtySeconds() {
    OperatorConfig config = configFrom(Map.of());

    assertEquals(300, config.getProgressGraceSeconds());
    assertEquals(30, config.getProgressCheckIntervalSeconds());
  }

  @Test
  void progressCheckSettingsAreReadFromTheEnvironment() {
    OperatorConfig config = configFrom(Map.of(GRACE, "900", INTERVAL, "60"));

    assertEquals(900, config.getProgressGraceSeconds());
    assertEquals(60, config.getProgressCheckIntervalSeconds());
  }

  @Test
  void zeroGraceIsKeptBecauseItTurnsTheCheckOff() {
    assertEquals(0, configFrom(Map.of(GRACE, "0")).getProgressGraceSeconds());
  }

  @Test
  void negativeGraceFallsBackToTheDefault() {
    assertEquals(300, configFrom(Map.of(GRACE, "-1")).getProgressGraceSeconds());
  }

  @Test
  void nonPositiveIntervalFallsBackToTheDefault() {
    assertEquals(30, configFrom(Map.of(INTERVAL, "0")).getProgressCheckIntervalSeconds());
    assertEquals(30, configFrom(Map.of(INTERVAL, "-5")).getProgressCheckIntervalSeconds());
  }

  @Test
  void nonIntegerValuesFallBackToTheDefaults() {
    OperatorConfig config = configFrom(Map.of(GRACE, "5m", INTERVAL, "thirty"));

    assertEquals(300, config.getProgressGraceSeconds());
    assertEquals(30, config.getProgressCheckIntervalSeconds());
  }

  private static OperatorConfig configFrom(Map<String, String> environment) {
    return new OperatorConfig(environment::get);
  }
}
