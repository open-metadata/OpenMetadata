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

package org.openmetadata.service.config;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Getter;
import lombok.Setter;

/**
 * The projection journal records every catalog write in the writing transaction and replays it to
 * search and RDF after the commit, so a crash or a search outage cannot lose an update
 * (ADR:2026-10-07-projection-capture-records-facts-in-the-writing-transaction).
 */
@Getter
@Setter
public class ProjectionJournalConfiguration {

  /** Captures writes and runs the workers that deliver them. Default: false */
  @JsonProperty private boolean enabled = false;

  /**
   * Fails a DAO write the journal has no capture for instead of logging it and letting it through.
   * The integration tests turn this on so a new uncaptured write fails its test. Default: false
   */
  @JsonProperty private boolean strictCapture = false;

  /** Pause between worker passes that found nothing to do. Default: 1000 */
  @JsonProperty
  @Min(50)
  @Max(60_000)
  private int pollIntervalMillis = 1000;

  /** Journal facts one expansion pass claims. Default: 100 */
  @JsonProperty
  @Min(1)
  @Max(1000)
  private int expansionBatchSize = 100;

  /** Entities one delivery pass claims per target. Default: 200 */
  @JsonProperty
  @Min(1)
  @Max(1000)
  private int deliveryBatchSize = 200;

  /** How long a worker owns what it claimed before another server may take it over. Default: 120 */
  @JsonProperty
  @Min(10)
  @Max(600)
  private int leaseSeconds = 120;

  /**
   * Failed attempts after which an entity is quarantined: it stays pending, is retried hourly and
   * is reported as unhealthy, so other entities keep flowing. Default: 10
   */
  @JsonProperty
  @Min(1)
  @Max(1000)
  private int maxDeliveryAttempts = 10;

  /** Age after which delivered facts are removed from the journal. Default: 24 */
  @JsonProperty
  @Min(1)
  @Max(24 * 30)
  private int retentionHours = 24;
}
