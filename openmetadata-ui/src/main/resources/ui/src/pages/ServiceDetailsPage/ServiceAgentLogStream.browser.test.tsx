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
 * A live agent run's log is tailed over SSE: the viewer must never fall back to polling while the
 * stream runs, must resume from its cursor, and on `runFinished` must hand the log back to the
 * paginated endpoint exactly once. The server side of the stream is covered by
 * `IngestionPipelineLogStreamIT`.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  ConfigType,
  IngestionPipeline,
  PipelineState,
  PipelineType,
} from '../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import {
  LogStreamEndReason,
  LogStreamEvent,
  LogStreamEventType,
} from '../../generated/entity/services/ingestionPipelines/logStreamEvent';
import { uid } from '../../test/browser/fixtures/entities';
import {
  agentCard,
  servePipelinePages,
} from '../../test/browser/fixtures/serviceAgents';
import { makeDatabaseService } from '../../test/browser/fixtures/services';
import { worker } from '../../test/browser/msw';
import { networkIdle } from '../../test/browser/network';
import { renderApp } from '../../test/browser/renderWithApp';
import { scaled } from '../../test/browser/timeouts';

const MARKER = 'BROWSER_LOG_MARKER';
const RUN_ID = uid('109a0000', 1);
const SERVICE = makeDatabaseService();
const AGENT: IngestionPipeline = {
  id: uid('109a6e17', 1),
  name: 'log-stream-agent',
  fullyQualifiedName: `${SERVICE.fullyQualifiedName}.log-stream-agent`,
  pipelineType: PipelineType.Metadata,
  sourceConfig: { config: { type: ConfigType.DatabaseMetadata } },
  airflowConfig: { scheduleInterval: '0 0 * * *' },
  enabled: true,
  deployed: true,
  owners: [],
  // A run id and a non-terminal state are what make the viewer stream at all.
  pipelineStatuses: [
    {
      runId: RUN_ID,
      pipelineState: PipelineState.Running,
      startDate: Date.now(),
      timestamp: Date.now(),
    },
  ],
};

const logText = (count: number, from = 1) =>
  Array.from(
    { length: count },
    (_, i) => `${MARKER} log line ${from + i}`
  ).join('\n') + '\n';

const logsFrame = (logs: string, after: string): LogStreamEvent => ({
  eventType: LogStreamEventType.Logs,
  runId: RUN_ID,
  logs,
  after,
});

const completeFrame = (
  reason: LogStreamEndReason,
  after: string
): LogStreamEvent => ({
  eventType: LogStreamEventType.Complete,
  runId: RUN_ID,
  reason,
  after,
});

/**
 * One `data:` line per frame: `JSON.stringify` escapes the newlines in `logs`, so a frame never
 * spans lines and the blank line after it ends the event.
 */
const sseText = (frames: LogStreamEvent[]) =>
  new TextEncoder().encode(
    frames.map((frame) => `data: ${JSON.stringify(frame)}\n\n`).join('')
  );

interface Connection {
  frames: LogStreamEvent[];
  /** Leave the response open, as a run still producing output does. */
  keepOpen?: boolean;
}

/**
 * Serves connection `n` (0-based) the `n`th entry of `connections`, and every later one the last.
 * Records each stream URL and counts the paginated reads, which are empty so anything on screen
 * came from the stream.
 */
const openAgentLogs = async (connections: Connection[]) => {
  servePipelinePages(SERVICE, [AGENT]);
  const streamRequests: URL[] = [];
  // The open connection, so a test can stream more frames down it.
  let openStream: ReadableStreamDefaultController<Uint8Array> | undefined;
  const push = (...frames: LogStreamEvent[]) =>
    openStream?.enqueue(sseText(frames));
  const paginated = { calls: 0 };
  worker.use(
    http.get('/api/v1/services/ingestionPipelines/logs/:fqn/last', () => {
      paginated.calls++;

      return HttpResponse.json({});
    }),
    http.get(
      '/api/v1/services/ingestionPipelines/logs/:fqn/stream/:runId',
      ({ request }) => {
        streamRequests.push(new URL(request.url));
        const { frames, keepOpen = false } =
          connections[Math.min(streamRequests.length, connections.length) - 1];

        const body = keepOpen
          ? new ReadableStream<Uint8Array>({
              start(controller) {
                openStream = controller;
                controller.enqueue(sseText(frames));
              },
            })
          : sseText(frames);

        return new HttpResponse(body, {
          headers: {
            'content-type': 'text/event-stream',
            'cache-control': 'no-cache',
          },
        });
      }
    )
  );

  await renderApp(`/service/databaseServices/${SERVICE.name}/agents`);

  const card = agentCard(AGENT);

  await expect
    .element(card.getByTestId('pipeline-status'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent('Running');

  await userEvent.click(card.getByTestId('logs-button'));

  await expect.element(page.getByTestId('log-viewer-title')).toBeVisible();
  await expect
    .element(page.getByTestId('log-viewer-body'))
    .toHaveTextContent(MARKER);

  expect(decodeURIComponent(streamRequests[0].pathname)).toBe(
    `/api/v1/services/ingestionPipelines/logs/${AGENT.fullyQualifiedName}/stream/${RUN_ID}`
  );

  return { streamRequests, paginated, push };
};

const lineCount = () =>
  Number(
    page
      .getByTestId('log-viewer-total-lines')
      .element()
      .textContent?.trim()
      .split(' ')[0]
  );

const reconnect = { timeout: scaled(15_000) };

// The viewer's own slack (`SCROLL_BOTTOM_THRESHOLD_PX`) before the view counts as off the tail.
const TAIL_SLACK_PX = 40;

// Lets the browser report a scroll and the viewer react to it before the next step: scroll writes
// within one frame coalesce into one report.
const nextFrames = () =>
  new Promise((resolve) =>
    requestAnimationFrame(() => requestAnimationFrame(resolve))
  );

const settled = (scroller: () => HTMLElement) =>
  expect
    .poll(async () => {
      const before = scroller().scrollTop;
      await nextFrames();

      return scroller().scrollTop === before;
    })
    .toBe(true);

describe('Agent log stream handover to the paginated endpoint', () => {
  it('a run that keeps streaming is never polled, and reconnects from its cursor', async () => {
    const { streamRequests, paginated } = await openAgentLogs([
      // Closed with no frame saying why: the client backs off, then resumes.
      { frames: [logsFrame(logText(20), '20')] },
      { frames: [logsFrame(logText(3, 21), '23')], keepOpen: true },
    ]);

    await expect.poll(() => streamRequests.length, reconnect).toBe(2);

    expect(streamRequests[0].searchParams.get('after')).toBeNull();
    expect(streamRequests[1].searchParams.get('after')).toBe('20');

    await expect
      .element(page.getByTestId('log-viewer-body'))
      .toHaveTextContent(`${MARKER} log line 23`);
    await expect
      .element(page.getByTestId('log-viewer-stream-error'))
      .not.toBeInTheDocument();

    await networkIdle();

    expect(paginated.calls).toBe(0);
  });

  it('a live run stays live while its log grows over resumed connections', async () => {
    const { streamRequests, paginated } = await openAgentLogs([
      // An idle-timeout close is the server shedding a connection mid-run: resume at once.
      ...[1, 2, 3].map((n) => ({
        frames: [
          logsFrame(logText(n === 1 ? 5 : 3, n * 10), `cursor-${n}`),
          completeFrame(LogStreamEndReason.IdleTimeout, `cursor-${n}`),
        ],
      })),
      { frames: [logsFrame(logText(3, 40), 'cursor-4')], keepOpen: true },
    ]);

    await expect.poll(() => streamRequests.length, reconnect).toBe(4);

    expect(streamRequests.map((url) => url.searchParams.get('after'))).toEqual([
      null,
      'cursor-1',
      'cursor-2',
      'cursor-3',
    ]);

    await expect
      .element(page.getByTestId('log-viewer-body'))
      .toHaveTextContent(`${MARKER} log line 42`);
    // 5 + 3 + 3 + 3 lines and the trailing newline's empty line.
    await expect.poll(lineCount).toBe(15);
    await expect
      .element(page.getByTestId('log-viewer-live-indicator'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('log-viewer-reconnecting-indicator'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('log-viewer-stream-error'))
      .not.toBeInTheDocument();

    await networkIdle();

    expect(paginated.calls).toBe(0);
  });

  it('scrolling a live log pauses auto-follow and the toolbar toggle resumes it', async () => {
    // Lines wider than the viewer, so the wrap toggle re-measures rows and moves the view.
    const wideLines = (count: number, from: number) =>
      logText(count, from)
        .split('\n')
        .map((line) => (line ? line.padEnd(120, ' .') : line))
        .join('\n');
    const { push } = await openAgentLogs([
      { frames: [logsFrame(wideLines(60, 1), '60')], keepOpen: true },
    ]);
    let next = 61;
    // A trickle of a few lines per push keeps the tail within a scroll's reach.
    const append = async () => {
      const before = lineCount();
      push(logsFrame(wideLines(3, next), String(next + 2)));
      next += 3;

      await expect.poll(lineCount).toBe(before + 3);

      await nextFrames();
    };

    const follow = page.getByTestId('log-viewer-follow');
    const wrap = page.getByTestId('log-viewer-wrap');
    const scroller = () =>
      page.getByRole('region', { name: 'Logs' }).element() as HTMLElement;
    const atTail = () => {
      const { clientHeight, scrollHeight, scrollTop } = scroller();

      return Math.abs(clientHeight + scrollTop - scrollHeight) < TAIL_SLACK_PX;
    };

    // A live run opens pinned to the tail.
    await expect.element(follow).toHaveAttribute('aria-pressed', 'true');
    await expect.poll(atTail).toBe(true);

    // Re-wrapping re-measures every row; the viewer must treat that as its own relayout.
    await userEvent.click(wrap);

    await expect.element(wrap).toHaveAttribute('aria-pressed', 'true');

    await append();

    await expect.element(follow).toHaveAttribute('aria-pressed', 'true');
    await expect.poll(atTail).toBe(true);

    // A native scrollbar drag sends no wheel, key or pointer event: only the offsets move away
    // from the tail, which the viewer's own catch-up never does.
    for (let step = 0; step < 4; step++) {
      scroller().scrollTop = Math.max(0, scroller().scrollTop - 200);
      await nextFrames();
    }

    await expect.element(follow).toHaveAttribute('aria-pressed', 'false');
    expect(atTail()).toBe(false);

    await userEvent.click(follow);

    await expect.element(follow).toHaveAttribute('aria-pressed', 'true');
    await expect.poll(atTail).toBe(true);

    await userEvent.click(wrap);

    await expect.element(wrap).toHaveAttribute('aria-pressed', 'false');
    await expect.poll(atTail).toBe(true);

    // Unwrapping re-measures the rows and the viewer catches up over a few frames; scrolling
    // before that lands would race its last catch-up.
    await settled(scroller);

    // Scrolling up hands the log to the user.
    scroller().dispatchEvent(
      new WheelEvent('wheel', { deltaY: -400, bubbles: true })
    );
    scroller().scrollTop = Math.max(0, scroller().scrollTop - 400);

    await expect.element(follow).toHaveAttribute('aria-pressed', 'false');

    // Lines that keep arriving no longer pull the view to the tail: the distance to it grows.
    // Not an exact scrollTop: the virtualised rows may re-measure and shift it a little.
    const fromTail = () =>
      scroller().scrollHeight - scroller().scrollTop - scroller().clientHeight;
    await settled(scroller);
    const pausedFromTail = fromTail();
    await append();

    expect(fromTail()).toBeGreaterThan(pausedFromTail);
    expect(atTail()).toBe(false);
    await expect.element(follow).toHaveAttribute('aria-pressed', 'false');

    // Scrolling back down to the tail resumes following on its own, and it stays followed.
    scroller().dispatchEvent(
      new WheelEvent('wheel', { deltaY: 400, bubbles: true })
    );
    scroller().scrollTop = scroller().scrollHeight;

    await expect.element(follow).toHaveAttribute('aria-pressed', 'true');

    await append();

    await expect.poll(atTail).toBe(true);
    await expect.element(follow).toHaveAttribute('aria-pressed', 'true');

    // The keyboard reaches the log through the scroller's tab stop, and can pause it too.
    scroller().focus();
    await userEvent.keyboard('{PageUp}');

    await expect.element(follow).toHaveAttribute('aria-pressed', 'false');
    await expect.poll(atTail).toBe(false);

    // The toggle resumes following and jumps back to the tail.
    await userEvent.click(follow);

    await expect.element(follow).toHaveAttribute('aria-pressed', 'true');
    await expect.poll(atTail).toBe(true);
  });

  it('a finished run clears the live state and refetches the log exactly once', async () => {
    // The terminal frame rides in the same response as the log, so nothing depends on when a
    // reconnect lands.
    const { streamRequests, paginated } = await openAgentLogs([
      {
        frames: [
          logsFrame(logText(20), '20'),
          completeFrame(LogStreamEndReason.RunFinished, '20'),
        ],
      },
    ]);

    await expect
      .element(page.getByTestId('log-viewer-live-indicator'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('log-viewer-reconnecting-indicator'))
      .not.toBeInTheDocument();
    // A stream that gave up for any other reason would show here and leave the run live.
    await expect
      .element(page.getByTestId('log-viewer-stream-error'))
      .not.toBeInTheDocument();
    // The streamed content survives the handover to an empty paginated read.
    await expect
      .element(page.getByTestId('log-viewer-body'))
      .toHaveTextContent(`${MARKER} log line 20`);

    await expect.poll(() => paginated.calls).toBe(1);

    await networkIdle();

    expect(paginated.calls).toBe(1);
    expect(streamRequests).toHaveLength(1);
  });
});
