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
import type { CSVImportAsyncWebsocketResponse } from '../../../interface/entity/csv.interface';
import type { CsvAsyncJob } from '../../../rest/csvAPI';

const ENDED_WITHOUT_RESULT = new Set(['FAILED', 'CANCELLED']);

// Each status read carries the job's whole log (a line per batch), so it is not read too often.
export const IMPORT_JOB_POLL_INTERVAL_MS = 10_000;

export const isImportJobEndStatus = (status?: string) =>
  status === 'COMPLETED' || status === 'FAILED';

/**
 * Turns a polled job into the message the websocket would have sent, so a page whose socket
 * dropped (server restart, proxy timeout) still learns that its job ended. While the socket is
 * connected it already streams progress, so a running job only yields a message without one.
 */
export const getPolledImportJobUpdate = (
  job: CsvAsyncJob,
  isSocketConnected: boolean
): CSVImportAsyncWebsocketResponse | undefined => {
  const base = {
    jobId: job.jobId,
    message: job.message,
    progress: job.progress,
    total: job.total,
  };

  if (job.status === 'COMPLETED') {
    return { ...base, status: 'COMPLETED' };
  }

  if (ENDED_WITHOUT_RESULT.has(job.status)) {
    return { ...base, status: 'FAILED', error: job.error ?? job.message };
  }

  return isSocketConnected ? undefined : { ...base, status: 'IN_PROGRESS' };
};
