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
 * Creating a metric with a unit of measurement from the list page, then
 * changing, removing and setting the unit again on the metric page. Replaces
 * playwright/e2e/Features/MetricCustomUnitFlow.spec.ts.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  MetricGranularity as DefaultGranularity,
  MetricType as DefaultType,
} from '../../../generated/api/configuration/appConfiguration';
import { CreateMetric } from '../../../generated/api/data/createMetric';
import {
  Language,
  Metric,
  MetricGranularity,
  MetricType,
  UnitOfMeasurement,
} from '../../../generated/entity/data/metric';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { queryClient } from '../../../queryClient';
import {
  entityConfig,
  pickSelectOption,
  servePickers,
} from '../entity-matrix/entityMatrix';
import { makeMetric } from '../fixtures/dataAssets';
import { serveEntity } from '../fixtures/entityPage';
import { ADMIN, servePersona } from '../fixtures/personas';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled } from '../timeouts';

const NAME = 'pw_unit_metric';
const CODE = 'SELECT SUM(amount) FROM sales';

/**
 * The list page (empty), the create drawer's intake lookups, and a POST that
 * stores the created metric where the metric page then reads and patches it.
 */
const serveCreateFlow = () => {
  const created: CreateMetric[] = [];
  servePickers();
  const server = serveEntity<Metric>('metrics', makeMetric());
  servePersona(ADMIN, () => server.current());
  entityConfig('Metric').serveExtras(server);
  worker.use(
    http.get('/api/v1/metrics/hierarchy', () =>
      HttpResponse.json({ data: [], paging: { offset: 0, total: 0 } })
    ),
    http.get('/api/v1/metrics/observability/summary', () =>
      HttpResponse.json([])
    ),
    http.get(
      '/api/v1/governance/intakeForms/entityType/metric',
      () => new HttpResponse(null, { status: 404 })
    ),
    http.get('/api/v1/metadata/types/name/metric/customProperties', () =>
      HttpResponse.json([])
    ),
    http.post('/api/v1/metrics', async ({ request }) => {
      const body = (await request.json()) as CreateMetric;
      created.push(body);
      const { parent: _parent, ...fields } = body;
      server.replace({
        ...makeMetric(),
        ...fields,
        fullyQualifiedName: body.name,
      } as Metric);

      return HttpResponse.json(server.current(), { status: 201 });
    })
  );

  return { created, server };
};

const unit = () => page.getByTestId('metric-definition-unit');

const setUnit = async (option: string) => {
  await userEvent.click(page.getByTestId('metric-definition-edit'));
  const dialog = page.getByTestId('metric-definition-edit-dialog');

  await expect.element(dialog).toBeVisible();

  await pickSelectOption('metric-definition-unit-select', option);
  await userEvent.click(page.getByTestId('metric-definition-save'));

  await expect.element(dialog).not.toBeInTheDocument();
};

describe('Metric unit of measurement', () => {
  beforeEach(() => {
    queryClient.clear();
  });

  test(
    'creates a metric with a unit, then changes, removes and sets the unit again',
    async () => {
      const { created, server } = serveCreateFlow();
      useApplicationStore.getState().setAppPreferences({
        metricSettings: {
          customUnits: ['kWh'],
          defaultUnit: 'kWh',
          defaultType: DefaultType.Count,
          defaultGranularity: DefaultGranularity.Month,
        },
      });
      await renderApp('/metrics');
      await userEvent.click(
        page.getByTestId('create-metric').first(),
        // The first mount loads the list page's lazy chunks.
        { timeout: scaled(60_000) }
      );

      await expect
        .element(page.getByTestId('add-metric-container'), {
          timeout: scaled(30_000),
        })
        .toBeVisible();

      await userEvent.click(page.getByTestId('create-button'));

      await expect.element(page.getByText('Name is required')).toBeVisible();
      expect(created).toEqual([]);

      await userEvent.fill(page.getByTestId('name'), NAME);
      await userEvent.fill(page.getByTestId('display-name'), NAME);
      await userEvent.fill(
        page.getByRole('textbox', { name: 'Description', exact: true }),
        `Test metric ${NAME}`
      );

      await expect
        .element(page.getByTestId('granularity-select'))
        .toHaveTextContent('Month');
      await expect
        .element(page.getByTestId('metric-type-select'))
        .toHaveTextContent('Count');

      await pickSelectOption('granularity-select', 'Quarter');
      await pickSelectOption('metric-type-select', 'Sum');

      await expect
        .element(page.getByTestId('unit-of-measurement-select'))
        .toHaveTextContent('kWh');

      await pickSelectOption('unit-of-measurement-select', 'Euros (EUR)');
      await userEvent.fill(
        page.getByTestId('metric-code').getByRole('textbox'),
        CODE
      );
      await userEvent.click(page.getByTestId('create-button'));

      await expect.poll(() => created).toHaveLength(1);
      expect(created[0]).toMatchObject({
        name: NAME,
        displayName: NAME,
        description: expect.stringContaining(`Test metric ${NAME}`),
        granularity: MetricGranularity.Quarter,
        metricType: MetricType.Sum,
        unitOfMeasurement: UnitOfMeasurement.Other,
        customUnitOfMeasurement: 'EUR',
        metricExpression: { code: CODE, language: Language.SQL },
      });
      await expect
        .element(page.getByTestId('entity-header-display-name'), {
          timeout: scaled(60_000),
        })
        .toHaveTextContent(NAME);
      await expect.element(unit()).toHaveTextContent('EUR');

      await setUnit('Dollars');

      await expect.element(unit()).toHaveTextContent('Dollars');
      expect(server.current().customUnitOfMeasurement).toBeUndefined();
      expect(server.patches).toHaveLength(1);
      expect(server.patches[0]).toContainEqual({
        op: 'replace',
        path: '/unitOfMeasurement',
        value: UnitOfMeasurement.Dollars,
      });

      await setUnit('None');

      await expect.element(unit()).toHaveTextContent('- -');
      expect(server.patches[1]).toContainEqual({
        op: 'remove',
        path: '/unitOfMeasurement',
      });
      expect(server.current().unitOfMeasurement).toBeUndefined();

      await setUnit('Percentage');

      await expect.element(unit()).toHaveTextContent('Percentage');
      expect(server.patches[2]).toContainEqual({
        op: 'add',
        path: '/unitOfMeasurement',
        value: UnitOfMeasurement.Percentage,
      });

      await setUnit('kWh');

      await expect.element(unit()).toHaveTextContent('kWh');
      expect((unit().element() as HTMLElement).innerText).toContain('kWh');
      expect(server.current()).toMatchObject({
        unitOfMeasurement: UnitOfMeasurement.Other,
        customUnitOfMeasurement: 'kWh',
      });

      await setUnit('Euros (EUR)');

      await expect.element(unit()).toHaveTextContent('EUR');
      expect(server.current().customUnitOfMeasurement).toBe('EUR');
    },
    scaled(120_000)
  );
});
