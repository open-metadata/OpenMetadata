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
import test, { expect, Page } from '@playwright/test';
import { startCase } from 'lodash';
import { getServiceSearchIndexMappings } from '../../constant/service';
import { GlobalSettingOptions } from '../../constant/settings';
import { ApiServiceClass } from '../../support/entity/service/ApiServiceClass';
import { DashboardServiceClass } from '../../support/entity/service/DashboardServiceClass';
import { DatabaseServiceClass } from '../../support/entity/service/DatabaseServiceClass';
import { DriveServiceClass } from '../../support/entity/service/DriveServiceClass';
import { MessagingServiceClass } from '../../support/entity/service/MessagingServiceClass';
import { MetadataServiceClass } from '../../support/entity/service/MetadataServiceClass';
import { MlmodelServiceClass } from '../../support/entity/service/MlmodelServiceClass';
import { PipelineServiceClass } from '../../support/entity/service/PipelineServiceClass';
import { SearchIndexServiceClass } from '../../support/entity/service/SearchIndexServiceClass';
import { StorageServiceClass } from '../../support/entity/service/StorageServiceClass';
import { createNewPage, redirectToHomePage, uuid } from '../../utils/common';
import { settingClick } from '../../utils/sidebar';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

test.use({ storageState: 'playwright/.auth/admin.json' });

// TableV2 renders the first column as a rowheader (not a cell) and other
// columns as gridcells, so match any of the three by accessible name.
const serviceCell = (page: Page, name: string) =>
  page
    .getByRole('rowheader', { name })
    .or(page.getByRole('gridcell', { name }))
    .or(page.getByRole('cell', { name }));

// The Type column filter is a TableV2 column filter: TableV2 wraps the
// dropdown body in `data-testid="filter-dropdown"`. ColumnFilter renders core
// checkboxes labelled with the start-cased value; the visible label is clicked
// because the checkbox input itself is visually hidden.
// Clicking a checkbox calls confirm() → applies the filter and closes the dropdown.
const toggleServiceTypeFilter = async (page: Page, serviceType: string) => {
  await page.getByTestId('filter-icon').click();
  const dropdown = page.getByTestId('filter-dropdown');
  await expect(dropdown).toBeVisible();
  await dropdown.getByText(startCase(serviceType), { exact: true }).click();
};

test.describe('Service Listing', () => {
  const databaseService1 = new DatabaseServiceClass(undefined, {
    name: `pw-database-service-${uuid()}`,
    serviceType: 'Clickhouse',
    connection: {
      config: {
        type: 'Clickhouse',
        scheme: 'clickhouse+http',
        username: 'username',
        password: 'password',
        hostPort: 'clickhouse:8123',
      },
    },
  });
  const databaseService2 = new DatabaseServiceClass();
  const serviceDisplayName = `pw-display-name-${uuid()}`;
  const databaseServiceWithDisplayName = new DatabaseServiceClass(undefined, {
    name: `pw-database-service-${uuid()}`,
    displayName: serviceDisplayName,
    serviceType: 'Mysql',
    connection: {
      config: {
        type: 'Mysql',
        scheme: 'mysql+pymysql',
        username: 'username',
        authType: { password: 'password' },
        hostPort: 'mysql:3306',
      },
    },
  });
  const messagingService = new MessagingServiceClass();
  const dashboardService = new DashboardServiceClass();
  const pipelineService = new PipelineServiceClass();
  const mlmodelService = new MlmodelServiceClass();
  const storageService = new StorageServiceClass();
  const searchService = new SearchIndexServiceClass();
  const apiService = new ApiServiceClass();
  const driveService = new DriveServiceClass();
  const metadataService = new MetadataServiceClass();

  test.beforeAll(async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    await databaseService1.create(apiContext);
    await databaseService2.create(apiContext);
    await databaseServiceWithDisplayName.create(apiContext);
    await messagingService.create(apiContext);
    await dashboardService.create(apiContext);
    await pipelineService.create(apiContext);
    await mlmodelService.create(apiContext);
    await storageService.create(apiContext);
    await searchService.create(apiContext);
    await apiService.create(apiContext);
    await driveService.create(apiContext);
    await metadataService.create(apiContext);
    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { afterAction } = await createNewPage(browser);
    await afterAction();
  });

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
    await settingClick(page, GlobalSettingOptions.DATABASES);
  });

  // Kept: the browser test (Services.browser.test.tsx) checks the page sends
  // the serviceType terms, but no Java IT checks a service index returns the
  // services of a picked type (SearchResourceIT#testSearchFilterByServiceType
  // searches the data-asset index and asserts only that hits exist).
  test('should render the service listing page', async ({ page }) => {
    const serviceTypes = [
      databaseService1.entity.serviceType,
      databaseService2.entity.serviceType,
    ];
    const waitForFilteredServices = (
      selectedTypes: string[],
      searchTerm = ''
    ) =>
      waitForResponseWithStatus(
        page,
        (response) => {
          const url = new URL(response.url());
          const filter = url.searchParams.get('query_filter') ?? '';

          return (
            response.request().method() === 'GET' &&
            url.pathname === '/api/v1/search/query' &&
            url.searchParams.get('index') === 'databaseService' &&
            serviceTypes.every(
              (type) =>
                filter.includes(JSON.stringify({ serviceType: type })) ===
                selectedTypes.includes(type)
            ) &&
            (searchTerm
              ? filter.includes(
                  JSON.stringify({ 'name.keyword': `*${searchTerm}*` })
                )
              : !filter.includes('"wildcard":'))
          );
        },
        200
      );

    const searchService1Response = waitForFilteredServices([
      databaseService1.entity.serviceType,
    ]);
    await toggleServiceTypeFilter(page, databaseService1.entity.serviceType);
    await searchService1Response;

    const bothServicesResponse = waitForFilteredServices(serviceTypes);
    await toggleServiceTypeFilter(page, databaseService2.entity.serviceType);
    await bothServicesResponse;
    const searchService2Response = waitForFilteredServices(
      serviceTypes,
      databaseService2.entity.name
    );

    await page
      .getByTestId('services-container')
      .filter({ visible: true })
      .getByTestId('searchbar')
      .fill(databaseService2.entity.name);
    await searchService2Response;

    const searchService2Response2 = waitForFilteredServices(
      [databaseService2.entity.serviceType],
      databaseService2.entity.name
    );
    await toggleServiceTypeFilter(page, databaseService1.entity.serviceType);
    await searchService2Response2;

    await expect(serviceCell(page, databaseService2.entity.name)).toBeVisible();
    await expect(
      serviceCell(page, databaseService1.entity.name)
    ).not.toBeVisible();
  });

  // Kept: the browser test checks the page sends the name.keyword wildcard,
  // but no Java IT checks a service index finds a service by it.
  test('should send wildcard query_filter on name and displayName when searching', async ({
    page,
  }) => {
    const searchTerm = databaseService2.entity.name;

    const capturedRequest = page.waitForRequest(
      (request) =>
        request.url().includes('/api/v1/search/query') &&
        request.url().includes('query_filter')
    );
    await page
      .getByTestId('services-container')
      .filter({ visible: true })
      .getByTestId('searchbar')
      .fill(searchTerm);
    const searchRequest = await capturedRequest;

    const url = new URL(searchRequest.url());
    const queryFilterParam = url.searchParams.get('query_filter');

    expect(queryFilterParam).not.toBeNull();

    const queryFilter = JSON.parse(queryFilterParam!);

    expect(queryFilter).toMatchObject({
      query: {
        bool: {
          must: expect.arrayContaining([
            expect.objectContaining({
              bool: expect.objectContaining({
                should: expect.arrayContaining([
                  { wildcard: { 'name.keyword': `*${searchTerm}*` } },
                  { wildcard: { 'displayName.keyword': `*${searchTerm}*` } },
                ]),
                minimum_should_match: 1,
              }),
            }),
          ]),
        },
      },
    });

    await expect(serviceCell(page, databaseService2.entity.name)).toBeVisible();
  });

  // Kept: that the service index matches a display name is the server's, and
  // no Java IT searches a service index by it.
  test('should find service when searching by displayName', async ({
    page,
  }) => {
    const searchResponse = page.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/search/query') &&
        response.url().includes('databaseService')
    );
    await page
      .getByTestId('services-container')
      .filter({ visible: true })
      .getByTestId('searchbar')
      .fill(serviceDisplayName);
    const searchRequest = await searchResponse;
    expect(searchRequest.status()).toBe(200);
    await expect(
      serviceCell(page, serviceDisplayName).filter({ visible: true })
    ).not.toHaveCount(0);
  });

  // Kept: the browser test checks each list searches its own index, but no
  // Java IT checks each *Service index finds a service by its name.
  test('service listing pages should use the correct search index for search', async ({
    page,
  }) => {
    const searchIndexMappings = getServiceSearchIndexMappings({
      [GlobalSettingOptions.DATABASES]: databaseService2.entity.name,
      [GlobalSettingOptions.MESSAGING]: messagingService.entity.name,
      [GlobalSettingOptions.DASHBOARDS]: dashboardService.entity.name,
      [GlobalSettingOptions.PIPELINES]: pipelineService.entity.name,
      [GlobalSettingOptions.MLMODELS]: mlmodelService.entity.name,
      [GlobalSettingOptions.STORAGES]: storageService.entity.name,
      [GlobalSettingOptions.SEARCH]: searchService.entity.name,
      [GlobalSettingOptions.APIS]: apiService.entity.name,
      [GlobalSettingOptions.DRIVES]: driveService.entity.name,
      [GlobalSettingOptions.METADATA]: metadataService.entity.name,
    });

    for (const {
      settingOption,
      expectedIndex,
      entityName,
    } of searchIndexMappings) {
      await test.step(`${settingOption} uses ${expectedIndex}`, async () => {
        await settingClick(page, settingOption);

        const searchResponse = page.waitForResponse(
          `/api/v1/search/query?q=*index=${expectedIndex}*`
        );
        await page
          .getByTestId('services-container')
          .filter({ visible: true })
          .getByTestId('searchbar')
          .fill(entityName);
        await searchResponse;

        await expect(serviceCell(page, entityName)).toBeVisible();
      });
    }
  });
});
