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
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import type { Metric } from '../../../generated/entity/data/metric';
import {
  Language,
  MetricGranularity,
  MetricType,
  UnitOfMeasurement,
} from '../../../generated/entity/data/metric';
import {
  entityConfig,
  EntityLike,
  mountEntityPage,
  PageConfig,
  pickSelectOption,
  saveDescription,
} from '../../../test/browser/entity-matrix/entityMatrix';
import { named } from '../../../test/browser/fixtures/entities';
import { serveSearch } from '../../../test/browser/fixtures/paging';
import { ADMIN } from '../../../test/browser/fixtures/personas';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const metricConfig = entityConfig('Metric');

const SEMANTIC_METRIC: PageConfig = {
  ...metricConfig,
  make: () =>
    ({
      ...metricConfig.make(),
      dimensions: [
        { name: 'order_date', type: 'TIME', expression: 'o.created_at' },
        { name: 'region', type: 'CATEGORICAL', description: 'Sales region' },
      ],
      measures: [
        { name: 'engagements', aggregation: 'SUM', expression: 'e.count' },
      ],
    } as Metric as EntityLike),
};

describe(
  'Metric details: dimensions and measures',
  suiteTimeout(90_000),
  () => {
    test(
      'shows both cards on the Overview tab and saves a dimension description',
      async () => {
        const { server } = await mountEntityPage(SEMANTIC_METRIC, ADMIN);
        const dimensions = page.getByTestId('metric-dimensions-widget');
        const measures = page.getByTestId('metric-measures-widget');

        await expect.element(dimensions).toBeVisible();
        await expect
          .element(dimensions.getByTestId('semantic-list-count'))
          .toHaveTextContent('2');
        await expect
          .element(page.getByTestId('semantic-item-badge-order_date'))
          .toHaveTextContent('TIME');
        await expect
          .element(measures.getByTestId('semantic-item-engagements'))
          .toHaveTextContent('e.count');
        await expect
          .element(page.getByTestId('semantic-item-badge-engagements'))
          .toHaveTextContent('SUM');

        await saveDescription(
          page.getByTestId('edit-description-order_date'),
          'Order day'
        );

        await expect
          .element(page.getByTestId('semantic-item-order_date'))
          .toHaveTextContent('Order day');
        expect(
          (server.current() as Metric).dimensions?.map((d) => d.description)
        ).toEqual(['<p>Order day</p>', 'Sales region']);
        expect(server.patches.flat().map(({ path }) => path)).toEqual([
          '/dimensions/0/description',
        ]);
      },
      scaled(90_000)
    );
  }
);

const definitionDialog = () =>
  page.getByTestId('metric-definition-edit-dialog');

/** Opens the definition editor, picks `option` in each listed field and saves. */
const editDefinition = async (
  picks: Array<[field: string, option: string]>,
  code?: string
) => {
  await userEvent.click(page.getByTestId('metric-definition-edit'));

  await expect.element(definitionDialog()).toBeVisible();

  for (const [field, option] of picks) {
    await pickSelectOption(field, option);
  }
  if (code !== undefined) {
    await userEvent.fill(
      definitionDialog().getByRole('textbox', { name: 'Code' }),
      code
    );
  }
  await userEvent.click(page.getByTestId('metric-definition-save'));

  await expect.element(definitionDialog()).not.toBeInTheDocument();
};

const DEFINITION_FIELDS: Array<{
  name: string;
  select: string;
  shown: string;
  key: 'metricType' | 'unitOfMeasurement' | 'granularity';
  first: [label: string, value: string];
  last: [label: string, value: string];
}> = [
  {
    name: 'metric type',
    select: 'metric-definition-type-select',
    shown: 'metric-definition-type',
    key: 'metricType',
    first: ['Count', MetricType.Count],
    last: ['Sum', MetricType.Sum],
  },
  {
    name: 'unit of measurement',
    select: 'metric-definition-unit-select',
    shown: 'metric-definition-unit',
    key: 'unitOfMeasurement',
    first: ['Dollars', UnitOfMeasurement.Dollars],
    last: ['Count', UnitOfMeasurement.Count],
  },
  {
    name: 'granularity',
    select: 'metric-definition-granularity-select',
    shown: 'metric-definition-granularity',
    key: 'granularity',
    first: ['Quarter', MetricGranularity.Quarter],
    last: ['Month', MetricGranularity.Month],
  },
];

describe('Metric details: definition', suiteTimeout(180_000), () => {
  test.each(DEFINITION_FIELDS)(
    'sets, clears and resets the $name',
    async ({ select, shown, key, first, last }) => {
      const { server } = await mountEntityPage(metricConfig, ADMIN);
      const value = () => (server.current() as Metric)[key];
      const display = page.getByTestId(shown);

      await editDefinition([[select, first[0]]]);

      await expect.element(display).toHaveTextContent(first[0]);
      expect(value()).toBe(first[1]);

      await editDefinition([[select, 'None']]);

      await expect.element(display).toHaveTextContent('- -');
      expect(value()).toBeUndefined();

      await editDefinition([[select, last[0]]]);

      await expect.element(display).toHaveTextContent(last[0]);
      expect(value()).toBe(last[1]);
    },
    scaled(90_000)
  );

  test(
    'saves the expression language and code, then switches the language',
    async () => {
      const { server } = await mountEntityPage(metricConfig, ADMIN);
      const expression = () => (server.current() as Metric).metricExpression;

      await editDefinition(
        [['metric-definition-language-select', 'JavaScript']],
        'SUM(sales)'
      );

      await expect
        .element(page.getByTestId('metric-expression-language'))
        .toHaveTextContent(/^JavaScript$/);
      await expect
        .element(page.getByTestId('metric-expression-code'))
        .toHaveTextContent('SUM(sales)');
      expect(expression()).toEqual({
        language: Language.JavaScript,
        code: 'SUM(sales)',
      });

      await editDefinition([['metric-definition-language-select', 'SQL']]);

      await expect
        .element(page.getByTestId('metric-expression-language'))
        .toHaveTextContent(/^SQL$/);
      expect(expression()).toEqual({
        language: Language.SQL,
        code: 'SUM(sales)',
      });
    },
    scaled(90_000)
  );
});

const RELATED = [named('metric', 2), named('metric', 3)].map((metric) => ({
  ...metric,
  entityType: 'metric',
}));

const relatedForm = () => page.getByTestId('related-metric-form');

const relatedBox = (metric: (typeof RELATED)[number]) =>
  relatedForm().getByRole('checkbox', {
    name: metric.displayName,
    exact: true,
  });

/** Clicks a metric's checkbox label: the input itself is visually hidden. */
const toggleRelated = (metric: (typeof RELATED)[number]) =>
  userEvent.click(relatedForm().getByText(metric.displayName, { exact: true }));

/**
 * Searches the related-metrics form by name. The form lists every metric
 * before a search, so wait for the search itself to be sent.
 */
const findRelated = async (
  metric: (typeof RELATED)[number],
  searches: URL[]
) => {
  await userEvent.fill(
    relatedForm().getByPlaceholder('Search Related Metrics'),
    metric.name
  );

  await expect
    .poll(() => searches.map((url) => url.searchParams.get('q') ?? ''))
    .toContainEqual(expect.stringContaining(metric.name));
  await expect.element(relatedBox(metric)).toBeVisible();
};

describe('Metric details: related metrics', suiteTimeout(120_000), () => {
  test(
    'adds a related metric, then replaces it with another',
    async () => {
      const { server } = await mountEntityPage(metricConfig, ADMIN);
      // After the mount, so it answers before the page's default search mock.
      const searches = serveSearch('metric', RELATED);
      const related = () =>
        (server.current() as Metric).relatedMetrics?.map(({ id }) => id);
      const [first, second] = RELATED;

      await userEvent.click(page.getByTestId('add-related-metrics-container'));
      await findRelated(first, searches);
      await toggleRelated(first);

      await expect.element(relatedBox(first)).toBeChecked();

      await userEvent.click(relatedForm().getByTestId('saveRelatedMetrics'));

      await expect
        .element(
          page
            .getByTestId('metric-entity-list-body')
            .getByTestId(first.displayName)
        )
        .toBeVisible();
      expect(related()).toEqual([first.id]);

      await userEvent.click(page.getByTestId('edit-related-metrics'));
      await findRelated(second, searches);
      await toggleRelated(second);

      // The saved metric stays listed, selected, whatever the search.
      await expect.element(relatedBox(first)).toBeChecked();

      await toggleRelated(first);

      await expect.element(relatedBox(first)).not.toBeChecked();
      await expect.element(relatedBox(second)).toBeChecked();

      await userEvent.click(relatedForm().getByTestId('saveRelatedMetrics'));

      const list = page.getByTestId('metric-entity-list-body');

      await expect.element(list.getByTestId(second.displayName)).toBeVisible();
      await expect
        .element(list.getByTestId(first.displayName))
        .not.toBeInTheDocument();
      expect(related()).toEqual([second.id]);
    },
    scaled(90_000)
  );
});

const DEFINED_METRIC: PageConfig = {
  ...metricConfig,
  make: () =>
    ({
      ...metricConfig.make(),
      metricExpression: { language: Language.SQL, code: 'SUM(revenue)' },
    } as Metric as EntityLike),
};

describe('Metric details: definition', suiteTimeout(90_000), () => {
  test(
    'edits the definition from Overview and shows the saved expression',
    async () => {
      const { server } = await mountEntityPage(DEFINED_METRIC, ADMIN);
      const card = page.getByTestId('metric-definition-card');
      const dialog = page.getByTestId('metric-definition-edit-dialog');

      await expect.element(card).toHaveTextContent('SUM(revenue)');

      await userEvent.click(page.getByTestId('metric-definition-edit'));
      await userEvent.fill(
        dialog.getByRole('textbox', { name: /Code/ }),
        'SUM(governed_revenue)'
      );
      await userEvent.click(page.getByTestId('metric-definition-save'));

      await expect.element(dialog).not.toBeInTheDocument();
      await expect.element(card).toHaveTextContent('SUM(governed_revenue)');
      expect(server.patches).toEqual([
        [
          {
            op: 'replace',
            path: '/metricExpression/code',
            value: 'SUM(governed_revenue)',
          },
        ],
      ]);
    },
    scaled(90_000)
  );
});
