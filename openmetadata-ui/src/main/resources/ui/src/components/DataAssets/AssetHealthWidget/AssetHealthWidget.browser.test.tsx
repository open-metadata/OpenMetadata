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
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  ContractExecutionStatus,
  DataContract,
  EntityStatus,
} from '../../../generated/entity/data/dataContract';
import { Table } from '../../../generated/entity/data/table';
import { PipelineState } from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import {
  Severities,
  TestCaseResolutionStatus,
  TestCaseResolutionStatusTypes,
} from '../../../generated/tests/testCaseResolutionStatus';
import {
  entityConfig,
  mountEntityPage,
} from '../../../test/browser/entity-matrix/entityMatrix';
import { UNTOUCHED } from '../../../test/browser/fixtures/dataAssets';
import {
  CONTRACT_ID,
  serveDataContracts,
} from '../../../test/browser/fixtures/dataContracts';
import { ADMIN } from '../../../test/browser/fixtures/personas';
import { makeTable, TABLE_FQN } from '../../../test/browser/fixtures/table';
import { EMPTY_LIST, worker } from '../../../test/browser/msw';
import { currentUrl } from '../../../test/browser/renderWithApp';
import { suiteTimeout } from '../../../test/browser/timeouts';
import { OPEN_INCIDENT_STATUSES } from '../../DataQuality/DataQualityIndicator/DataQualityIndicator.utils';

const TEST_SUITE_ID = '5d1c7a4e-0000-4000-8000-0000000000a1';
const SERVICE = {
  id: '5d1c7a4e-0000-4000-8000-0000000000b1',
  type: 'databaseService',
  name: 'sample_data',
  fullyQualifiedName: 'sample_data',
};

const emptyTable = (): Table =>
  makeTable({ ...UNTOUCHED, service: SERVICE }) as Table;

/** A table with one test case whose latest result passed. */
const testedTable = (): Table =>
  makeTable({
    ...UNTOUCHED,
    service: SERVICE,
    testSuite: {
      id: TEST_SUITE_ID,
      type: 'testSuite',
      fullyQualifiedName: `${TABLE_FQN}.testSuite`,
    },
  }) as Table;

/**
 * The widget's reads: the table's test suite summary (one passing test), its
 * latest incidents (none) and its service's metadata pipeline (none).
 */
const serveHealth = (
  incidentsResponse: {
    data: TestCaseResolutionStatus[];
    paging: { total: number };
  } = EMPTY_LIST
) => {
  const summaries: URL[] = [];
  const incidents: URL[] = [];
  worker.use(
    http.get(
      '/api/v1/dataQuality/testSuites/executionSummary',
      ({ request }) => {
        const url = new URL(request.url);
        summaries.push(url);

        return HttpResponse.json(
          url.searchParams.get('testSuiteId') === TEST_SUITE_ID
            ? { total: 1, success: 1, failed: 0, aborted: 0, queued: 0 }
            : { total: 0, success: 0, failed: 0, aborted: 0, queued: 0 }
        );
      }
    ),
    http.get(
      '/api/v1/dataQuality/testCases/testCaseIncidentStatus',
      ({ request }) => {
        incidents.push(new URL(request.url));

        return HttpResponse.json(incidentsResponse);
      }
    )
  );

  return { summaries, incidents };
};

const TABLE_REF = {
  id: makeTable().id,
  type: 'table',
  fullyQualifiedName: TABLE_FQN,
};

/** A contract on the table, as an inherited one arrives before it has run: no latestResult. */
const unrunContract = (): DataContract =>
  ({
    id: CONTRACT_ID,
    name: 'schema_contract',
    fullyQualifiedName: `${TABLE_FQN}.dataContract_schema_contract`,
    entity: TABLE_REF,
    entityStatus: EntityStatus.Approved,
    inherited: true,
  } as DataContract);

const mountTable = async (
  make: () => Table,
  contract?: DataContract,
  incidentsResponse: {
    data: TestCaseResolutionStatus[];
    paging: { total: number };
  } = EMPTY_LIST
) => {
  const reads = serveHealth(incidentsResponse);
  if (contract) {
    serveDataContracts(TABLE_REF, contract);
  }
  const config = entityConfig('Table');
  await mountEntityPage(
    {
      ...config,
      make,
      serveExtras: (server) => {
        const child = config.serveExtras(server);
        // Like the server, return the test suite only when `fields` asks for
        // it, so the widget's status depends on the page requesting it.
        worker.use(
          http.get('/api/v1/tables/name/:fqn', ({ request }) => {
            const fields = (
              new URL(request.url).searchParams.get('fields') ?? ''
            ).split(',');
            const { testSuite, ...table } = server.current() as Table;

            return HttpResponse.json(
              fields.includes('testSuite') ? { ...table, testSuite } : table
            );
          })
        );

        return child;
      },
    },
    ADMIN
  );

  await expect.element(page.getByTestId('asset-health-widget')).toBeVisible();

  return reads;
};

const CATEGORIES = ['pipeline', 'dataQuality', 'dataObservability', 'contract'];

describe('Table page › Asset health widget', suiteTimeout(150_000), () => {
  test('renders all four category rows', async () => {
    await mountTable(testedTable);

    for (const category of CATEGORIES) {
      await expect
        .element(page.getByTestId(`asset-health-row-${category}`))
        .toBeVisible();
    }
  });

  test('offers setup for every category a table without tests lacks', async () => {
    const { summaries, incidents } = await mountTable(emptyTable);

    await expect
      .element(page.getByTestId('asset-health-cta-dataQuality'))
      .toHaveTextContent('Add tests');
    await expect
      .element(page.getByTestId('asset-health-cta-dataObservability'))
      .toHaveTextContent('Enable');
    await expect
      .element(page.getByTestId('asset-health-cta-contract'))
      .toHaveTextContent('Create');
    // No test suite, so nothing to summarise.
    expect(summaries).toEqual([]);
    expect(incidents).toEqual([]);
  });

  test('a configured test suite replaces the quality and observability setup with status', async () => {
    const { summaries, incidents } = await mountTable(testedTable);

    await expect
      .element(page.getByTestId('asset-health-row-dataQuality'))
      .toHaveTextContent('Passing');
    await expect
      .element(page.getByTestId('asset-health-row-dataObservability'))
      .toHaveTextContent('No anomalies');
    await expect
      .element(page.getByTestId('asset-health-cta-dataQuality'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('asset-health-cta-dataObservability'))
      .not.toBeInTheDocument();
    // The contract is still unset, so its setup stays.
    await expect
      .element(page.getByTestId('asset-health-cta-contract'))
      .toBeVisible();

    expect(summaries[0].searchParams.get('testSuiteId')).toBe(TEST_SUITE_ID);
    expect(incidents[0].searchParams.get('originEntityFQN')).toBe(TABLE_FQN);
    expect(incidents[0].searchParams.get('testCaseResolutionStatusType')).toBe(
      OPEN_INCIDENT_STATUSES
    );
  });

  test('badges the data observability row with the open-incident count from paging.total', async () => {
    const incidentsResponse = {
      data: [
        {
          testCaseResolutionStatusType: TestCaseResolutionStatusTypes.New,
          severity: Severities.Severity4,
        } as TestCaseResolutionStatus,
      ],
      paging: { total: 27 },
    };

    await mountTable(testedTable, undefined, incidentsResponse);

    await expect
      .element(page.getByTestId('asset-health-row-dataObservability'))
      .toHaveTextContent('27 anomaly(s)');
    await expect
      .element(page.getByTestId('asset-health-row-dataObservability'))
      .not.toHaveTextContent('No anomalies');
  });

  test('a contract that has not run yet shows Not run yet, not Create', async () => {
    await mountTable(emptyTable, unrunContract());

    await expect
      .element(page.getByTestId('asset-health-row-contract'))
      .toHaveTextContent('Not run yet');
    await expect
      .element(page.getByTestId('asset-health-row-contract'))
      .not.toHaveTextContent('No contract');
    await expect
      .element(page.getByTestId('asset-health-cta-contract'))
      .not.toBeInTheDocument();
  });

  test('a contract that has run shows its result', async () => {
    await mountTable(emptyTable, {
      ...unrunContract(),
      latestResult: {
        status: ContractExecutionStatus.Success,
        timestamp: 1_767_225_600_000,
      },
    });

    await expect
      .element(page.getByTestId('asset-health-row-contract'))
      .toHaveTextContent('Passing');
    await expect
      .element(page.getByTestId('asset-health-cta-contract'))
      .not.toBeInTheDocument();
  });

  test('surfaces a failing metadata pipeline even when a healthy one sorts first', async () => {
    // Regression: the widget used to read only data[0] (alphabetically-first
    // pipeline), so a failing second pipeline was hidden behind a healthy first.
    worker.use(
      http.get('/api/v1/services/ingestionPipelines', () =>
        HttpResponse.json({
          data: [
            {
              id: 'pipe-a',
              name: 'a_metadata',
              fullyQualifiedName: 'sample_data.a_metadata',
              pipelineStatuses: [
                { startDate: 100, pipelineState: PipelineState.Success },
              ],
            },
            {
              id: 'pipe-b',
              name: 'b_metadata',
              fullyQualifiedName: 'sample_data.b_metadata',
              pipelineStatuses: [
                { startDate: 200, pipelineState: PipelineState.Failed },
              ],
            },
          ],
          paging: { total: 2 },
        })
      )
    );

    await mountTable(testedTable);

    await expect
      .element(page.getByTestId('asset-health-row-pipeline'))
      .toHaveTextContent('Failed');
    await expect
      .element(page.getByTestId('asset-health-row-pipeline'))
      .not.toHaveTextContent('Healthy');
    await expect
      .element(page.getByTestId('asset-health-cta-pipeline'))
      .not.toBeInTheDocument();
  });

  for (const cta of [
    { name: 'Add tests', category: 'dataQuality', tab: 'profiler' },
    {
      name: 'Enable observability',
      category: 'dataObservability',
      tab: 'profiler',
    },
    { name: 'Create contract', category: 'contract', tab: 'contract' },
  ]) {
    test(`${cta.name} opens the ${cta.tab} tab`, async () => {
      // The opened tab fetches its own data (the profiler tab asks for profiles
      // and the incident report). Answer those so the test does not fail on
      // requests that land before teardown, which on a slow runner they do.
      const base = `/api/v1/tables/${TABLE_FQN}`;
      worker.use(
        http.get(`${base}/tableProfile`, () => HttpResponse.json(EMPTY_LIST)),
        http.get(`${base}/systemProfile`, () => HttpResponse.json(EMPTY_LIST)),
        http.get(`${base}/tableProfile/latest`, () =>
          HttpResponse.json(makeTable(UNTOUCHED))
        ),
        http.get('/api/v1/dataQuality/testSuites/dataQualityReport', () =>
          HttpResponse.json({ data: [], metadata: { dimensions: [] } })
        )
      );
      await mountTable(emptyTable);

      await userEvent.click(
        page.getByTestId(`asset-health-cta-${cta.category}`)
      );

      await expect.poll(currentUrl).toBe(`/table/${TABLE_FQN}/${cta.tab}`);
    });
  }
});
