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

package org.openmetadata.service.csv;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.openmetadata.service.jobs.GenericBackgroundWorker;
import org.openmetadata.service.jobs.JobDAO;

class CsvAsyncJobManagerQueueTest {
  @Test
  void queuingACsvJobWakesTheIdleJobPoller() {
    JobDAO dao = mock(JobDAO.class);
    when(dao.insertTrackedJobInternal(
            anyString(),
            anyString(),
            anyString(),
            anyString(),
            any(),
            anyInt(),
            anyInt(),
            anyString()))
        .thenReturn(7L);
    CsvAsyncJobManager.initialize(dao);

    try (MockedStatic<GenericBackgroundWorker> worker = mockStatic(GenericBackgroundWorker.class)) {
      CsvAsyncJobManager.getInstance()
          .createSearchExportJob(
              "table_search_index", "admin", new CsvAsyncJobArgs.SearchExportArgs());

      worker.verify(GenericBackgroundWorker::jobQueued);
    }
  }
}
