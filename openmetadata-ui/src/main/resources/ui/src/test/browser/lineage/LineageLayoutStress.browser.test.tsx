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
import { LineageLayer } from '../../../generated/settings/settings';
import { usePersistentStorage } from '../../../hooks/currentUserStore/useCurrentUserStore';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useLineageStore } from '../../../hooks/useLineageStore';
import { clearLayoutCache } from '../../../utils/Lineage/Layout/ElkLayoutUtils';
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
// Above MAX_LINKS_IN_ONE_PASS links the layers nearest the root are drawn
// first. That pass lays out a few hundred links at most, about 2 s even with
// a cold worker.
const MAX_FIRST_VIEW_MS = scaled(5_000);

/**
 * Samples the drawn nodes every frame from `start` on: when the first nodes
 * other than the root were placed, and how many nodes were shown then.
 */
const watchFirstView = () => {
  const firstView = { ms: -1, shown: 0 };
  let startedAt = 0;
  let frame = 0;
  const sample = () => {
    const shown = useLineageStore
      .getState()
      .nodes.filter(
        (node) =>
          !node.hidden && (node.position.x !== 0 || node.position.y !== 0)
      ).length;
    if (shown > 1) {
      firstView.ms = performance.now() - startedAt;
      firstView.shown = shown;
    } else {
      frame = requestAnimationFrame(sample);
    }
  };

  return {
    firstView,
    start: () => {
      startedAt = performance.now();
      frame = requestAnimationFrame(sample);
    },
    stop: () => cancelAnimationFrame(frame),
  };
};

/**
 * Counts the ELK layout requests sent to a real Web Worker and the answers to
 * them. Test files share one page, so the worker may already exist when a
 * test starts; patching the prototype sees it either way. elkjs's in-thread
 * fallback is not a Worker, so it never counts.
 */
const recordWorkerLayouts = () => {
  const record = { sent: 0, answers: 0, failed: false };
  const layoutIds = new Set<unknown>();
  const watched = new WeakSet<Worker>();
  const postMessage = Worker.prototype.postMessage;
  vi.spyOn(Worker.prototype, 'postMessage').mockImplementation(function (
    this: Worker,
    message: unknown,
    ...rest: [StructuredSerializeOptions?]
  ) {
    const isLayout =
      typeof message === 'object' &&
      message !== null &&
      'cmd' in message &&
      message.cmd === 'layout';
    // elkjs registers its algorithms before any layout, so watching from the
    // first message of any kind also sees a worker that fails to load.
    if (!watched.has(this)) {
      watched.add(this);
      this.addEventListener('message', (event: MessageEvent) => {
        if (layoutIds.has(event.data?.id)) {
          record.answers += 1;
        }
      });
      this.addEventListener('error', () => {
        record.failed = true;
      });
    }
    if (isLayout) {
      record.sent += 1;
      layoutIds.add('id' in message ? message.id : undefined);
    }
    postMessage.call(this, message, ...rest);
  });

  return record;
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
  vi.restoreAllMocks();
  // The tests lay out the same graph; a reused layout would skip the worker.
  clearLayoutCache();
});

describe('Lineage graph layout under stress', () => {
  test(
    'runs ELK in a Web Worker',
    async () => {
      const workerLayouts = recordWorkerLayouts();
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

      // The drawn layout came from the worker: it was asked and it answered.
      expect(workerLayouts.sent).toBeGreaterThanOrEqual(1);
      await expect.poll(() => workerLayouts.answers).toBeGreaterThanOrEqual(1);
      expect(workerLayouts.failed).toBe(false);
    },
    scaled(120_000)
  );

  test(
    'draws the root neighbourhood first and keeps the page responsive while it lays out 2,041 nodes with shared parents',
    async () => {
      const lineage = buildSharedParentLineage(ROOT_FQN);
      const firstViewWatch = watchFirstView();

      expect(Object.keys(lineage.nodes)).toHaveLength(2_041);

      const { heartbeat, restart, stop } = startHeartbeat(HEARTBEAT_MS);
      stopHeartbeat = stop;
      serveLineage();
      worker.use(
        http.get('/api/v1/lineage/getLineage', () => {
          // Measure from the request on: the response's parse, layout and render.
          restart();
          firstViewWatch.start();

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

      firstViewWatch.stop();

      // The first view was the root and its 40 direct upstream tables only.
      expect(firstViewWatch.firstView.shown).toBe(41);
      expect(firstViewWatch.firstView.ms).toBeLessThan(MAX_FIRST_VIEW_MS);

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

  test(
    'replaces a running layout with the newest redraw, and lays out redraws asked for together once',
    async () => {
      const lineage = buildSharedParentLineage(ROOT_FQN);
      const total = Object.keys(lineage.nodes).length;
      const firstViewWatch = watchFirstView();
      const workerLayouts = recordWorkerLayouts();
      serveLineage();
      worker.use(
        http.get('/api/v1/lineage/getLineage', () => {
          firstViewWatch.start();

          return HttpResponse.json(lineage);
        })
      );
      const isSettled = () =>
        !useLineageStore.getState().isRepositioning &&
        document.querySelectorAll('.react-flow__minimap-node').length === total;
      const setShowTempTables = (showLineageTempTables: boolean) =>
        usePersistentStorage
          .getState()
          .setUserPreference(
            useApplicationStore.getState().currentUser?.name ?? '',
            { showLineageTempTables }
          );

      await renderApp(`/table/${encodeURIComponent(ROOT_FQN)}/lineage`);

      // The neighbourhood is drawn and the whole graph is being laid out.
      await expect
        .poll(() => firstViewWatch.firstView.shown, { timeout: scaled(60_000) })
        .toBeGreaterThan(0);

      firstViewWatch.stop();
      useLineageStore
        .getState()
        .setActiveLayer([LineageLayer.ColumnLevelLineage]);

      await expect
        .poll(() => workerLayouts.sent, { timeout: scaled(60_000) })
        .toBeGreaterThan(2);
      await expect
        .poll(isSettled, { timeout: scaled(180_000), interval: 100 })
        .toBe(true);

      // Two passes for the first draw and two for the redraw; the whole-graph
      // pass of the first draw was ended before it answered.
      expect(workerLayouts.sent).toBe(4);
      expect(workerLayouts.answers).toBe(3);

      // Two redraws asked for in one task: the temp tables effect and the
      // column-level effect. They run as one draw: one preview, one layout.
      const sentBefore = workerLayouts.sent;
      setShowTempTables(false);
      try {
        useLineageStore.getState().setActiveLayer([]);

        await expect
          .poll(() => workerLayouts.sent, { timeout: scaled(60_000) })
          .toBeGreaterThan(sentBefore);
        await expect
          .poll(isSettled, { timeout: scaled(180_000), interval: 100 })
          .toBe(true);

        expect(workerLayouts.sent - sentBefore).toBe(2);
        expect(workerLayouts.answers).toBe(workerLayouts.sent - 1);
      } finally {
        setShowTempTables(true);
      }
    },
    scaled(300_000)
  );

  test(
    'leaves the view where the user moved it while the whole graph was laid out',
    async () => {
      const lineage = buildSharedParentLineage(ROOT_FQN);
      const total = Object.keys(lineage.nodes).length;
      const firstViewWatch = watchFirstView();
      const { heartbeat, stop } = startHeartbeat(HEARTBEAT_MS);
      stopHeartbeat = stop;
      serveLineage();
      worker.use(
        http.get('/api/v1/lineage/getLineage', () => {
          firstViewWatch.start();

          return HttpResponse.json(lineage);
        })
      );
      const viewTransform = () =>
        document.querySelector<HTMLElement>('.react-flow__viewport')?.style
          .transform;
      // The preview's fit may still be animating when the test zooms; zoom-in
      // interrupts it and scales from wherever it was, so read the view only
      // once it stops moving.
      const settledTransform = async () => {
        let previous: string | undefined;
        let current = viewTransform();
        while (current !== previous) {
          previous = current;
          await new Promise((resolve) => setTimeout(resolve, 300));
          current = viewTransform();
        }

        return current;
      };

      await renderApp(`/table/${encodeURIComponent(ROOT_FQN)}/lineage`);

      // The neighbourhood is drawn and the whole graph is still being laid out.
      await expect
        .poll(() => firstViewWatch.firstView.shown, { timeout: scaled(60_000) })
        .toBeGreaterThan(0);

      firstViewWatch.stop();
      const beforeZoom = viewTransform();
      await page.getByTestId('zoom-in').click();

      await expect.poll(viewTransform).not.toBe(beforeZoom);

      const zoomed = await settledTransform();

      await expect
        .poll(
          () =>
            !useLineageStore.getState().isRepositioning &&
            document.querySelectorAll('.react-flow__minimap-node').length ===
              total,
          { timeout: scaled(180_000), interval: 100 }
        )
        .toBe(true);

      // A fit after the layout starts within a few frames and animates for
      // 800 ms; two seconds of heartbeats covers it.
      const ticksAtLayout = heartbeat.ticks;

      await expect
        .poll(() => heartbeat.ticks - ticksAtLayout, {
          timeout: scaled(60_000),
        })
        .toBeGreaterThan(2_000 / HEARTBEAT_MS);

      expect(viewTransform()).toBe(zoomed);
    },
    scaled(300_000)
  );
});
