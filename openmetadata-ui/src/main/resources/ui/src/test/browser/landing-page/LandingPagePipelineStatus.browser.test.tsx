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
 * playwright/e2e/Features/LandingPageWidgets/LandingPagePipelineStatus.spec.ts:
 * the "Pipeline status" card counts each status chip from the server's
 * per-status totals, lists a failed pipeline with why its last run failed,
 * and opens the pipelines view from its footer.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { userEvent } from 'vitest/browser';
import { StatusType } from '../../../generated/entity/data/pipeline';
import {
  LastRunStatus,
  PipelineServiceType,
  PipelineSummary,
} from '../../../generated/type/pipelineSummary';
import { uid } from '../fixtures/entities';
import { worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { openLandingPage, serveLandingPage, widgetCell } from './landingPage';

const PIPELINE_STATUS_KEY = 'KnowledgePanel.PipelineStatus';
const TOPIC_KEY = 'pipelineStatus';
const ALL = 'all';
const FAILURE_MESSAGE = 'Task load_dim_user failed: permission denied';

/** Server totals per bucket; deliberately larger than the rows served. */
const TOTALS: Record<string, number> = {
  [ALL]: 42,
  [LastRunStatus.Failed]: 3,
  [LastRunStatus.Skipped]: 4,
  [LastRunStatus.Pending]: 5,
  [LastRunStatus.Successful]: 30,
};

const summary = (
  index: number,
  lastRunStatus: LastRunStatus
): PipelineSummary => ({
  impactedAssetsCount: 0,
  lastRunStatus,
  lastRunTime: Date.now(),
  pipelineFqn: `pw_pipeline_service.pw_pipeline_${index}`,
  pipelineId: uid('pipeline', index),
  pipelineName: `pw_pipeline_${index}`,
  serviceType: PipelineServiceType.Airflow,
});

const FAILED = summary(1, LastRunStatus.Failed);
const SUCCEEDED = summary(2, LastRunStatus.Successful);

const serveSummaries = () => {
  const statuses: string[] = [];
  worker.use(
    http.get('/api/v1/pipelines/summary', ({ request }) => {
      const status = new URL(request.url).searchParams.get('status') ?? ALL;
      statuses.push(status);
      const rows = [FAILED, SUCCEEDED].filter(
        (row) => status === ALL || row.lastRunStatus === status
      );

      return HttpResponse.json({
        data: rows,
        paging: { total: TOTALS[status] },
      });
    }),
    http.get('/api/v1/pipelines/:fqn/status', ({ params }) =>
      HttpResponse.json({
        data:
          params.fqn === FAILED.pipelineFqn
            ? [
                {
                  executionStatus: StatusType.Failed,
                  timestamp: Date.now(),
                  error: { errorMessage: FAILURE_MESSAGE },
                },
              ]
            : [
                {
                  executionStatus: StatusType.Successful,
                  timestamp: Date.now(),
                },
              ],
        paging: { total: 1 },
      })
    )
  );

  return statuses;
};

const widget = () => widgetCell(PIPELINE_STATUS_KEY);

describe('Landing page pipeline status', suiteTimeout(150_000), () => {
  let statuses: string[];

  beforeEach(async () => {
    serveLandingPage();
    statuses = serveSummaries();
    await openLandingPage();

    await expect
      .element(widget().getByTestId(`topic-body-${TOPIC_KEY}`), {
        timeout: scaled(30_000),
      })
      .toBeVisible();
  }, scaled(90_000));

  test('counts each status chip from the server totals', async () => {
    for (const bucket of Object.keys(TOTALS)) {
      await expect
        .element(widget().getByTestId(`pipeline-status-filter-${bucket}-count`))
        .toHaveTextContent(String(TOTALS[bucket]));
    }

    await expect
      .element(widget().getByTestId(`topic-status-${TOPIC_KEY}`))
      .toHaveTextContent(String(TOTALS[LastRunStatus.Failed]));
    expect(new Set(statuses)).toEqual(new Set(Object.keys(TOTALS)));
  });

  test('lists a failed pipeline with why its last run failed', async () => {
    await userEvent.click(
      widget().getByTestId('pipeline-status-filter-Failed')
    );
    const row = widget().getByTestId(
      `pipeline-status-row-${FAILED.pipelineId}`
    );

    await expect.element(row).toBeVisible();
    await expect
      .element(
        widget().getByTestId(`pipeline-status-row-${SUCCEEDED.pipelineId}`)
      )
      .not.toBeInTheDocument();
    await expect
      .element(row.getByTestId('pipeline-status-label'))
      .toHaveTextContent('Failed');
    await expect
      .element(row.getByTestId('pipeline-status-error'))
      .toHaveTextContent(FAILURE_MESSAGE);

    const history = row.getByTestId('pipeline-run-history');

    await expect
      .poll(() => history.getByCSS('[data-status="failed"]').elements())
      .toHaveLength(1);
  });

  test('opens the pipelines view from the footer', async () => {
    await userEvent.click(widget().getByTestId(`topic-action-${TOPIC_KEY}`));

    await expect
      .poll(() => currentUrl().split('?')[0])
      .toBe('/explore/pipelines');
  });
});
