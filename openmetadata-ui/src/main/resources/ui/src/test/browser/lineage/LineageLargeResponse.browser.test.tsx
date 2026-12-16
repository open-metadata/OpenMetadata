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
 * A table's Lineage tab with a very large getLineage response: the page keeps
 * its main thread free while it parses and lays out 52,550 edges, asks for the
 * graph once, and draws every node. Replaces
 * playwright/e2e/Pages/Lineage/LineageLargeResponse.spec.ts.
 */
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { LINEAGE_ROOT, serveLineage } from '../fixtures/lineage';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled } from '../timeouts';

const ROOT_FQN = LINEAGE_ROOT.fullyQualifiedName ?? '';
const HEARTBEAT_MS = 50;
// A frozen tab shows up as one long gap between heartbeats. Parsing this
// response used to block the page for 20-90 s; the fixed parse needs well
// under a second, so 5 s (scaled for slow runners) fails only on a real
// freeze.
const MAX_MAIN_THREAD_GAP_MS = scaled(5_000);

const tableRef = (fqn: string) => ({
  id: `id-${fqn}`,
  type: 'table',
  fullyQualifiedName: fqn,
});

const lineageNode = (
  fqn: string,
  nodeDepth: number,
  upstreamCount: number
) => ({
  entity: {
    ...tableRef(fqn),
    name: fqn.split('.').pop(),
    entityType: 'table',
    columns: [],
  },
  paging: { entityUpstreamCount: upstreamCount, entityDownstreamCount: 0 },
  nodeDepth,
});

/**
 * The shape a busy table returns at upstream depth 2 with 50 nodes per layer:
 * 50 + 2,500 upstream nodes, and the second layer's own upstream edges, which
 * point at tables that were never fetched.
 */
const buildBusyTableLineage = (rootFqn: string) => {
  const nodes: Record<string, ReturnType<typeof lineageNode>> = {
    [rootFqn]: lineageNode(rootFqn, 0, 50),
  };
  const upstreamEdges: Record<string, unknown> = {};
  const addEdge = (from: string, to: string) => {
    const docId = `${from}-->${to}`;
    upstreamEdges[docId] = {
      fromEntity: tableRef(from),
      toEntity: tableRef(to),
      docId,
    };
  };

  for (let i = 0; i < 50; i++) {
    const first = `${rootFqn}_u${i}`;
    nodes[first] = lineageNode(first, -1, 50);
    addEdge(first, rootFqn);
    for (let j = 0; j < 50; j++) {
      const second = `${first}_u${j}`;
      nodes[second] = lineageNode(second, -2, 20);
      addEdge(second, first);
      for (let k = 0; k < 20; k++) {
        addEdge(`${second}_unfetched${k}`, second);
      }
    }
  }

  return { nodes, upstreamEdges, downstreamEdges: {} };
};

/**
 * Records the longest gap between ticks of a timer on the main thread.
 * `restart` forgets the gaps so far, so the app's own first mount does not
 * count against the response it is measured on.
 */
const startHeartbeat = () => {
  const heartbeat = { ticks: 0, longestGapMs: 0 };
  let last = performance.now();
  const timer = setInterval(() => {
    const now = performance.now();
    heartbeat.longestGapMs = Math.max(heartbeat.longestGapMs, now - last);
    heartbeat.ticks += 1;
    last = now;
  }, HEARTBEAT_MS);

  return {
    heartbeat,
    restart: () => {
      heartbeat.longestGapMs = 0;
      last = performance.now();
    },
    stop: () => clearInterval(timer),
  };
};

let stopHeartbeat = () => undefined as void;

afterEach(() => stopHeartbeat());

describe('Lineage tab with a very large lineage response', () => {
  // TODO(#40689): skipped because ELK's considerModelOrder PREFER_NODES lays out
  // these 2,551 nodes on the main thread for minutes, which hangs the browser
  // shard until its 30-minute limit. Re-enable once the layout is fixed.
  test.skip(
    'keeps the page responsive while it processes 52,550 edges',
    async () => {
      const lineage = buildBusyTableLineage(ROOT_FQN);

      expect(Object.keys(lineage.upstreamEdges)).toHaveLength(52_550);

      const { heartbeat, restart, stop } = startHeartbeat();
      stopHeartbeat = stop;
      serveLineage();
      const canvasCalls: URL[] = [];
      worker.use(
        http.get('/api/v1/lineage/getLineage', ({ request }) => {
          canvasCalls.push(new URL(request.url));
          // Measure from the request on: the response's parse and render.
          restart();

          return HttpResponse.json(lineage);
        })
      );

      await renderApp(`/table/${encodeURIComponent(ROOT_FQN)}/lineage`);

      // A response that fails to parse leaves the page idle, which would
      // pass the gap check. The minimap draws every laid-out node, mounted or
      // not, so its count shows the whole response reached the canvas.
      await expect
        .poll(() => document.querySelectorAll('.react-flow__minimap-node'), {
          timeout: scaled(120_000),
        })
        .toHaveLength(Object.keys(lineage.nodes).length);

      await expect
        .element(page.getByTestId(`lineage-node-${ROOT_FQN}`))
        .toBeVisible();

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

      // Effects that re-run while the request is in flight must not fetch and
      // parse the same response again.
      await networkIdle();

      expect(canvasCalls).toHaveLength(1);
      expect(Object.fromEntries(canvasCalls[0].searchParams)).toMatchObject({
        fqn: ROOT_FQN,
        type: 'table',
        upstreamDepth: '3',
        downstreamDepth: '3',
      });
    },
    scaled(240_000)
  );
});
