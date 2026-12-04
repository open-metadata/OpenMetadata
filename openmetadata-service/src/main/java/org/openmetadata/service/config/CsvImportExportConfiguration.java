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
 * Bounds for CSV bulk import and the embedded DuckDB that parses and diffs uploads. Only DuckDB's
 * memory and threads are capped: uncapped, it claims 80% of memory and every core. Its memory is
 * native, outside the Java heap.
 *
 * <p>The heap is bounded only through the upload size. An import holds its file several times over
 * (the upload, the target's export, the filtered CSV, the parsed rows and the results: roughly ten
 * times the file, an estimate from the code), and up to three import jobs run at once. So unless
 * set, the limit is 1/32 of the heap, at most 1 GB: 32 MB at the default 1 GB heap.
 */
@Getter
@Setter
public class CsvImportExportConfiguration {
  /** Derive the upload limit from the heap. */
  public static final long HEAP_DERIVED_MAX_IMPORT_BYTES = 0;

  public static final long MAX_IMPORT_BYTES_CEILING = 1024L * 1024 * 1024;
  static final int HEAP_PER_IMPORT_BYTE = 32;
  public static final String DEFAULT_DUCKDB_MEMORY_LIMIT = "2GB";
  public static final int DEFAULT_DUCKDB_THREADS = 2;

  /** The largest upload accepted, in bytes; 0 derives it from the heap. */
  @JsonProperty("maxImportBytes")
  @Min(0)
  private long maxImportBytes = HEAP_DERIVED_MAX_IMPORT_BYTES;

  @JsonProperty("duckdbMemoryLimit")
  private String duckdbMemoryLimit = DEFAULT_DUCKDB_MEMORY_LIMIT;

  @JsonProperty("duckdbThreads")
  @Min(1)
  private int duckdbThreads = DEFAULT_DUCKDB_THREADS;

  /** The upload limit in force on a server whose heap may grow to {@code maxHeapBytes}. */
  public static long effectiveMaxImportBytes(long configuredBytes, long maxHeapBytes) {
    return configuredBytes > 0
        ? configuredBytes
        : Math.min(MAX_IMPORT_BYTES_CEILING, maxHeapBytes / HEAP_PER_IMPORT_BYTE);
  }

  /** Skip rows whose values already match the catalog, instead of re-applying them. */
  @JsonProperty("skipUnchangedRows")
  private boolean skipUnchangedRows = true;
}
