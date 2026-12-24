package org.openmetadata.service.config;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Getter;
import lombok.Setter;

/** How this server stores lineage. */
@Getter
@Setter
public class LineageConfiguration {
  /** Whether lineage is also written to the lineage tables. */
  @JsonProperty private boolean writeTables = true;

  /** Whether lineage is read from the lineage tables rather than from search. */
  @JsonProperty private boolean readTables = true;

  /** How many assets one request may walk to before it stops and says so. */
  @JsonProperty
  @Min(1)
  private int maxWalkNodes = 50_000;

  /** How many edges one request may read. */
  @JsonProperty
  @Min(1)
  private int maxWalkEdges = 250_000;

  /** How long one request may walk. */
  @JsonProperty
  @Min(1)
  private long maxWalkMillis = 2_000;

  /** The share of the heap that lineage may keep in memory. 0 reads it from the database each time. */
  @JsonProperty
  @Min(0)
  @Max(50)
  private int cachePercent = 10;

  /** How many requests may hold a lineage of thousands of assets at once. */
  @JsonProperty
  @Min(1)
  private int maxLargeWalks = 4;

  /** How long it is remembered when an edge appeared or went, to compare lineage with a past date. */
  @JsonProperty
  @Min(1)
  private int historyDays = 365;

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
