/*
 *  Copyright 2024 Collate.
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
import test, { APIRequestContext, expect } from '@playwright/test';
import { migratedTo } from '../../constant/migration';
import { SidebarItem } from '../../constant/sidebar';
import { DataProduct } from '../../support/domain/DataProduct';
import { Domain } from '../../support/domain/Domain';
import { MetricClass } from '../../support/entity/MetricClass';
import { DatabaseServiceClass } from '../../support/entity/service/DatabaseServiceClass';
import { TableClass } from '../../support/entity/TableClass';
import { TagClass } from '../../support/tag/TagClass';
import { UserClass } from '../../support/user/UserClass';
import {
  clickOutside,
  createNewPage,
  redirectToHomePage,
} from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import {
  clickUpdateButtonIfVisible,
  searchAndClickOnOption,
  selectNullOption,
} from '../../utils/explore';
import { waitForAggregation } from '../../utils/searchAggregation';
import { sidebarClick } from '../../utils/sidebar';

const QUICK_FILTERS_TEST =
  'src/test/browser/explore/ExploreQuickFilters.browser.test.tsx';
const RESULTS_TEST = 'src/test/browser/explore/ExploreResults.browser.test.tsx';

// use the admin user to login
test.use({ storageState: 'playwright/.auth/admin.json' });
test.describe.configure({ mode: 'default' });

const domain = new Domain();
const dataProduct = new DataProduct([domain]);
// Quick-filter assertions read table.serviceResponseData.name to
// resolve the service the filter selects — needs a unique service.
const table = new TableClass({ service: new DatabaseServiceClass() });
const tier = new TagClass({
  classification: 'Tier',
});
// Second tier tag — created but NOT assigned to any asset
const tierWithoutAsset = new TagClass({
  classification: 'Tier',
});
let user: UserClass;

// Adding an asset to a data product updates the asset's search document
// asynchronously, and the Data Products dropdown reads its options from that
// aggregation — so the option only exists once the table doc carries the link.
const waitForDataProductOnAsset = async (
  apiContext: APIRequestContext,
  assetFqn: string,
  dataProductName: string
) => {
  await expect
    .poll(
      async () => {
        const response = await apiContext.get(
          `/api/v1/search/query?q=${encodeURIComponent(
            `"${assetFqn}"`
          )}&index=table&from=0&size=1`
        );

        if (!response.ok()) {
          throw new Error(
            `HTTP ${response.status()} querying ${response.url()}`
          );
        }

        const data = await response.json();
        const dataProducts: { name?: string }[] =
          data?.hits?.hits?.[0]?._source?.dataProducts ?? [];

        return dataProducts.some((product) => product.name === dataProductName);
      },
      { timeout: 60_000, intervals: [1_000, 2_000, 5_000] }
    )
    .toBe(true);
};

test.beforeAll('Setup pre-requests', async ({ browser }) => {
  test.setTimeout(test.info().timeout * 3);

  const { apiContext, afterAction } = await createNewPage(browser);
  await table.create(apiContext);
  await domain.create(apiContext);
  await tier.create(apiContext);
  // Create second tier but do NOT assign it to any asset
  await tierWithoutAsset.create(apiContext);
  user = new UserClass();
  await user.create(apiContext);

  await table.patch({
    apiContext,
    patchData: [
      {
        op: 'add',
        value: {
          tagFQN: 'PersonalData.Personal',
        },
        path: '/tags/0',
      },
      {
        op: 'add',
        value: {
          tagFQN: tier.responseData.fullyQualifiedName,
        },
        path: '/tags/1',
      },
      {
        op: 'add',
        path: '/domains',
        value: [
          {
            id: domain.responseData.id,
            type: 'domain',
            name: domain.responseData.name,
            displayName: domain.responseData.displayName,
          },
        ],
      },
      {
        op: 'add',
        path: '/owners/0',
        value: { id: user.responseData.id, type: 'user' },
      },
    ],
  });

  // The data product is created after the table is patched with its domain so
  // the asset already belongs to the domain the data product lives in.
  await dataProduct.create(apiContext);
  await dataProduct.addAssets(apiContext, [
    { id: table.entityResponseData.id, type: 'table' },
  ]);
  await waitForDataProductOnAsset(
    apiContext,
    table.entityResponseData.fullyQualifiedName,
    dataProduct.data.name
  );

  await afterAction();
});

test.afterAll('Cleanup', async ({ browser }) => {
  const { apiContext, afterAction } = await createNewPage(browser);
  await dataProduct.delete(apiContext);
  await user.delete(apiContext);
  await afterAction();
});

test.beforeEach(async ({ page }) => {
  await redirectToHomePage(page);
  await sidebarClick(page, SidebarItem.EXPLORE);
  await waitForAllLoadersToDisappear(page);
});

test.describe('search dropdown quick filters - index readiness', () => {
  test(
    'search dropdown should work properly for quick filters',
    migratedTo.browser(QUICK_FILTERS_TEST),
    async ({ page }) => {
      const items = [
        {
          label: 'Domains',
          key: 'domains.displayName.keyword',
          value: domain.responseData.displayName,
        },
        { label: 'Tag', key: 'tags.tagFQN', value: 'PersonalData.Personal' },
      ];

      for (const filter of items) {
        await page.click(`[data-testid="search-dropdown-${filter.label}"]`);
        await searchAndClickOnOption(page, filter, true);

        const querySearchURL = `/api/v1/search/query?*index=dataAsset*query_filter=*should*${
          filter.key
        }*${(filter.value ?? '').replaceAll(' ', '+').toLowerCase()}*`;

        const updateButton = page.getByTestId('update-btn');
        if (await updateButton.isVisible().catch(() => false)) {
          const queryRes = page.waitForResponse(querySearchURL);
          await updateButton.click();
          await queryRes;
        } else {
          await waitForAllLoadersToDisappear(page);
        }
        await page.getByTestId('clear-all-chips').click();
      }
    }
  );
});

test(
  'should search for empty or null filters',
  migratedTo.browser(QUICK_FILTERS_TEST),
  async ({ page }) => {
    const items = [
      { label: 'Owners', key: 'ownerDisplayName' },
      { label: 'Tag', key: 'tags.tagFQN' },
      { label: 'Domains', key: 'domains.displayName.keyword' },
      {
        label: 'Data Products',
        key: 'dataProducts.displayName.keyword',
      },
      { label: 'Tier', key: 'tier.tagFQN' },
    ];

    for (const filter of items) {
      await selectNullOption(page, filter);
    }
  }
);

test(
  'should show correct count for tier filter options from aggregation',
  migratedTo.browser(QUICK_FILTERS_TEST),
  async ({ page }) => {
    // Read the expected counts from the aggregation the dropdown itself renders:
    // a separate API call is a second snapshot, and other workers tagging assets
    // with a tier in between shift the counts.
    const tierAggregation = waitForAggregation(page, {
      field: 'tier.tagFQN',
      value: null,
    });
    await page.getByTestId('search-dropdown-Tier').click();
    const data = await (await tierAggregation).json();
    await waitForAllLoadersToDisappear(page);
    const buckets: { key: string; doc_count: number }[] =
      data.aggregations['sterms#tier.tagFQN']?.buckets ?? [];

    expect(buckets.length).toBeGreaterThan(0);

    for (const bucket of buckets) {
      await expect(
        page.getByTestId(bucket.key).getByTestId('filter-count')
      ).toHaveText(bucket.doc_count.toLocaleString());
    }

    await clickOutside(page);
  }
);

test(
  'should search for multiple values along with null filters',
  migratedTo.browser(QUICK_FILTERS_TEST),
  async ({ page }) => {
    const items = [
      {
        label: 'Tag',
        key: 'tags.tagFQN',
        value: 'PersonalData.Personal',
      },
      {
        label: 'Domains',
        key: 'domains.displayName.keyword',
        value: domain.responseData.displayName,
      },
      {
        label: 'Tier',
        key: 'tier.tagFQN',
        value: tier.responseData.fullyQualifiedName,
      },
    ];

    for (const filter of items) {
      await selectNullOption(page, filter);
    }
  }
);

test(
  'should filter assets by data product',
  migratedTo.split(
    QUICK_FILTERS_TEST,
    'ExploreQuickFilterIT#assetAddedToADataProductIsFoundByTheDataProductFilter'
  ),
  async ({ page }) => {
    const filter = {
      label: 'Data Products',
      key: 'dataProducts.displayName.keyword',
      // addAssets overwrites responseData with the bulk-operation report, so the
      // display name is read from the create payload instead.
      value: dataProduct.data.displayName,
    };

    await page.click(`[data-testid="search-dropdown-${filter.label}"]`);
    await searchAndClickOnOption(page, filter, true);
    await clickUpdateButtonIfVisible(page);
    await waitForAllLoadersToDisappear(page);

    // The selection count renders as a badge beside the label now.
    await expect(page.getByTestId('filter-count-badge')).toHaveText('1');

    await expect(
      page.getByTestId(
        `table-data-card_${table.entityResponseData.fullyQualifiedName}`
      )
    ).toBeVisible();

    await page.getByTestId('clear-all-chips').click();
  }
);

test(
  'should persist quick filter on global search',
  migratedTo.browser(QUICK_FILTERS_TEST),
  async ({ page }) => {
    const items = [{ label: 'Owners', key: 'ownerDisplayName' }];

    for (const filter of items) {
      await selectNullOption(page, filter, false);
    }

    const waitForSearchResponse = page.waitForResponse(
      '/api/v1/search/query?q=*index=dataAsset*'
    );

    await page
      .getByTestId('searchBox')
      .fill(table.entityResponseData.fullyQualifiedName ?? '');
    await waitForSearchResponse;

    await clickOutside(page);

    // expect the quick filter to be persisted
    // The trigger shows its label with the selection count in a sibling badge,
    // rather than spelling it out as "Owners : (1)".
    await expect(page.getByTestId('search-dropdown-Owners')).toBeVisible();
    await expect(page.getByTestId('filter-count-badge')).toHaveText('1');

    await page.getByTestId('searchBox').click();
    await page.keyboard.down('Enter');

    // expect the quick filter to be persisted
    // The trigger shows its label with the selection count in a sibling badge,
    // rather than spelling it out as "Owners : (1)".
    await expect(page.getByTestId('search-dropdown-Owners')).toBeVisible();
    await expect(page.getByTestId('filter-count-badge')).toHaveText('1');
  }
);

test(
  'Filter by column entity type shows only column results',
  migratedTo.browser(QUICK_FILTERS_TEST),
  async ({ page }) => {
    await sidebarClick(page, SidebarItem.EXPLORE);

    await page.getByRole('button', { name: 'Data Assets' }).click();

    const columnRow = page
      .getByTestId('drop-down-menu')
      .getByTestId('tablecolumn');

    const dataAssetDropdownRequest = waitForAggregation(page, {
      field: 'entityType.keyword',
      value: 'tableColumn',
    });

    await page
      .getByTestId('drop-down-menu')
      .getByTestId('search-input')
      .fill('tableColumn');

    await dataAssetDropdownRequest;

    await columnRow.click();

    const updateButton = page.getByTestId('update-btn');
    if (await updateButton.isVisible().catch(() => false)) {
      // Legacy mode: apply, then reopen the dropdown to confirm persistence.
      await updateButton.click();
      await page.getByTestId('search-dropdown-Data Assets').click();
    }
    // Immediate-apply leaves the dropdown open with the row already selected.
    await expect(
      page.getByTestId('drop-down-menu').getByTestId('tablecolumn')
    ).toHaveAttribute('aria-checked', 'true');
    await expect(page.getByTestId('filter-count-badge')).toHaveText('1');
  }
);

test.describe('Tier filter - aggregation-based options', () => {
  test(
    'tier with assigned asset appears in dropdown, tier without asset does not',
    migratedTo.split(
      QUICK_FILTERS_TEST,
      'ExploreQuickFilterIT#aggregateBucketsOnlyAssignedValuesInTheirOriginalCasing'
    ),
    async ({ page }) => {
      await test.step('Open Tier filter dropdown', async () => {
        await page.getByTestId('search-dropdown-Tier').click();
        await waitForAllLoadersToDisappear(page);
      });

      await test.step('Search for tier with asset — it is visible in dropdown', async () => {
        const searchRes = waitForAggregation(page, {
          field: 'tier.tagFQN',
          value: tier.responseData.fullyQualifiedName,
        });
        await page
          .getByTestId('search-input')
          .fill(tier.responseData.fullyQualifiedName);
        await searchRes;

        await expect(
          page.getByTestId(tier.responseData.fullyQualifiedName.toLowerCase())
        ).toBeVisible();
      });

      await test.step('Search for tier without asset — it is not visible in dropdown', async () => {
        await page.getByTestId('search-input').clear();
        const searchRes = waitForAggregation(page, {
          field: 'tier.tagFQN',
          value: tierWithoutAsset.responseData.fullyQualifiedName,
        });
        await page
          .getByTestId('search-input')
          .fill(tierWithoutAsset.responseData.fullyQualifiedName);
        await searchRes;

        await expect(
          page.getByTestId(
            tierWithoutAsset.responseData.fullyQualifiedName.toLowerCase()
          )
        ).not.toBeVisible();

        await expect(page.getByText('No data available.')).toBeVisible();
      });

      await clickOutside(page);
    }
  );

  test(
    'selecting a tier filter shows only assets tagged with that tier',
    migratedTo.split(
      QUICK_FILTERS_TEST,
      'ExploreQuickFilterIT#oneFieldOrsItsValuesAndFieldsAndTogether'
    ),
    async ({ page }) => {
      await test.step('Open Tier filter dropdown and select the tier', async () => {
        await page.getByTestId('search-dropdown-Tier').click();
        await waitForAllLoadersToDisappear(page);

        const searchRes = waitForAggregation(page, {
          field: 'tier.tagFQN',
          value: tier.responseData.fullyQualifiedName,
        });
        await page
          .getByTestId('search-input')
          .fill(tier.responseData.fullyQualifiedName);
        await searchRes;

        await page
          .getByTestId(tier.responseData.fullyQualifiedName.toLowerCase())
          .click();
        await expect(
          page.getByTestId(tier.responseData.fullyQualifiedName.toLowerCase())
        ).toHaveAttribute('aria-checked', 'true');
      });

      await test.step('Apply filter and verify asset is visible in results', async () => {
        const updateButton = page.getByTestId('update-btn');
        if (await updateButton.isVisible().catch(() => false)) {
          const queryRes = page.waitForResponse(
            `/api/v1/search/query?*index=dataAsset*query_filter=*tier.tagFQN*`
          );
          await updateButton.click();
          await queryRes;
        }
        await waitForAllLoadersToDisappear(page);

        await expect(
          page.getByTestId(
            `table-data-card_${table.entityResponseData?.fullyQualifiedName}`
          )
        ).toBeVisible();
      });
    }
  );
});

test.describe('Filter persistence after bug fixes', () => {
  test(
    'explore tree sidebar selection is not cleared when a top dropdown filter is applied',
    migratedTo.browser(QUICK_FILTERS_TEST),
    async ({ page }) => {
      test.slow();

      await test.step('Click on Databases in the explore tree to select it', async () => {
        const treeSearchRes = page.waitForResponse(
          (resp) =>
            resp.url().includes('/api/v1/search/query') &&
            resp.url().includes('index=dataAsset')
        );
        await page.getByTestId('explore-tree-title-Databases').click();
        await treeSearchRes;
        await waitForAllLoadersToDisappear(page);
      });

      await test.step('Verify the Databases node is marked as selected', async () => {
        await expect(
          page.getByTestId('explore-tree').getByRole('row', { selected: true })
        ).toBeVisible();
      });

      await test.step('Apply Tag filter from top dropdown', async () => {
        await page.getByTestId('search-dropdown-Tag').click();
        await searchAndClickOnOption(
          page,
          { key: 'tags.tagFQN', label: 'Tag', value: 'PersonalData.Personal' },
          true
        );
        const updateButton = page.getByTestId('update-btn');
        if (await updateButton.isVisible().catch(() => false)) {
          const queryRes = page.waitForResponse(
            '/api/v1/search/query?*index=dataAsset*'
          );
          await updateButton.click();
          await queryRes;
        }
        await waitForAllLoadersToDisappear(page);
      });

      await test.step('Verify Databases node selection is still preserved after filter change', async () => {
        await expect(
          page.getByTestId('explore-tree').getByRole('row', { selected: true })
        ).toBeVisible();
      });
    }
  );

  test(
    'sort order is preserved in URL when explore tree node is clicked after applying a top dropdown filter',
    migratedTo.browser(QUICK_FILTERS_TEST),
    async ({ page }) => {
      test.slow();

      await test.step('Sort by fewest votes first (ascending)', async () => {
        await page.getByTestId('sorting-dropdown-label').click();
        const fewestVotesFirst = page.getByRole('menuitemradio', {
          name: 'Fewest votes first',
        });
        await expect(fewestVotesFirst).toBeVisible();
        const sortRes = page.waitForResponse(
          '/api/v1/search/query?*sort_field=totalVotes*sort_order=asc*'
        );
        await fewestVotesFirst.click();
        await sortRes;
        await waitForAllLoadersToDisappear(page);
      });

      await test.step('Apply Tag filter from top dropdown', async () => {
        await page.getByTestId('search-dropdown-Tag').click();
        await searchAndClickOnOption(
          page,
          { key: 'tags.tagFQN', label: 'Tag', value: 'PersonalData.Personal' },
          true
        );
        const updateButton = page.getByTestId('update-btn');
        if (await updateButton.isVisible().catch(() => false)) {
          const queryRes = page.waitForResponse(
            '/api/v1/search/query?*index=dataAsset*'
          );
          await updateButton.click();
          await queryRes;
        }
        await waitForAllLoadersToDisappear(page);
      });

      await test.step('Click on Databases in the explore tree', async () => {
        const treeSearchRes = page.waitForResponse(
          (resp) =>
            resp.url().includes('/api/v1/search/query') &&
            resp.url().includes('index=dataAsset')
        );
        await page.getByTestId('explore-tree-title-Databases').click();
        await treeSearchRes;
        await waitForAllLoadersToDisappear(page);
      });

      await test.step('Verify sort order is preserved in the URL after tree node click', async () => {
        await expect(page).toHaveURL(/sortOrder=asc/);
      });
    }
  );
});

test.describe('Quick filter options - proper casing from top_hits', () => {
  test(
    'domain filter option label uses original casing from _source',
    migratedTo.split(
      QUICK_FILTERS_TEST,
      'ExploreQuickFilterIT#aggregateBucketsOnlyAssignedValuesInTheirOriginalCasing'
    ),
    async ({ page }) => {
      const domainName = domain.responseData.displayName as string;

      await test.step('Open Domains filter and wait for aggregate response', async () => {
        const aggRes = waitForAggregation(page, {
          field: 'domains.displayName.keyword',
          value: null,
        });
        await page.click('[data-testid="search-dropdown-Domains"]');
        await aggRes;
        await waitForAllLoadersToDisappear(page);
      });

      await test.step('Option label matches original casing, not lowercased bucket key', async () => {
        const searchRes = waitForAggregation(page, {
          field: 'domains.displayName.keyword',
          value: domainName,
        });
        await page.fill('[data-testid="search-input"]', domainName);
        await searchRes;

        // The rendered option text must match the original-cased displayName
        const optionEl = page.getByTestId(domainName.toLowerCase());

        await expect(optionEl).toBeVisible();
        await expect(optionEl).toContainText(domainName);
      });

      await clickOutside(page);
    }
  );

  test(
    'tier filter option label uses original casing from _source',
    migratedTo.split(
      QUICK_FILTERS_TEST,
      'ExploreQuickFilterIT#aggregateBucketsOnlyAssignedValuesInTheirOriginalCasing'
    ),
    async ({ page }) => {
      const tierFqn = tier.responseData.fullyQualifiedName as string;

      await test.step('Open Tier filter and wait for aggregate response', async () => {
        const aggRes = waitForAggregation(page, {
          field: 'tier.tagFQN',
          value: null,
        });
        await page.click('[data-testid="search-dropdown-Tier"]');
        await aggRes;
        await waitForAllLoadersToDisappear(page);
      });

      await test.step('Option label matches original FQN casing', async () => {
        const searchRes = waitForAggregation(page, {
          field: 'tier.tagFQN',
          value: tierFqn,
        });
        await page.fill('[data-testid="search-input"]', tierFqn);
        await searchRes;

        const optionEl = page.getByTestId(tierFqn.toLowerCase());

        await expect(optionEl).toBeVisible();
        // The option renders the tier name (FQN leaf) with its original casing
        await expect(optionEl).toContainText(tier.responseData.name as string);
      });

      await clickOutside(page);
    }
  );

  test(
    'tag filter option label uses original casing from _source',
    migratedTo.split(
      QUICK_FILTERS_TEST,
      'ExploreQuickFilterIT#aggregateBucketsOnlyAssignedValuesInTheirOriginalCasing'
    ),
    async ({ page }) => {
      const tagFqn = 'PersonalData.Personal';

      await test.step('Open Tag filter and search for the tag', async () => {
        await page.click('[data-testid="search-dropdown-Tag"]');
        const searchRes = waitForAggregation(page, {
          field: 'tags.tagFQN',
          value: tagFqn,
        });
        await page.fill('[data-testid="search-input"]', tagFqn);
        await searchRes;
      });

      await test.step('Option label matches original FQN casing', async () => {
        const optionEl = page.getByTestId(tagFqn.toLowerCase());

        await expect(optionEl).toBeVisible();
        await expect(optionEl).toContainText(tagFqn);
      });

      await clickOutside(page);
    }
  );

  test(
    'owner filter option label uses original casing from _source',
    migratedTo.split(
      QUICK_FILTERS_TEST,
      'ExploreQuickFilterIT#aggregateBucketsOnlyAssignedValuesInTheirOriginalCasing'
    ),
    async ({ page }) => {
      const ownerName = (user.responseData.displayName ??
        user.responseData.name) as string;

      await test.step('Open Owners filter and wait for aggregate response', async () => {
        const aggRes = waitForAggregation(page, {
          field: 'ownerDisplayName',
          value: null,
        });
        await page.click('[data-testid="search-dropdown-Owners"]');
        await aggRes;
        await waitForAllLoadersToDisappear(page);
      });

      await test.step('Option label matches original casing, not lowercased bucket key', async () => {
        const searchRes = waitForAggregation(page, {
          field: 'ownerDisplayName',
          value: ownerName,
        });
        await page.fill('[data-testid="search-input"]', ownerName);
        await searchRes;

        const optionEl = page.getByTestId(ownerName.toLowerCase());

        await expect(optionEl).toBeVisible();
        await expect(optionEl).toContainText(ownerName);
      });

      await clickOutside(page);
    }
  );

  test(
    'service filter option label uses original casing from _source',
    migratedTo.split(
      QUICK_FILTERS_TEST,
      'ExploreQuickFilterIT#aggregateBucketsOnlyAssignedValuesInTheirOriginalCasing'
    ),
    async ({ page }) => {
      const serviceName = (table.serviceResponseData.displayName ??
        table.serviceResponseData.name) as string;

      await test.step('Open Service filter and wait for aggregate response', async () => {
        const aggRes = waitForAggregation(page, {
          field: 'service.displayName.keyword',
          value: null,
        });
        await page.click('[data-testid="search-dropdown-Service"]');
        await aggRes;
        await waitForAllLoadersToDisappear(page);
      });

      await test.step('Option label matches original casing', async () => {
        const searchRes = waitForAggregation(page, {
          field: 'service.displayName.keyword',
          value: serviceName,
        });
        await page.fill('[data-testid="search-input"]', serviceName);
        await searchRes;

        const optionEl = page.getByTestId(serviceName.toLowerCase());

        await expect(optionEl).toBeVisible();
        await expect(optionEl).toContainText(serviceName);
      });

      await clickOutside(page);
    }
  );
});

test.describe('Metric search result highlight', () => {
  const metric = new MetricClass();

  test.beforeAll('Create metric entity', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);

    await metric.create(apiContext);

    await expect(async () => {
      const response = await apiContext.get(
        `/api/v1/search/query?q=${metric.entity.name}&index=metric&from=0&size=10`
      );
      const data = await response.json();

      expect(data.hits.total.value).toBeGreaterThan(0);
    }).toPass({ timeout: 90_000, intervals: [2_000] });

    await afterAction();
  });

  test(
    'breadcrumb shows the entity category and display name header should have highlighted terms',
    migratedTo.split(
      RESULTS_TEST,
      'ExploreQuickFilterIT#metricNameMatchIsHighlighted'
    ),
    async ({ page }) => {
      await test.step('Select Metric search index and search', async () => {
        await page.getByTestId('global-search-selector').waitFor({
          state: 'visible',
        });
        await page.getByTestId('global-search-selector').click();
        await page.getByTestId('global-search-select-option-Metric').click();

        const searchResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/search/query') &&
            response.url().includes('metric')
        );

        await page.getByTestId('searchBox').fill(metric.entity.name);
        await page.keyboard.press('Enter');

        const response = await searchResponse;
        expect(response.status()).toBe(200);

        await waitForAllLoadersToDisappear(page);
        await page.getByTestId('search-results').waitFor({ state: 'visible' });
      });

      await test.step('Verify breadcrumb shows the Metrics category without HTML tags', async () => {
        const entityCard = page.getByTestId(
          `table-data-card_${metric.entity.name}`
        );
        await entityCard.waitFor({ state: 'visible' });

        // The result-card breadcrumb (core Breadcrumbs) shows only the ancestor
        // trail — it excludes the current entity, which the card renders as its
        // title. A Metric's sole ancestor is the "Metrics" category, so it is the
        // last (plain, non-link) crumb. The entity name lives in the card title
        // (asserted below), so search-highlight markup can never leak into the
        // breadcrumb.
        const breadcrumb = entityCard.getByRole('list', { name: 'Breadcrumb' });
        await expect(breadcrumb).toBeVisible();
        await expect(breadcrumb).toContainText('Metrics');
        await expect(breadcrumb).not.toContainText('<span');
        await expect(breadcrumb).not.toContainText('text-highlighter');
      });

      await test.step('Verify display name header has highlighted search terms', async () => {
        const entityCard = page.getByTestId(
          `table-data-card_${metric.entity.name}`
        );
        const displayNameHeader = entityCard.getByTestId(
          'entity-header-display-name'
        );

        await expect(displayNameHeader).toBeVisible();

        const highlightedSpan = displayNameHeader.locator(
          'span.text-highlighter'
        );
        await expect(highlightedSpan.filter({ visible: true })).not.toHaveCount(
          0
        );

        const fullText = await displayNameHeader.textContent();
        expect(fullText?.trim()).toBe(metric.entity.name);
      });
    }
  );
});
