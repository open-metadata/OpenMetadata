package org.openmetadata.service.config;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import lombok.Getter;
import lombok.Setter;

/** How this server stores lineage. */
@Getter
@Setter
public class LineageConfiguration {
  /** Whether lineage is also written to the lineage tables. Reads do not use them yet. */
  @JsonProperty private boolean writeTables = true;

  /** The share of requests that may fail over 5 minutes before lineage is flagged. */
  @JsonProperty
  @DecimalMin("0")
  @DecimalMax("100")
  private double failingPercent = 1;

  /** How long a read may take before it counts as slow. */
  @JsonProperty
  @Min(1)
  private long slowReadMillis = 500;

  /** How long a write may take before it counts as slow. */
  @JsonProperty
  @Min(1)
  private long slowWriteMillis = 2_000;

  /** With fewer requests than this in the window, nothing is flagged. */
  @JsonProperty
  @Min(1)
  private int flagAfterRequests = 20;
}
