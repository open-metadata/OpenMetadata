/*
 *  Copyright 2026 Collate.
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
import jakarta.validation.constraints.Min;
import lombok.Getter;
import lombok.Setter;

/**
 * Bounds for CSV bulk import and the embedded DuckDB that parses and diffs uploads. The DuckDB caps
 * keep one large import from taking the whole server: uncapped, DuckDB claims 80% of memory and
 * every core.
 */
@Getter
@Setter
public class CsvImportExportConfiguration {
  public static final long DEFAULT_MAX_IMPORT_BYTES = 1024L * 1024 * 1024;
  public static final String DEFAULT_DUCKDB_MEMORY_LIMIT = "2GB";
  public static final int DEFAULT_DUCKDB_THREADS = 2;

  @JsonProperty("maxImportBytes")
  @Min(1)
  private long maxImportBytes = DEFAULT_MAX_IMPORT_BYTES;

  @JsonProperty("duckdbMemoryLimit")
  private String duckdbMemoryLimit = DEFAULT_DUCKDB_MEMORY_LIMIT;

  @JsonProperty("duckdbThreads")
  @Min(1)
  private int duckdbThreads = DEFAULT_DUCKDB_THREADS;

  /** Skip rows whose values already match the catalog, instead of re-applying them. */
  @JsonProperty("skipUnchangedRows")
  private boolean skipUnchangedRows = true;
}
