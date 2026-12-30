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
import { Page } from '@playwright/test';
import { migratedTo } from '../../constant/migration';
import { MetricClass } from '../../support/entity/MetricClass';
import { Glossary } from '../../support/glossary/Glossary';
import { GlossaryTerm } from '../../support/glossary/GlossaryTerm';
import { TagClass } from '../../support/tag/TagClass';
import { performAdminLogin } from '../../utils/admin';
import { settleAll } from '../../utils/apiResponse';
import { uuid } from '../../utils/common';
import { waitForSearchIndexed } from '../../utils/polling';
import { waitForAggregation } from '../../utils/searchAggregation';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';
import { expect, test } from '../fixtures/pages';

type QuickFilter = { label: string; field: string };

const TAG_FILTER: QuickFilter = { label: 'Tags', field: 'classificationTags' };
const GLOSSARY_FILTER: QuickFilter = {
  label: 'Glossary Terms',
  field: 'glossaryTags',
};

const tagLabel = (tagFQN: string, source: string) => ({
  tagFQN,
  source,
  labelType: 'Manual',
  state: 'Confirmed',
});

const createMetric = (name: string) => {
  const metric = new MetricClass();
  metric.entity.name = name;
  metric.entity.displayName = name;

  return metric;
};

const metricRow = (page: Page, metric: MetricClass) =>
  page.getByText(metric.entity.name, { exact: true });

test.describe(
  'Metric list - quick filters',
  { tag: ['@Features', '@Governance'] },
  () => {
    // Rebuilt at the top of beforeAll: a retry re-runs the hook in the same
    // worker, and reusing names fixed at module load would answer 409.
    let suffix: string;
    let tag: TagClass;
    let glossary: Glossary;
    let glossaryTerm: GlossaryTerm;
    let taggedMetric: MetricClass;
    let glossaryMetric: MetricClass;

    // Both metrics share the suffix, so searching it scopes the list to them;
    // the seeded demo metrics would otherwise push them off the first page.
    const openScopedMetricList = async (page: Page) => {
      await page.goto('/metrics');
      await page.getByTestId('metric-search').getByRole('textbox').fill(suffix);
      await expect(metricRow(page, taggedMetric)).toBeVisible();
      await expect(metricRow(page, glossaryMetric)).toBeVisible();
    };

    // Aggregation buckets are lowercased by the index normalizer, so the
    // option key is read from the response rather than derived from the entity.
    const applyQuickFilter = async (
      page: Page,
      filter: QuickFilter,
      searchText: string
    ) => {
      await page.getByTestId(`search-dropdown-${filter.label}`).click();
      const menu = page.getByTestId('drop-down-menu');
      await expect(menu).toBeVisible();

      const aggregateResponse = waitForAggregation(page, {
        field: filter.field,
        value: searchText,
      });
      await menu.getByTestId('search-input').fill(searchText);
      const response = await aggregateResponse;

      expect(response.status()).toBe(200);

      const body = await response.json();
      const buckets: Array<{ key: string }> =
        body?.aggregations?.[`sterms#${filter.field}`]?.buckets ?? [];
      const optionKey =
        buckets.find((bucket) => bucket.key.includes(searchText.toLowerCase()))
          ?.key ?? '';

      expect(optionKey, `${filter.field} bucket for "${searchText}"`).not.toBe(
        ''
      );

      const option = menu.getByTestId(optionKey);
      await option.click();
      await expect(option).toHaveAttribute('aria-checked', 'true');

      const filteredResponse = waitForResponseWithStatus(
        page,
        (res) =>
          res.url().includes('/api/v1/search/query') &&
          res.request().method() === 'GET' &&
          // Glossary FQNs carry quotes, which the query filter JSON escapes.
          (new URL(res.url()).searchParams.get('query_filter') ?? '').includes(
            JSON.stringify(optionKey)
          ),
        200
      );
      await page.getByTestId('update-btn').click();
      await filteredResponse;
    };

    test.beforeAll('Create tagged metrics', async ({ browser }) => {
      suffix = uuid();
      tag = new TagClass({ classification: 'PersonalData' });
      glossary = new Glossary(`PW Metric Filter Glossary ${suffix}`);
      glossaryTerm = new GlossaryTerm(glossary);
      taggedMetric = createMetric(`pw-metric-filter-tagged-${suffix}`);
      glossaryMetric = createMetric(`pw-metric-filter-glossary-${suffix}`);

      const { apiContext, afterAction } = await performAdminLogin(browser);

      await settleAll([
        tag.create(apiContext),
        glossary.create(apiContext),
        taggedMetric.create(apiContext),
        glossaryMetric.create(apiContext),
      ]);
      await glossaryTerm.create(apiContext);

      await settleAll([
        taggedMetric.patch({
          apiContext,
          patchData: [
            {
              op: 'add',
              path: '/tags',
              value: [
                tagLabel(tag.responseData.fullyQualifiedName, 'Classification'),
              ],
            },
          ],
        }),
        glossaryMetric.patch({
          apiContext,
          patchData: [
            {
              op: 'add',
              path: '/tags',
              value: [
                tagLabel(
                  glossaryTerm.responseData.fullyQualifiedName,
                  'Glossary'
                ),
              ],
            },
          ],
        }),
      ]);

      await settleAll(
        [taggedMetric, glossaryMetric].map((metric) =>
          waitForSearchIndexed(
            apiContext,
            metric.entityResponseData.fullyQualifiedName,
            'metric',
            { minVersion: metric.entityResponseData.version }
          )
        )
      );

      await afterAction();
    });

    test.afterAll('Clean up', async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      await settleAll([
        taggedMetric.delete(apiContext),
        glossaryMetric.delete(apiContext),
      ]);
      await glossaryTerm.delete(apiContext);
      await settleAll([glossary.delete(apiContext), tag.delete(apiContext)]);

      await afterAction();
    });

    test(
      'Tags filter narrows the list and clearing it restores the list',
      migratedTo.browser(
        'src/test/browser/metrics/MetricListFilters.browser.test.tsx'
      ),
      async ({ page }) => {
        await test.step('Open the metric list scoped to this spec', async () => {
          await openScopedMetricList(page);
          await expect(page.getByTestId('bulk-edit-metric')).toBeVisible();
        });

        await test.step('Apply the Tags filter', async () => {
          await applyQuickFilter(page, TAG_FILTER, tag.responseData.name);
        });

        await test.step('Only the tagged metric remains', async () => {
          await expect(metricRow(page, taggedMetric)).toBeVisible();
          await expect(metricRow(page, glossaryMetric)).toBeHidden();
          await expect(
            page.getByTestId(`filter-chip-${TAG_FILTER.field}`)
          ).toBeVisible();
          // Bulk edit's filtered scope cannot honour quick filters.
          await expect(page.getByTestId('bulk-edit-metric')).toBeHidden();
        });

        await test.step('Clearing the filters restores both metrics', async () => {
          await page.getByTestId('clear-all-filters').click();

          await expect(metricRow(page, glossaryMetric)).toBeVisible();
          await expect(metricRow(page, taggedMetric)).toBeVisible();
          await expect(
            page.getByTestId(`filter-chip-${TAG_FILTER.field}`)
          ).toBeHidden();
          await expect(page.getByTestId('bulk-edit-metric')).toBeVisible();
        });
      }
    );

    test(
      'Glossary Terms filter narrows the list',
      migratedTo.browser(
        'src/test/browser/metrics/MetricListFilters.browser.test.tsx'
      ),
      async ({ page }) => {
        await test.step('Open the metric list scoped to this spec', async () => {
          await openScopedMetricList(page);
        });

        await test.step('Apply the Glossary Terms filter', async () => {
          await applyQuickFilter(
            page,
            GLOSSARY_FILTER,
            glossaryTerm.responseData.name
          );
        });

        await test.step('Only the glossary-tagged metric remains', async () => {
          await expect(metricRow(page, glossaryMetric)).toBeVisible();
          await expect(metricRow(page, taggedMetric)).toBeHidden();
          await expect(
            page.getByTestId(`filter-chip-${GLOSSARY_FILTER.field}`)
          ).toBeVisible();
        });
      }
    );
  }
);
