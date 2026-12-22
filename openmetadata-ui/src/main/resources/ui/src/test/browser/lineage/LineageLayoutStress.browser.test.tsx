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
 * Stress tests for the Lineage tab's ELK layout. Every change to the layout
 * (ELKUtil, ELKWorker, ElkLayoutUtils, their options) has to keep these green.
 *
 * The layout runs in a Web Worker, so a layout that takes tens of seconds on a
 * large graph leaves the page usable. ELKWorker falls back to the main thread
 * when the worker cannot start, and the graph still draws then, so only the
 * worker's own traffic and the main thread's heartbeat show which path ran.
 */
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test, vi } from 'vitest';
import { page } from 'vitest/browser';
import { lineageTable, LINEAGE_ROOT, serveLineage } from '../fixtures/lineage';
import { startHeartbeat } from '../heartbeat';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled } from '../timeouts';

const ROOT_FQN = LINEAGE_ROOT.fullyQualifiedName ?? '';
const HEARTBEAT_MS = 50;
// ELK takes well over 5 s on the main thread for the graph below, which shows
// up as one gap that long; drawn from the worker, the page never blocks that
// long.
const MAX_MAIN_THREAD_GAP_MS = scaled(5_000);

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

const tableRef = (fqn: string) => ({
  id: `id-${fqn}`,
  type: 'table',
  fullyQualifiedName: fqn,
});

/**
 * Upstream lineage shaped like a BI asset reading a warehouse: 40 + 600 +
 * 1,400 tables, each feeding 1-3 tables in the column before it. Nodes that
 * share neighbours cost ELK far more than a fan-in of the same size.
 */
const buildSharedParentLineage = (rootFqn: string) => {
  const parents = new Map<string, string[]>();
  let previous = [rootFqn];
  [40, 600, 1_400].forEach((size, depth) => {
    const column = Array.from(
      { length: size },
      (_, i) => `${rootFqn}_d${depth + 1}_${String(i).padStart(4, '0')}`
    );
    column.forEach((fqn, j) =>
      parents.set(fqn, [
        ...new Set(
          [j * 7, j * 13 + 3, j * 31 + 11]
            .slice(0, 1 + (j % 3))
            .map((k) => previous[k % previous.length])
        ),
      ])
    );
    previous = column;
  });

  const upstreamCount = new Map<string, number>();
  const upstreamEdges: Record<string, unknown> = {};
  parents.forEach((readBy, fqn) =>
    readBy.forEach((downstream) => {
      const docId = `${fqn}-->${downstream}`;
      upstreamEdges[docId] = {
        fromEntity: tableRef(fqn),
        toEntity: tableRef(downstream),
        docId,
      };
      upstreamCount.set(downstream, (upstreamCount.get(downstream) ?? 0) + 1);
    })
  );

  const lineageNode = (fqn: string, nodeDepth: number) => ({
    entity: {
      ...tableRef(fqn),
      name: fqn.split('.').pop(),
      entityType: 'table',
      columns: [],
    },
    paging: {
      entityUpstreamCount: upstreamCount.get(fqn) ?? 0,
      entityDownstreamCount: 0,
    },
    nodeDepth,
  });
  const nodes = Object.fromEntries([
    [rootFqn, lineageNode(rootFqn, 0)],
    ...[...parents.keys()].map((fqn) => [
      fqn,
      lineageNode(fqn, -Number(fqn.match(/_d(\d)_/)?.[1])),
    ]),
  ]);

  return { nodes, upstreamEdges, downstreamEdges: {} };
};

let stopHeartbeat = () => undefined as void;

afterEach(() => {
  stopHeartbeat();
  vi.unstubAllGlobals();
});

describe('Lineage graph layout under stress', () => {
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

  test(
    'keeps the page responsive while it lays out 2,041 nodes with shared parents',
    async () => {
      const lineage = buildSharedParentLineage(ROOT_FQN);

      expect(Object.keys(lineage.nodes)).toHaveLength(2_041);

      const { heartbeat, restart, stop } = startHeartbeat(HEARTBEAT_MS);
      stopHeartbeat = stop;
      serveLineage();
      worker.use(
        http.get('/api/v1/lineage/getLineage', () => {
          // Measure from the request on: the response's parse, layout and render.
          restart();

          return HttpResponse.json(lineage);
        })
      );

      await renderApp(`/table/${encodeURIComponent(ROOT_FQN)}/lineage`);

      // The minimap draws every laid-out node, mounted or not, so its count
      // shows the layout finished for the whole response.
      await expect
        .poll(() => document.querySelectorAll('.react-flow__minimap-node'), {
          timeout: scaled(180_000),
        })
        .toHaveLength(Object.keys(lineage.nodes).length);

      // A long block is recorded only at the next heartbeat, so let two
      // seconds of heartbeats run after the graph is drawn before reading the
      // longest gap.
      const ticksAtRender = heartbeat.ticks;

      await expect
        .poll(() => heartbeat.ticks - ticksAtRender, {
          timeout: scaled(60_000),
        })
        .toBeGreaterThan(2_000 / HEARTBEAT_MS);

      expect(heartbeat.longestGapMs).toBeLessThan(MAX_MAIN_THREAD_GAP_MS);
    },
    scaled(300_000)
  );
});
