/*
 *  Copyright 2025 Collate.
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

import base, { expect, Page } from '@playwright/test';
import { get } from 'lodash';
import { Query } from '../../../src/generated/entity/data/query';
import { ACTION_TIMEOUT, EXTENDED_TEST_TIMEOUT } from '../../constant/common';
import { SidebarItem } from '../../constant/sidebar';
import { Domain } from '../../support/domain/Domain';
import { SubDomain } from '../../support/domain/SubDomain';
import { TableClass } from '../../support/entity/TableClass';
import { TopicClass } from '../../support/entity/TopicClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { okJson } from '../../utils/apiResponse';
import { getApiContext, redirectToExplorePage } from '../../utils/common';
import {
  assignDomainToEntity,
  clearPersistedDomain,
  domainQueryFilter,
  searchAndExpectEntityNotVisible,
  searchAndExpectEntityVisible,
  selectDomainFromNavbar,
  switchNavbarDomain,
  verifyActiveDomainIsDefault,
} from '../../utils/domain';
import { assignTier, waitForAllLoadersToDisappear } from '../../utils/entity';
import { clickUpdateButtonIfVisible } from '../../utils/explore';
import { waitForSearchIndexed } from '../../utils/polling';
import { sidebarClick } from '../../utils/sidebar';
import { performUserLogin } from '../../utils/user';

// The navbar pick is persisted per user. Run as a dedicated admin so picks never leak into other
// specs' list views, run this file sequentially so its own picks do not clobber each other, and
// clear the pick after every test.
const domainAdmin = new UserClass(undefined, true);

const test = base.extend<{ page: Page }>({
  page: async ({ browser }, use) => {
    const { page, apiContext, afterAction } = await performUserLogin(
      browser,
      domainAdmin
    );
    await use(page);
    await clearPersistedDomain(apiContext);
    await afterAction();
  },
});

test.describe.configure({ mode: 'default' });

test.beforeAll(async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);
  await domainAdmin.create(apiContext);
  await afterAction();
});

test.afterAll(async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);
  await domainAdmin.delete(apiContext);
  await afterAction();
});

const getDomainMustClauses = (queryFilter: string): unknown[] => {
  try {
    return get(JSON.parse(queryFilter), 'query.bool.must', []);
  } catch {
    return [];
  }
};

const expectQueryVisibleForDomain = async (
  page: Page,
  domain: Domain,
  queryText: string
) => {
  const queryResponse = page.waitForResponse((response) => {
    const url = new URL(response.url());
    const queryFilter = url.searchParams.get('query_filter') ?? '';

    if (
      !url.pathname.endsWith('/api/v1/search/query') ||
      url.searchParams.get('index')?.includes('query') !== true
    ) {
      return false;
    }

    const mustClauses = getDomainMustClauses(queryFilter);
    const domainFqn = domain.responseData.fullyQualifiedName;

    return mustClauses.some((mustClause) =>
      get(mustClause, 'bool.should', []).some(
        (domainClause: unknown) =>
          get(domainClause, ['term', 'domains.fullyQualifiedName']) ===
            domainFqn ||
          get(domainClause, ['prefix', 'domains.fullyQualifiedName']) ===
            `${domainFqn}.`
      )
    );
  });
  await selectDomainFromNavbar(page, domain.responseData);
  const queriesTab = page.getByTestId('table_queries');

  await expect(queriesTab).toBeEnabled();
  await queriesTab.click();
  expect((await queryResponse).status()).toBe(200);
  await waitForAllLoadersToDisappear(page);
  await expect(
    page.getByTestId('query-card').filter({ hasText: queryText })
  ).toBeVisible();
};

test.describe('Domain Filter - User Behavior Tests', () => {
  // API fixture build needs more than the 60s default.
  test.describe.configure({ timeout: EXTENDED_TEST_TIMEOUT });

  test('Assets from selected domain should be visible in explore page', async ({
    page,
  }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();
    const domainTable = new TableClass();
    const nonDomainTable = new TableClass();

    try {
      await domain.create(apiContext);
      await domainTable.create(apiContext);
      await nonDomainTable.create(apiContext);

      await assignDomainToEntity(apiContext, domainTable, domain);

      await redirectToExplorePage(page);
      await waitForAllLoadersToDisappear(page);

      await selectDomainFromNavbar(page, domain.responseData);

      await searchAndExpectEntityVisible(page, domainTable);
      await searchAndExpectEntityNotVisible(page, nonDomainTable);
    } finally {
      await domainTable.delete(apiContext);
      await nonDomainTable.delete(apiContext);
      await domain.delete(apiContext);
      await afterAction();
    }
  });

  test('Queries should inherit every associated table domain', async ({
    page,
  }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    const firstDomain = new Domain();
    const secondDomain = new Domain();
    const firstTable = new TableClass();
    const secondTable = new TableClass();
    const queryText = `select query_domain_inheritance_${Date.now()}`;
    let queryId: string | undefined;

    try {
      await firstDomain.create(apiContext);
      await secondDomain.create(apiContext);
      await firstTable.create(apiContext);
      await secondTable.create(apiContext);
      await assignDomainToEntity(apiContext, firstTable, firstDomain);
      await assignDomainToEntity(apiContext, secondTable, secondDomain);

      const response = await apiContext.post('/api/v1/queries', {
        data: {
          query: queryText,
          queryUsedIn: [
            { id: firstTable.entityResponseData.id, type: 'table' },
            { id: secondTable.entityResponseData.id, type: 'table' },
          ],
          queryDate: Date.now(),
          service: firstTable.serviceResponseData.name,
        },
      });
      const query = await okJson<Query>(response, 'create multi-table query');
      queryId = query.id;

      // Wait for both inherited domains to land on the query document.
      for (const domain of [firstDomain, secondDomain]) {
        await waitForSearchIndexed(
          apiContext,
          query.fullyQualifiedName,
          'query_search_index',
          {
            queryFilter: domainQueryFilter(
              domain.responseData.fullyQualifiedName ?? ''
            ),
          }
        );
      }

      // The same query must remain discoverable under both inherited domains,
      // including when the selected domain came from its other associated table.
      await firstTable.visitEntityPage(page);
      await expectQueryVisibleForDomain(page, firstDomain, queryText);
      await expectQueryVisibleForDomain(page, secondDomain, queryText);
    } finally {
      if (queryId) {
        await apiContext.delete(
          `/api/v1/queries/${queryId}?recursive=true&hardDelete=true`
        );
      }
      await firstTable.delete(apiContext);
      await secondTable.delete(apiContext);
      await firstDomain.delete(apiContext);
      await secondDomain.delete(apiContext);
      await afterAction();
    }
  });

  test('Subdomain assets should be visible when parent domain is selected', async ({
    page,
  }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();
    const parentDomainTable = new TableClass();
    const subDomainTable = new TableClass();

    let subDomain: SubDomain | undefined;

    try {
      await domain.create(apiContext);
      subDomain = new SubDomain(domain);
      await subDomain.create(apiContext);

      await parentDomainTable.create(apiContext);
      await subDomainTable.create(apiContext);

      await assignDomainToEntity(apiContext, parentDomainTable, domain);
      await assignDomainToEntity(apiContext, subDomainTable, subDomain);

      await redirectToExplorePage(page);
      await waitForAllLoadersToDisappear(page);

      await selectDomainFromNavbar(page, domain.responseData);

      await searchAndExpectEntityVisible(page, parentDomainTable);
      await searchAndExpectEntityVisible(page, subDomainTable, 15000);
    } finally {
      await parentDomainTable.delete(apiContext);
      await subDomainTable.delete(apiContext);
      if (subDomain) {
        await subDomain.delete(apiContext);
      }
      await domain.delete(apiContext);
      await afterAction();
    }
  });

  test('Domain filter should persist across page navigation', async ({
    page,
  }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();
    const domainTable = new TableClass();
    const nonDomainTable = new TableClass();

    try {
      await domain.create(apiContext);
      await domainTable.create(apiContext);
      await nonDomainTable.create(apiContext);

      await assignDomainToEntity(apiContext, domainTable, domain);

      await redirectToExplorePage(page);
      await waitForAllLoadersToDisappear(page);

      await selectDomainFromNavbar(page, domain.responseData);

      await sidebarClick(page, SidebarItem.GLOSSARY);
      await waitForAllLoadersToDisappear(page);

      await sidebarClick(page, SidebarItem.EXPLORE);
      await waitForAllLoadersToDisappear(page);

      await searchAndExpectEntityVisible(page, domainTable);
      await searchAndExpectEntityNotVisible(page, nonDomainTable);

      await expect(page.getByTestId('domain-dropdown')).toContainText(
        domain.responseData.displayName
      );
    } finally {
      await domainTable.delete(apiContext);
      await nonDomainTable.delete(apiContext);
      await domain.delete(apiContext);
      await afterAction();
    }
  });

  test('Domain filter should work with different asset types', async ({
    page,
  }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();
    const domainTable = new TableClass();
    const domainTopic = new TopicClass();
    const nonDomainTable = new TableClass();

    try {
      await domain.create(apiContext);
      await domainTable.create(apiContext);
      await domainTopic.create(apiContext);
      await nonDomainTable.create(apiContext);

      await assignDomainToEntity(apiContext, domainTable, domain);
      await assignDomainToEntity(apiContext, domainTopic, domain);

      await redirectToExplorePage(page);
      await waitForAllLoadersToDisappear(page);

      await selectDomainFromNavbar(page, domain.responseData);

      await searchAndExpectEntityVisible(page, domainTable);
      await searchAndExpectEntityVisible(page, domainTopic);
      await searchAndExpectEntityNotVisible(page, nonDomainTable);
    } finally {
      await domainTable.delete(apiContext);
      await domainTopic.delete(apiContext);
      await nonDomainTable.delete(apiContext);
      await domain.delete(apiContext);
      await afterAction();
    }
  });

  test('3-level domain hierarchy: SubSubDomain assets visible when SubDomain selected', async ({
    page,
  }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();
    const domainTable = new TableClass();
    const subDomainTable = new TableClass();
    const subSubDomainTable = new TableClass();

    let subDomain: SubDomain | undefined;
    let subSubDomain: SubDomain | undefined;

    try {
      await domain.create(apiContext);
      subDomain = new SubDomain(domain);
      await subDomain.create(apiContext);
      subSubDomain = new SubDomain(subDomain);
      await subSubDomain.create(apiContext);

      await domainTable.create(apiContext);
      await subDomainTable.create(apiContext);
      await subSubDomainTable.create(apiContext);

      await assignDomainToEntity(apiContext, domainTable, domain);
      await assignDomainToEntity(apiContext, subDomainTable, subDomain);
      await assignDomainToEntity(apiContext, subSubDomainTable, subSubDomain);

      await redirectToExplorePage(page);
      await waitForAllLoadersToDisappear(page);

      // Domain search returns sub-domains; no tree expansion needed.
      await selectDomainFromNavbar(page, subDomain.responseData);

      await searchAndExpectEntityVisible(page, subDomainTable);
      await searchAndExpectEntityVisible(page, subSubDomainTable);
      await searchAndExpectEntityNotVisible(page, domainTable);
    } finally {
      await domainTable.delete(apiContext);
      await subDomainTable.delete(apiContext);
      await subSubDomainTable.delete(apiContext);
      if (subSubDomain) {
        await subSubDomain.delete(apiContext);
      }
      if (subDomain) {
        await subDomain.delete(apiContext);
      }
      await domain.delete(apiContext);
      await afterAction();
    }
  });

  test('Search suggestions should be filtered by selected domain', async ({
    page,
  }) => {
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();
    const domainTable = new TableClass();
    const nonDomainTable = new TableClass();

    try {
      await domain.create(apiContext);
      await domainTable.create(apiContext);
      await nonDomainTable.create(apiContext);

      await assignDomainToEntity(apiContext, domainTable, domain);

      await redirectToExplorePage(page);
      await waitForAllLoadersToDisappear(page);

      await selectDomainFromNavbar(page, domain.responseData);

      const domainTableName = get(
        domainTable,
        'entityResponseData.displayName',
        domainTable.entityResponseData.name
      );

      await page.getByTestId('searchBox').click();
      await page.getByTestId('searchBox').fill(domainTableName);
      await waitForAllLoadersToDisappear(page);

      await expect(
        page
          .getByTestId('group-table')
          .getByTestId('data-name')
          .filter({
            hasText: domainTable.entityResponseData.fullyQualifiedName ?? '',
          })
      ).toBeVisible();

      const nonDomainTableName = get(
        nonDomainTable,
        'entityResponseData.displayName',
        nonDomainTable.entityResponseData.name
      );

      await page.getByTestId('searchBox').clear();
      await page.getByTestId('searchBox').fill(nonDomainTableName);
      await waitForAllLoadersToDisappear(page);

      await expect(
        page.getByText(
          nonDomainTable.entityResponseData.fullyQualifiedName ?? '',
          { exact: true }
        )
      ).not.toBeVisible();
    } finally {
      await domainTable.delete(apiContext);
      await nonDomainTable.delete(apiContext);
      await domain.delete(apiContext);
      await afterAction();
    }
  });

  test('Domain filter should use exact match and prefix with dot to prevent false positives', async ({
    page,
  }) => {
    const { afterAction, apiContext } = await getApiContext(page);

    const engineeringDomain = new Domain();
    const engineering123Domain = new Domain();

    const engineeringTable = new TableClass();
    const engineering123Table = new TableClass();
    const engineeringDataTable = new TableClass();

    let engineeringDataSubDomain: SubDomain | undefined;

    try {
      await engineeringDomain.create(apiContext);
      await engineering123Domain.create(apiContext);

      engineeringDataSubDomain = new SubDomain(engineeringDomain);
      await engineeringDataSubDomain.create(apiContext);

      await engineeringTable.create(apiContext);
      await engineering123Table.create(apiContext);
      await engineeringDataTable.create(apiContext);

      await assignDomainToEntity(
        apiContext,
        engineeringTable,
        engineeringDomain
      );
      await assignDomainToEntity(
        apiContext,
        engineering123Table,
        engineering123Domain
      );
      await assignDomainToEntity(
        apiContext,
        engineeringDataTable,
        engineeringDataSubDomain
      );

      await redirectToExplorePage(page);
      await waitForAllLoadersToDisappear(page);

      await selectDomainFromNavbar(page, engineeringDomain.responseData);

      await searchAndExpectEntityVisible(page, engineeringTable);
      await searchAndExpectEntityVisible(page, engineeringDataTable);
      await searchAndExpectEntityNotVisible(page, engineering123Table);
    } finally {
      await engineeringTable.delete(apiContext);
      await engineering123Table.delete(apiContext);
      await engineeringDataTable.delete(apiContext);
      if (engineeringDataSubDomain) {
        await engineeringDataSubDomain.delete(apiContext);
      }
      await engineeringDomain.delete(apiContext);
      await engineering123Domain.delete(apiContext);
      await afterAction();
    }
  });

  test('Quick filters should persist when domain filter is applied and cleared', async ({
    page,
  }) => {
    // Measured 53-65s idle -- the longest test here, and it exceeded the
    // describe's budget on a loaded runner.
    test.slow();
    const { afterAction, apiContext } = await getApiContext(page);
    const domain = new Domain();
    const domainTable1 = new TableClass();
    const domainTable2 = new TableClass();
    const nonDomainTable = new TableClass();

    try {
      await domain.create(apiContext);
      await domainTable1.create(apiContext);
      await domainTable2.create(apiContext);
      await nonDomainTable.create(apiContext);

      await assignDomainToEntity(apiContext, domainTable1, domain);
      await assignDomainToEntity(apiContext, domainTable2, domain);

      await domainTable1.visitEntityPage(page);
      await assignTier(page, 'Tier1', domainTable1.endpoint);

      await domainTable2.visitEntityPage(page);
      await assignTier(page, 'Tier1', domainTable2.endpoint);

      await nonDomainTable.visitEntityPage(page);
      await assignTier(page, 'Tier1', nonDomainTable.endpoint);

      await redirectToExplorePage(page);
      await waitForAllLoadersToDisappear(page);

      // Step 1: Apply Tier1 quick filter
      await page.getByTestId('search-dropdown-Tier').click();
      await waitForAllLoadersToDisappear(page);
      const tier1Option = page.getByTestId('tier.tier1');
      await tier1Option.waitFor({ state: 'visible' });

      // Arm before selecting: immediate-apply fires the query on the click
      const quickFilterApplyRes = page.waitForResponse(
        '/api/v1/search/query?*index=dataAsset*'
      );
      await tier1Option.click();
      await clickUpdateButtonIfVisible(page);
      await quickFilterApplyRes;
      await waitForAllLoadersToDisappear(page);

      // Verify all 3 tables are visible with tier filter applied
      await searchAndExpectEntityVisible(page, domainTable1);
      await searchAndExpectEntityVisible(page, domainTable2);
      await searchAndExpectEntityVisible(page, nonDomainTable);

      // Step 2: Apply domain filter from navbar
      await selectDomainFromNavbar(page, domain.responseData);

      // Verify only 2 domain tables are visible (tier filter + domain filter)
      await searchAndExpectEntityVisible(page, domainTable1);
      await searchAndExpectEntityVisible(page, domainTable2);
      await searchAndExpectEntityNotVisible(page, nonDomainTable);

      // Step 3: Clear domain filter by selecting "All Domains"
      await waitForAllLoadersToDisappear(page);
      await page.getByTestId('domain-dropdown').click();
      const domainSearch = page.getByTestId('domain-dropdown-search');
      await domainSearch.waitFor({ state: 'visible' });
      // Step 2 left its search term in the box, which filters "All Domains" out of the tree.
      await domainSearch.clear();
      const allDomainsNode = page.getByTestId('tree-node-All Domains');
      await expect(allDomainsNode).toBeVisible();
      // The clear saves on the user and reloads; wait for both before asserting.
      await switchNavbarDomain(page, () =>
        allDomainsNode.click({ timeout: ACTION_TIMEOUT })
      );

      await verifyActiveDomainIsDefault(page);

      // Verify all 3 tables are visible again (tier filter persists)
      await searchAndExpectEntityVisible(page, domainTable1);
      await searchAndExpectEntityVisible(page, domainTable2);
      await searchAndExpectEntityVisible(page, nonDomainTable);
    } finally {
      await domainTable1.delete(apiContext);
      await domainTable2.delete(apiContext);
      await nonDomainTable.delete(apiContext);
      await domain.delete(apiContext);
      await afterAction();
    }
  });
});
