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
 * A bundle suite's Pipelines tab: Logs opens the finished run's logs in the
 * LogViewerModal in place, and its toolbar (full screen, wrap, copy, search,
 * jump to end, close) works on them.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  IngestionPipeline,
  PipelineState,
  PipelineType,
} from '../../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { TestSuite } from '../../../../generated/tests/testSuite';
import {
  makeLogicalTestSuite,
  serveDataQualityReport,
  serveTestCases,
  serveTestSuitePipelines,
} from '../../fixtures/dataQuality';
import { serveEntity } from '../../fixtures/entityPage';
import { ADMIN, servePersona } from '../../fixtures/personas';
import { worker } from '../../msw';
import { renderApp } from '../../renderWithApp';
import { scaled, suiteTimeout } from '../../timeouts';

const MARKER = 'suite-pipeline-marker';
// More lines than the viewer renders at once, so the last is off screen.
const LINES = 400;
const LOG_TEXT = Array.from(
  { length: LINES },
  (_, i) => `${MARKER} log line ${i + 1}`
).join('\n');

const suite: TestSuite = makeLogicalTestSuite(1);

const pipeline: IngestionPipeline = {
  id: '91be0000-0000-4000-8000-000000000001',
  name: 'bundle_pipeline',
  fullyQualifiedName: `${suite.fullyQualifiedName}.bundle_pipeline`,
  pipelineType: PipelineType.TestSuite,
  enabled: true,
  deployed: true,
  airflowConfig: {},
  sourceConfig: { config: {} },
  service: {
    id: suite.id ?? '',
    type: 'testSuite',
    name: suite.name,
    fullyQualifiedName: suite.fullyQualifiedName,
  },
  pipelineStatuses: [
    {
      runId: 'run-0001',
      pipelineState: PipelineState.Success,
      startDate: Date.now() - 120_000,
      endDate: Date.now() - 60_000,
      timestamp: Date.now() - 120_000,
    },
  ],
};

/** The pipeline by name, and its last run's logs, recording each logs URL. */
const servePipelineLogs = () => {
  const logRequests: string[] = [];
  worker.use(
    http.get('/api/v1/services/ingestionPipelines/name/:fqn', () =>
      HttpResponse.json(pipeline)
    ),
    http.get(
      '/api/v1/services/ingestionPipelines/logs/:fqn/:run',
      ({ request }) => {
        logRequests.push(new URL(request.url).pathname);

        return HttpResponse.json({
          test_suite_task: LOG_TEXT,
          total: String(LINES),
        });
      }
    )
  );

  return logRequests;
};

const openLogs = async () => {
  const logRequests = servePipelineLogs();
  await renderApp(`/test-suites/${suite.fullyQualifiedName}`);
  const tab = page.getByRole('tab', { name: /Pipelines/ });

  await expect.element(tab, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.click(tab);
  await userEvent.click(page.getByTestId('logs-button'));

  await expect.element(page.getByTestId('log-viewer-title')).toBeVisible();
  await expect
    .element(page.getByTestId('log-viewer-body'))
    .toHaveTextContent(`${MARKER} log line 1`);

  return logRequests;
};

describe('Bundle suite pipeline logs', suiteTimeout(180_000), () => {
  beforeEach(() => {
    servePersona(ADMIN);
    serveDataQualityReport();
    serveEntity('dataQuality/testSuites', { ...suite, id: suite.id ?? '' });
    serveTestCases([]);
    serveTestSuitePipelines([suite], [pipeline]);
  });

  test('Logs opens the last run’s logs in place, and every toolbar action works on them', async () => {
    const logRequests = await openLogs();
    const route = `/test-suites/${suite.fullyQualifiedName}`;

    expect(logRequests).toContain(
      `/api/v1/services/ingestionPipelines/logs/${encodeURIComponent(
        pipeline.fullyQualifiedName ?? ''
      )}/last`
    );
    // An in-place modal: the route stays the suite's.
    expect(window.location.pathname).toBe(route);
    // A finished run has nothing to follow.
    await expect
      .element(page.getByTestId('log-viewer-follow'))
      .not.toBeInTheDocument();

    const fullScreen = page.getByTestId('log-viewer-fullscreen');

    await expect.element(fullScreen).toHaveAttribute('aria-pressed', 'false');

    await userEvent.click(fullScreen);

    await expect.element(fullScreen).toHaveAttribute('aria-pressed', 'true');

    await userEvent.click(fullScreen);

    await expect.element(fullScreen).toHaveAttribute('aria-pressed', 'false');

    const wrap = page.getByTestId('log-viewer-wrap');
    await userEvent.hover(wrap);

    await expect.element(page.getByRole('tooltip')).toBeVisible();

    await userEvent.click(wrap);

    await expect.element(wrap).toHaveAttribute('aria-pressed', 'true');

    await userEvent.click(wrap);

    await expect.element(wrap).toHaveAttribute('aria-pressed', 'false');

    const copy = page.getByTestId('log-viewer-copy');

    await expect.element(copy).toHaveTextContent('Copy');

    await userEvent.click(copy);

    await expect.element(copy).toHaveTextContent('Copied');

    const search = page.getByTestId('log-viewer-search');
    await userEvent.fill(search, 'zzq-no-log-line-match-zzq');

    await expect
      .element(page.getByTestId('log-viewer-match-count'))
      .toHaveTextContent('0');
    await expect.element(page.getByTestId('log-viewer-empty')).toBeVisible();

    await userEvent.clear(search);

    await expect
      .element(page.getByTestId('log-viewer-empty'))
      .not.toBeInTheDocument();

    const lastLine = page
      .getByTestId('log-viewer-body')
      .getByText(`${MARKER} log line ${LINES}`, { exact: true });

    await expect.element(lastLine).not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('log-viewer-jump-to-end'));

    await expect.element(lastLine).toBeVisible();

    await userEvent.click(page.getByTestId('log-viewer-close'));

    await expect
      .element(page.getByTestId('log-viewer-title'))
      .not.toBeInTheDocument();
  });
});
