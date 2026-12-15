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
import { Language, type Metric } from '../../../generated/entity/data/metric';
import {
  entityConfig,
  EntityLike,
  mountEntityPage,
  PageConfig,
  saveDescription,
} from '../../../test/browser/entity-matrix/entityMatrix';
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
