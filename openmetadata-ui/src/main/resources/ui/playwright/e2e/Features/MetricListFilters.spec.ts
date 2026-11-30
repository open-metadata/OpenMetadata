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
import { expect, Page, test } from '@playwright/test';
import { MetricClass } from '../../support/entity/MetricClass';
import { Glossary } from '../../support/glossary/Glossary';
import { GlossaryTerm } from '../../support/glossary/GlossaryTerm';
import { TagClass } from '../../support/tag/TagClass';
import { createNewPage, redirectToHomePage, uuid } from '../../utils/common';
import { clickUpdateButtonIfVisible } from '../../utils/explore';
import { waitForSearchIndexed } from '../../utils/polling';
import { waitForAggregation } from '../../utils/searchAggregation';

test.use({ storageState: 'playwright/.auth/admin.json' });

type QuickFilter = { label: string; field: string };

const TAG_FILTER: QuickFilter = { label: 'Tags', field: 'classificationTags' };
const GLOSSARY_FILTER: QuickFilter = {
  label: 'Glossary Terms',
  field: 'glossaryTags',
};

const suffix = uuid();
const tag = new TagClass({ classification: 'PersonalData' });
const glossary = new Glossary(`PW Metric Filter Glossary ${suffix}`);
const glossaryTerm = new GlossaryTerm(glossary);
const taggedMetric = new MetricClass();
const glossaryMetric = new MetricClass();

taggedMetric.entity.name = `pw-metric-filter-tagged-${suffix}`;
taggedMetric.entity.displayName = taggedMetric.entity.name;
glossaryMetric.entity.name = `pw-metric-filter-glossary-${suffix}`;
glossaryMetric.entity.displayName = glossaryMetric.entity.name;

const tagLabel = (tagFQN: string, source: string) => ({
  tagFQN,
  source,
  labelType: 'Manual',
  state: 'Confirmed',
});

// Both metrics share the suffix, so searching it keeps the list to just them
// (the seeded demo metrics would otherwise push them off the first page).
const openScopedMetricList = async (page: Page) => {
  await page.goto('/metrics');
  await page.getByTestId('metric-search').getByRole('textbox').fill(suffix);
  await expect(
    page.getByText(taggedMetric.entity.name, { exact: true })
  ).toBeVisible();
  await expect(
    page.getByText(glossaryMetric.entity.name, { exact: true })
  ).toBeVisible();
};

// Aggregation buckets are lowercased by the index normalizer, so the option
// key is read from the response rather than derived from the entity.
const applyQuickFilter = async (
  page: Page,
  filter: QuickFilter,
  searchText: string
) => {
  await page.getByTestId(`search-dropdown-${filter.label}`).click();
  const menu = page.getByTestId('drop-down-menu');
  await menu.waitFor({ state: 'visible' });

  const aggregateResponse = waitForAggregation(page, {
    field: filter.field,
    value: searchText,
  });
  await menu.getByTestId('search-input').fill(searchText);
  const body = await (await aggregateResponse).json();
  const buckets: Array<{ key: string }> =
    body?.aggregations?.[`sterms#${filter.field}`]?.buckets ?? [];
  const optionKey = buckets.find((bucket) =>
    bucket.key.includes(searchText.toLowerCase())
  )?.key;

  expect(optionKey, `${filter.field} bucket for "${searchText}"`).toBeTruthy();

  const filteredResponse = page.waitForResponse(
    (response) =>
      response.url().includes('/api/v1/search/query') &&
      (new URL(response.url()).searchParams.get('query_filter') ?? '').includes(
        // Glossary FQNs carry quotes, which the query filter JSON escapes.
        JSON.stringify(optionKey)
      )
  );
  await menu.getByTestId(optionKey as string).click();
  await clickUpdateButtonIfVisible(page);
  await filteredResponse;
};

test.describe('Metric list - quick filters', { tag: '@Governance' }, () => {
  test.beforeAll('Create tagged metrics', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    await tag.create(apiContext);
    await glossary.create(apiContext);
    await glossaryTerm.create(apiContext);
    await taggedMetric.create(apiContext);
    await glossaryMetric.create(apiContext);

    await taggedMetric.patch({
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
    });
    await glossaryMetric.patch({
      apiContext,
      patchData: [
        {
          op: 'add',
          path: '/tags',
          value: [
            tagLabel(glossaryTerm.responseData.fullyQualifiedName, 'Glossary'),
          ],
        },
      ],
    });

    for (const metric of [taggedMetric, glossaryMetric]) {
      await waitForSearchIndexed(
        apiContext,
        metric.entityResponseData.fullyQualifiedName,
        'metric',
        { minVersion: metric.entityResponseData.version }
      );
    }

    await afterAction();
  });

  test.afterAll('Clean up', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    await taggedMetric.delete(apiContext);
    await glossaryMetric.delete(apiContext);
    await glossary.delete(apiContext);
    await tag.delete(apiContext);

    await afterAction();
  });

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test('Tags filter narrows the list and clearing it restores the list', async ({
    page,
  }) => {
    await openScopedMetricList(page);

    await test.step('Apply the Tags filter', async () => {
      await applyQuickFilter(page, TAG_FILTER, tag.responseData.name);
    });

    await test.step('Only the tagged metric remains', async () => {
      await expect(
        page.getByText(taggedMetric.entity.name, { exact: true })
      ).toBeVisible();
      await expect(
        page.getByText(glossaryMetric.entity.name, { exact: true })
      ).toBeHidden();
      await expect(
        page.getByTestId(`filter-chip-${TAG_FILTER.field}`)
      ).toBeVisible();
      // Bulk edit's filtered scope cannot honour quick filters.
      await expect(page.getByTestId('bulk-edit-metric')).toBeHidden();
    });

    await test.step('Clearing the filter restores both metrics', async () => {
      await page.getByRole('button', { name: 'Clear all' }).click();

      await expect(
        page.getByTestId(`filter-chip-${TAG_FILTER.field}`)
      ).toBeHidden();
      await expect(
        page.getByText(glossaryMetric.entity.name, { exact: true })
      ).toBeVisible();
      await expect(
        page.getByText(taggedMetric.entity.name, { exact: true })
      ).toBeVisible();
    });
  });

  test('Glossary Terms filter narrows the list', async ({ page }) => {
    await openScopedMetricList(page);

    await applyQuickFilter(
      page,
      GLOSSARY_FILTER,
      glossaryTerm.responseData.name
    );

    await expect(
      page.getByText(glossaryMetric.entity.name, { exact: true })
    ).toBeVisible();
    await expect(
      page.getByText(taggedMetric.entity.name, { exact: true })
    ).toBeHidden();
  });
});
