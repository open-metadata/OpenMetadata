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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.openmetadata.service.jobs.GenericBackgroundWorker;

class CsvImportExportConfigurationTest {
  private static final long MB = 1024L * 1024;
  private static final long GB = 1024 * MB;

  @Test
  void anUnsetLimitIsANinetySixthOfTheHeap() {
    assertEquals(GB / 96, CsvImportExportConfiguration.effectiveMaxImportBytes(0, GB));
    assertEquals(4 * GB / 96, CsvImportExportConfiguration.effectiveMaxImportBytes(0, 4 * GB));
  }

  @Test
  void theDefaultLimitLeavesHeapForEveryImportTheWorkerPoolRunsAtOnce() {
    // An import needs about 16 bytes of heap per planned byte, and its planned rows may come to
    // 9/8 of the limit: at 32 heap bytes per upload byte for each worker, the pool's imports at the
    // limit need a little over half the heap. A larger pool needs a smaller default limit.
    assertTrue(
        CsvImportExportConfiguration.HEAP_PER_IMPORT_BYTE
            >= 32 * GenericBackgroundWorker.WORKER_POOL_SIZE);
  }

  @Test
  void anUnsetLimitNeverExceedsAGigabyte() {
    assertEquals(GB, CsvImportExportConfiguration.effectiveMaxImportBytes(0, 128 * GB));
  }

  @Test
  void aConfiguredLimitIsUsedAsSet() {
    assertEquals(
        2 * GB,
        CsvImportExportConfiguration.effectiveMaxImportBytes(2 * GB, GB),
        "an operator who sets the limit also sizes the heap");
    assertEquals(20 * MB, CsvImportExportConfiguration.effectiveMaxImportBytes(20 * MB, 8 * GB));
  }

  @Test
  void theConfigurationDefaultsToTheHeapDerivedLimit() {
    assertEquals(0, new CsvImportExportConfiguration().getMaxImportBytes());
  }
}
