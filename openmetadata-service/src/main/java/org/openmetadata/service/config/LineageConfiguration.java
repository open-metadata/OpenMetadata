package org.openmetadata.service.config;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Getter;
import lombok.Setter;

/** How this server stores lineage. */
@Getter
@Setter
public class LineageConfiguration {
  /** Whether lineage is also written to the lineage tables. Reads do not use them yet. */
  @JsonProperty private boolean writeTables = true;
}
