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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.WebApplicationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openmetadata.service.jobs.JobDAO;

class CsvAsyncJobManagerTest {

  @ParameterizedTest
  @EnumSource(JobDAO.CsvJobRefusal.class)
  void refusedSubmissionIsTooManyRequestsAndQueuesNothing(JobDAO.CsvJobRefusal refusal) {
    JobDAO jobDao = mock(JobDAO.class);
    when(jobDao.enqueueCsvJob(any(), any())).thenReturn(new JobDAO.CsvJobEnqueue(0, refusal));
    CsvAsyncJobManager.initialize(jobDao);

    WebApplicationException refused =
        assertThrows(
            WebApplicationException.class,
            () ->
                CsvAsyncJobManager.getInstance()
                    .createJob(
                        CsvAsyncJob.Operation.EXPORT,
                        "metric",
                        "some.metric",
                        "some.user",
                        false,
                        false,
                        null,
                        null));

    assertEquals(429, refused.getResponse().getStatus());
    assertEquals(CsvAsyncJobManager.refusalMessage(refusal), refused.getMessage());
    verify(jobDao, never()).insertLog(any(), anyLong(), anyLong(), any(), any());
  }

  @Test
  void cancelStopsAQueuedJobOutrightAndOnlyFlagsARunningOne() {
    JobDAO jobDao = mock(JobDAO.class);
    when(jobDao.cancelPendingJob(eq(7L), any(), anyLong())).thenReturn(1);
    when(jobDao.cancelPendingJob(eq(8L), any(), anyLong())).thenReturn(0);
    CsvAsyncJobManager.initialize(jobDao);

    CsvAsyncJobManager.getInstance().requestCancel("7");
    CsvAsyncJobManager.getInstance().requestCancel("8");

    verify(jobDao, never()).requestCancel(eq(7L), any(), anyLong());
    verify(jobDao).requestCancel(eq(8L), any(), anyLong());
  }

  @ParameterizedTest
  @EnumSource(JobDAO.CsvJobRefusal.class)
  void refusalMessageNamesTheLimitThatWasHit(JobDAO.CsvJobRefusal refusal) {
    String message = CsvAsyncJobManager.refusalMessage(refusal);

    assertTrue(
        refusal == JobDAO.CsvJobRefusal.USER_LIMIT
            ? message.contains(String.valueOf(CsvAsyncJobManager.MAX_ACTIVE_JOBS_PER_USER))
            : message.contains("queued on the server"),
        message);
  }
}
