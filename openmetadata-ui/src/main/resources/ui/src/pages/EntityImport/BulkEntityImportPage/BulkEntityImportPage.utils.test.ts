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
import type { CsvAsyncJob } from '../../../rest/csvAPI';
import {
  getPolledImportJobUpdate,
  isImportJobEndStatus,
} from './BulkEntityImportPage.utils';

const job = (overrides: Partial<CsvAsyncJob>): CsvAsyncJob => ({
  jobId: '10',
  operation: 'IMPORT',
  entityType: 'databaseService',
  createdBy: 'admin',
  status: 'RUNNING',
  progress: 40,
  total: 100,
  message: 'Importing rows.',
  ...overrides,
});

describe('getPolledImportJobUpdate', () => {
  it('reports a completed job whether or not the socket is connected', () => {
    const update = {
      jobId: '10',
      status: 'COMPLETED',
      message: 'Import completed.',
      progress: 100,
      total: 100,
    };

    expect(
      getPolledImportJobUpdate(
        job({
          status: 'COMPLETED',
          progress: 100,
          message: 'Import completed.',
        }),
        true
      )
    ).toEqual(update);
    expect(
      getPolledImportJobUpdate(
        job({
          status: 'COMPLETED',
          progress: 100,
          message: 'Import completed.',
        }),
        false
      )
    ).toEqual(update);
  });

  it('reports a failed job with its error', () => {
    expect(
      getPolledImportJobUpdate(
        job({ status: 'FAILED', error: 'Header mismatch' }),
        true
      )
    ).toEqual(
      expect.objectContaining({ status: 'FAILED', error: 'Header mismatch' })
    );
  });

  it('reports a cancelled job as failed, with its message when it has no error', () => {
    expect(
      getPolledImportJobUpdate(
        job({ status: 'CANCELLED', message: 'Import cancelled.' }),
        true
      )
    ).toEqual(
      expect.objectContaining({ status: 'FAILED', error: 'Import cancelled.' })
    );
  });

  it('leaves progress to a connected socket', () => {
    expect(getPolledImportJobUpdate(job({}), true)).toBeUndefined();
    expect(
      getPolledImportJobUpdate(job({ status: 'QUEUED' }), true)
    ).toBeUndefined();
  });

  it('reports progress when the socket is gone', () => {
    expect(getPolledImportJobUpdate(job({}), false)).toEqual({
      jobId: '10',
      status: 'IN_PROGRESS',
      message: 'Importing rows.',
      progress: 40,
      total: 100,
    });
  });
});

describe('isImportJobEndStatus', () => {
  it('is true only for the statuses that end a job', () => {
    expect(isImportJobEndStatus('COMPLETED')).toBe(true);
    expect(isImportJobEndStatus('FAILED')).toBe(true);
    expect(isImportJobEndStatus('IN_PROGRESS')).toBe(false);
    expect(isImportJobEndStatus('STARTED')).toBe(false);
    expect(isImportJobEndStatus(undefined)).toBe(false);
  });
});
