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
 * Bounds for CSV bulk import.
 *
 * <p>The heap is bounded only through the upload size. An import whose every row changes needs
 * about 16 bytes of heap per byte of its file (measured: the planner's index of the export, its
 * rows, then the pipeline's parsed rows and results; an unchanged file needs about 5), and up to
 * three import jobs run at once. So unless set, the limit is 1/96 of the heap, at most 1 GB, so that
 * three such imports at once fit in half the heap: about 10.7 MB at the default 1 GB heap.
 */
@Getter
@Setter
public class CsvImportExportConfiguration {
  /** Derive the upload limit from the heap. */
  public static final long HEAP_DERIVED_MAX_IMPORT_BYTES = 0;

  public static final long MAX_IMPORT_BYTES_CEILING = 1024L * 1024 * 1024;
  static final int HEAP_PER_IMPORT_BYTE = 96;

  /** The largest upload accepted, in bytes; 0 derives it from the heap. */
  @JsonProperty("maxImportBytes")
  @Min(0)
  private long maxImportBytes = HEAP_DERIVED_MAX_IMPORT_BYTES;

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
