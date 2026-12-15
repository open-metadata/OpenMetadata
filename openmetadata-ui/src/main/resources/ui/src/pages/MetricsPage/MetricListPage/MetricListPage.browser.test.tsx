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
 * Metrics list paging is offset based (/metrics/hierarchy) with its own
 * controls, so it does not use the shared cursor contract. Replaces
 * Pagination.spec.ts › "should test pagination on Metrics page".
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { PAGE_SIZE_BASE } from '../../../constants/constants';
import {
  CreateMetric,
  Language,
  MetricGranularity,
  MetricType,
  UnitOfMeasurement,
} from '../../../generated/api/data/createMetric';
import {
  Kind,
  MetricHierarchyItem,
} from '../../../generated/api/data/metricHierarchyItem';
import {
  entityConfig,
  servePickers,
} from '../../../test/browser/entity-matrix/entityMatrix';
import { many, named } from '../../../test/browser/fixtures/entities';
import { serveEntity } from '../../../test/browser/fixtures/entityPage';
import { ADMIN, servePersona } from '../../../test/browser/fixtures/personas';
import { worker } from '../../../test/browser/msw';
import { currentUrl, renderApp } from '../../../test/browser/renderWithApp';
import { scaled } from '../../../test/browser/timeouts';

const items: MetricHierarchyItem[] = many(45, (i) => ({
  kind: Kind.Metric,
  metric: named('metric', i),
}));

const serveHierarchy = () => {
  const calls: URL[] = [];
  worker.use(
    http.get('/api/v1/metrics/hierarchy', ({ request }) => {
      const url = new URL(request.url);
      calls.push(url);
      const offset = Number(url.searchParams.get('offset') ?? 0);
      const limit = Number(url.searchParams.get('limit') ?? PAGE_SIZE_BASE);

      return HttpResponse.json({
        data: items.slice(offset, offset + limit),
        paging: { offset, limit, total: items.length },
      });
    }),
    // Each visible row fetches its own health summary (one call per row).
    http.get('/api/v1/metrics/:id/observability', () => HttpResponse.json({}))
  );

  return calls;
};

describe('Metrics pagination', () => {
  test(
    `pages the hierarchy by offset, ${PAGE_SIZE_BASE} at a time`,
    async () => {
      const calls = serveHierarchy();
      await renderApp('/metrics');

      await expect
        .element(page.getByText('PW metric 01'), { timeout: scaled(60_000) })
        .toBeVisible();
      expect(calls[0].searchParams.get('limit')).toBe(`${PAGE_SIZE_BASE}`);
      expect(calls[0].searchParams.get('offset')).toBe('0');
      await expect
        .element(page.getByTestId('metric-page-previous'))
        .toBeDisabled();
      await expect.element(page.getByTestId('metric-page-next')).toBeEnabled();

      await userEvent.click(page.getByTestId('metric-page-next'));

      await expect
        .element(page.getByText(`PW metric ${PAGE_SIZE_BASE + 1}`))
        .toBeVisible();

      const last = calls[calls.length - 1];

      expect(last.searchParams.get('limit')).toBe(`${PAGE_SIZE_BASE}`);
      expect(last.searchParams.get('offset')).toBe(`${PAGE_SIZE_BASE}`);
      await expect
        .element(page.getByTestId('metric-page-previous'))
        .toBeEnabled();
      await expect
        .element(page.getByTestId('metric-page-indicator'))
        .toHaveTextContent(/2\s*of\s*3/);
    },
    scaled(90_000)
  );
});

/**
 * Picks `option` in a create-form select the way a keyboard user does: a
 * focused select chooses the option whose name is typed. Its popover is not
 * used because the drawer re-lays out while it opens, which detaches the
 * option under a pointer click.
 */
const pickFormOption = async (field: string, option: string) => {
  const trigger = page.getByTestId(field).getByRole('button');
  (trigger.element() as HTMLElement).focus();
  await userEvent.keyboard(option);

  await expect.element(trigger).toHaveTextContent(option);
};

const metricConfig = entityConfig('Metric');

describe('Metric creation', () => {
  test(
    'the list header leads to a form that requires a name and creates the metric',
    async () => {
      serveHierarchy();
      // The form's pickers search, and the new metric's page loads.
      servePickers();
      const server = serveEntity(metricConfig.endpoint, metricConfig.make(), {
        ...ADMIN.user,
        type: 'user',
      });
      servePersona(ADMIN, () => server.current());
      metricConfig.serveExtras(server);
      const created: CreateMetric[] = [];
      const createdMetric = () => ({
        ...metricConfig.make(),
        ...created[0],
        fullyQualifiedName: created[0].name,
      });
      worker.use(
        http.post('/api/v1/metrics', async ({ request }) => {
          created.push((await request.json()) as CreateMetric);

          return HttpResponse.json(createdMetric());
        }),
        http.get('/api/v1/metrics/name/:fqn', ({ params }) =>
          created.length && params.fqn === created[0].name
            ? HttpResponse.json(createdMetric())
            : undefined
        ),
        // The form's extras: no intake form, no custom properties.
        http.get(
          '/api/v1/governance/intakeForms/entityType/metric',
          () => new HttpResponse(null, { status: 404 })
        ),
        http.get('/api/v1/metadata/types/name/metric/customProperties', () =>
          HttpResponse.json([])
        )
      );
      await renderApp('/metrics', ADMIN.user);
      const header = page.getByTestId('metric-list-header');

      await expect
        .element(header.getByRole('heading', { name: 'Metrics' }), {
          timeout: scaled(60_000),
        })
        .toBeVisible();
      await expect
        .element(
          header.getByText(
            'Define and catalog standardized metrics across your organization.',
            { exact: true }
          )
        )
        .toBeVisible();

      await userEvent.click(page.getByTestId('create-metric'));
      await userEvent.click(page.getByTestId('create-button'));

      await expect.element(page.getByText('Name is required')).toBeVisible();
      expect(created).toHaveLength(0);

      await userEvent.fill(page.getByTestId('name'), 'pw_new_metric');
      await userEvent.fill(page.getByTestId('display-name'), 'PW new metric');
      await userEvent.fill(
        page.getByRole('textbox', { name: 'Description', exact: true }),
        'Total sales over the last quarter'
      );
      await pickFormOption('granularity-select', 'Quarter');
      await pickFormOption('metric-type-select', 'Sum');
      await pickFormOption('unit-of-measurement-select', 'Dollars');
      await pickFormOption('language-select', 'SQL');
      await userEvent.fill(
        page.getByTestId('metric-code').getByRole('textbox'),
        'SUM(sales)'
      );
      await userEvent.click(page.getByTestId('create-button'));

      await expect.poll(() => created).toHaveLength(1);
      expect(created[0]).toMatchObject({
        name: 'pw_new_metric',
        displayName: 'PW new metric',
        description: 'Total sales over the last quarter',
        granularity: MetricGranularity.Quarter,
        metricType: MetricType.Sum,
        unitOfMeasurement: UnitOfMeasurement.Dollars,
        metricExpression: { language: Language.SQL, code: 'SUM(sales)' },
      });
      await expect.poll(currentUrl).toBe('/metric/pw_new_metric');
      await expect
        .element(page.getByTestId('metric-definition-type'), {
          timeout: scaled(60_000),
        })
        .toHaveTextContent('Sum');
      await expect
        .element(page.getByTestId('metric-definition-unit'))
        .toHaveTextContent('Dollars');
      await expect
        .element(page.getByTestId('metric-definition-granularity'))
        .toHaveTextContent('Quarter');
    },
    scaled(90_000)
  );
});
