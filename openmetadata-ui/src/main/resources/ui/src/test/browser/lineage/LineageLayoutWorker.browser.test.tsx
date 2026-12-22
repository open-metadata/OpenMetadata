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
/**
 * The Lineage tab lays out its graph in a Web Worker, so a layout that takes
 * tens of seconds on a large graph leaves the page usable. ELKWorker falls back
 * to the main thread when the worker cannot start, and the graph still draws
 * then, so only the worker's own traffic shows which path ran.
 */
import { afterEach, describe, expect, test, vi } from 'vitest';
import { page } from 'vitest/browser';
import { lineageTable, LINEAGE_ROOT, serveLineage } from '../fixtures/lineage';
import { renderApp } from '../renderWithApp';
import { scaled } from '../timeouts';

const ROOT_FQN = LINEAGE_ROOT.fullyQualifiedName ?? '';

interface ElkWorkerRecord {
  url: string;
  answers: number;
  failed: boolean;
}

const recordElkWorkers = () => {
  const records: ElkWorkerRecord[] = [];
  const NativeWorker = window.Worker;

  class RecordingWorker extends NativeWorker {
    constructor(url: string | URL, options?: WorkerOptions) {
      super(url, options);
      const record = { url: String(url), answers: 0, failed: false };
      if (record.url.includes('ELKLayout.worker')) {
        records.push(record);
      }
      this.addEventListener('message', () => {
        record.answers += 1;
      });
      this.addEventListener('error', () => {
        record.failed = true;
      });
    }
  }
  vi.stubGlobal('Worker', RecordingWorker);

  return records;
};

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('Lineage graph layout', () => {
  test(
    'runs ELK in a Web Worker',
    async () => {
      const elkWorkers = recordElkWorkers();
      const upstream = lineageTable(1, 'worker_upstream');
      const downstream = lineageTable(2, 'worker_downstream');
      serveLineage({
        upstream: [{ doc: upstream, depth: 1 }],
        downstream: [{ doc: downstream, depth: 1 }],
      });

      await renderApp(`/table/${encodeURIComponent(ROOT_FQN)}/lineage`);

      for (const doc of [upstream, downstream]) {
        await expect
          .element(page.getByTestId(`lineage-node-${doc.fullyQualifiedName}`), {
            timeout: scaled(60_000),
          })
          .toBeVisible();
      }

      // One worker for the page, which loaded and answered at least the
      // algorithm registration and a layout.
      expect(elkWorkers).toHaveLength(1);
      expect(elkWorkers[0].failed).toBe(false);
      expect(elkWorkers[0].answers).toBeGreaterThanOrEqual(2);
    },
    scaled(120_000)
  );
});
