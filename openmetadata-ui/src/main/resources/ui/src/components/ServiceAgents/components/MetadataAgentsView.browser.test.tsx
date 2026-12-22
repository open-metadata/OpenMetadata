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

import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ServiceCategory } from '../../../enums/service.enum';
import { DatabaseServiceType } from '../../../generated/entity/services/databaseService';
import {
  IngestionPipeline,
  PipelineState,
  PipelineType,
} from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { UsePagingInterface } from '../../../hooks/paging/usePaging';
import { worker } from '../../../test/browser/msw';
import { networkIdle } from '../../../test/browser/network';
import { renderWithApp } from '../../../test/browser/renderWithApp';
import { suiteTimeout } from '../../../test/browser/timeouts';
import { Agent } from '../AgentsPage.interface';
import { mapPipelineToAgent } from '../utils/agentsDataMapper';
import MetadataAgentsView from './MetadataAgentsView.component';

const pipeline = (state: PipelineState, total?: number): IngestionPipeline => ({
  id: '00000000-0000-4000-8000-000000000001',
  airflowConfig: {},
  sourceConfig: {},
  name: 'classification',
  fullyQualifiedName: 'recovery.classification',
  pipelineType: PipelineType.AutoClassification,
  service: {
    id: '00000000-0000-4000-8000-000000000002',
    type: 'databaseService',
  },
  pipelineStatuses: [
    {
      runId: '00000000-0000-4000-8000-000000000003',
      pipelineState: state,
      status: [
        {
          name: 'Source',
          records: 100,
          progress: { Table: { processed: 98, total } },
        },
        { name: 'Sampler', records: 98, errors: 2 },
      ],
    },
  ],
});

const pagingInfo: UsePagingInterface = {
  paging: { total: 1 },
  handlePagingChange: () => undefined,
  currentPage: 1,
  handlePageChange: () => undefined,
  pageSize: 15,
  handlePageSizeChange: () => undefined,
  showPagination: false,
  pagingCursor: {},
};

const mount = (input: IngestionPipeline, fields: Partial<Agent> = {}) =>
  renderWithApp(
    <MetadataAgentsView
      agents={[{ ...mapPipelineToAgent(input), ...fields }]}
      ingestionPipelineList={[input]}
      pagingInfo={pagingInfo}
      serviceCategory={ServiceCategory.DATABASE_SERVICES}
      serviceDetails={{
        id: '00000000-0000-4000-8000-000000000002',
        name: 'recovery',
        serviceType: DatabaseServiceType.Postgres,
      }}
      serviceName="recovery"
      showAddAgent={false}
      onRefresh={() => undefined}
    />,
    { url: '/recovery', path: '/recovery' }
  );

describe('Auto Classification recovery reporting', suiteTimeout(90_000), () => {
  it.each(['hover', 'keyboard'])(
    'explains recovered tables on %s',
    async (interaction) => {
      worker.use(
        http.get('/api/v1/permissions/ingestionPipeline/name/:fqn', () =>
          HttpResponse.json({ permissions: [] })
        )
      );
      mount(pipeline(PipelineState.Running, 100), { restored: 90 });

      await expect
        .element(page.getByTestId('agent-assets-metric'))
        .toHaveTextContent('98');
      await expect
        .element(page.getByTestId('agent-assets-metric'))
        .toHaveTextContent('Tables');
      await expect
        .element(page.getByTestId('agent-recovered-metric'))
        .toHaveTextContent(/^90\s*recovered$/);

      const trigger = page.getByRole('button', {
        name: 'recovered',
        exact: true,
      });

      await expect.element(trigger).toHaveAccessibleName('recovered');

      await networkIdle();
      if (interaction === 'hover') {
        await page.getByTestId('agent-assets-metric').hover();
        await trigger.hover();
      } else {
        trigger.element().focus();
        await userEvent.tab({ shift: true });
        await userEvent.tab();

        await expect.element(trigger).toHaveFocus();
      }

      await expect
        .element(page.getByRole('tooltip'))
        .toHaveTextContent(
          'Previously completed tables are skipped and included in the classified total.'
        );
      await expect
        .element(page.getByRole('tooltip'))
        .toHaveTextContent('Progress may temporarily appear lower');
    },
    20_000
  );

  it('keeps restored tables visible with an unknown inventory and no percentage', async () => {
    worker.use(
      http.get('/api/v1/permissions/ingestionPipeline/name/:fqn', () =>
        HttpResponse.json({ permissions: [] })
      )
    );
    mount(pipeline(PipelineState.Running));

    await expect
      .element(page.getByTestId('agent-assets-metric'))
      .toHaveTextContent('98');
    await expect
      .element(page.getByTestId('agent-progress-bar'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('agent-errors-metric'))
      .toHaveTextContent('2');
  });

  it('shows completed tables on the card and preserves partial success in fetched history', async () => {
    const input = pipeline(PipelineState.PartialSuccess, 100);
    const requested: URL[] = [];
    worker.use(
      http.get('/api/v1/permissions/ingestionPipeline/name/:fqn', () =>
        HttpResponse.json({ permissions: [] })
      ),
      http.get(
        '/api/v1/services/ingestionPipelines/:fqn/pipelineStatus',
        ({ request }) => {
          requested.push(new URL(request.url));

          return HttpResponse.json({
            data: input.pipelineStatuses,
            paging: { total: 1 },
          });
        }
      )
    );
    mount(input);

    await expect
      .element(page.getByTestId('pipeline-status'))
      .toHaveTextContent(/^Success$/);
    await expect
      .element(page.getByTestId('diagnose-button'))
      .not.toBeInTheDocument();
    await expect.element(page.getByText('98', { exact: true })).toBeVisible();

    await page.getByTestId('view-run-history-button').click();

    await expect
      .element(page.getByTestId('selected-run-status'))
      .toHaveTextContent('Partial Success');
    await expect
      .element(page.getByTestId('run-stat-processed'))
      .toHaveTextContent('98');
    await expect
      .element(page.getByTestId('run-stat-errors'))
      .toHaveTextContent('2');
    await expect
      .element(page.getByTestId('run-steps-card'))
      .toHaveTextContent('100');
    expect(requested).toHaveLength(1);
    expect(requested[0].searchParams.get('limit')).toBe('10');
  });
});
