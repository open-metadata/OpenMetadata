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
import { Page } from '@playwright/test';
import { isUndefined } from 'lodash';
import { COMMON_TIER_TAG } from '../../constant/common';
import { migratedTo } from '../../constant/migration';
import { ApiEndpointClass } from '../../support/entity/ApiEndpointClass';
import { ChartClass } from '../../support/entity/ChartClass';
import { ContainerClass } from '../../support/entity/ContainerClass';
import { DashboardClass } from '../../support/entity/DashboardClass';
import { DashboardDataModelClass } from '../../support/entity/DashboardDataModelClass';
import { DirectoryClass } from '../../support/entity/DirectoryClass';
import { EntityDataClass } from '../../support/entity/EntityDataClass';
import { EntityType } from '../../support/entity/EntityDataClass.interface';
import { FileClass } from '../../support/entity/FileClass';
import { MetricClass } from '../../support/entity/MetricClass';
import { MlModelClass } from '../../support/entity/MlModelClass';
import { PipelineClass } from '../../support/entity/PipelineClass';
import { SearchIndexClass } from '../../support/entity/SearchIndexClass';
import { DatabaseServiceClass } from '../../support/entity/service/DatabaseServiceClass';
import { SpreadsheetClass } from '../../support/entity/SpreadsheetClass';
import { StoredProcedureClass } from '../../support/entity/StoredProcedureClass';
import { TableClass } from '../../support/entity/TableClass';
import { TopicClass } from '../../support/entity/TopicClass';
import { WorksheetClass } from '../../support/entity/WorksheetClass';
import { expect, test as base } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import { createAdminApiContext } from '../../utils/admin';
import {
  getApiContext,
  getAuthContext,
  getToken,
  redirectToHomePage,
  uuid,
} from '../../utils/common';
import { getCurrentMillis } from '../../utils/dateTime';
import {
  closeColumnDetailPanel,
  openClassificationTagPicker,
  openColumnDetailPanel,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { pickEntityMatrix } from '../../utils/entityMatrix';
import { clickDataQualityStatCard } from '../../utils/entityPanel';
import { openGlossaryPicker } from '../../utils/glossaryPicker';

const BROWSER_TESTS = 'src/test/browser/entity-matrix';
const ADMIN_TESTS = `${BROWSER_TESTS}/EntityAdmin.*.browser.test.tsx`;
const PANEL_TESTS = `${BROWSER_TESTS}/EntityColumnPanel.*.browser.test.tsx`;
const PANEL_FLOWS = migratedTo.browser(PANEL_TESTS);
const ROW_PICKERS = migratedTo.browser(
  `${BROWSER_TESTS}/EntityRowPickers.browser.test.tsx`
);
const COLUMN_PANEL_TABLE = migratedTo.browser(
  `${BROWSER_TESTS}/EntityColumnPanel.Table.browser.test.tsx`
);

/**
 * The header edits' page half is in the persona contracts (tier, tags and
 * glossary terms in `EntityDataSteward.*`, certification in `EntityAdmin.*`;
 * Explore's quick filters in `explore/ExploreQuickFilters.browser.test.tsx`).
 * What the edit does to the Explore filter for it is EntityPageSearchIT's.
 */
const SEARCH_IT = 'EntityPageSearchIT';
const EDITS_IT = `${SEARCH_IT}#tierTagGlossaryTermAndCertificationEditsMoveTheAssetBetweenQuickFilters`;
const stewardEdits = (key: string) =>
  migratedTo.split(
    `${BROWSER_TESTS}/EntityDataSteward.${key.replaceAll(
      ' ',
      ''
    )}.browser.test.tsx`,
    EDITS_IT
  );
const adminEdits = (key: string) =>
  migratedTo.split(
    `${BROWSER_TESTS}/EntityAdmin.${key.replaceAll(' ', '')}.browser.test.tsx`,
    EDITS_IT
  );
/** Follow on the page, the asset in the home page's following widget, un-follow. */
const FOLLOW_FLOW = migratedTo.split(
  `${BROWSER_TESTS}/EntityFollowWidget.browser.test.tsx`,
  `${SEARCH_IT}#followedAssetIsInItsFollowersSearchUntilUnfollowed`
);

/**
 * Where each delete's server half is asserted: the UI deletes through the async
 * endpoint, so BaseEntityIT#delete_async_soft_delete (async soft delete, then
 * restore; the hard delete is delete_async_with_recursive_hardDelete), as
 * inherited by each type's IT. Table stays the real-server delete flow.
 */
const DELETE_ITS: Record<string, string> = {
  'Api Endpoint': 'APIEndpointResourceIT#delete_async_soft_delete',
  'Stored Procedure': 'StoredProcedureResourceIT#delete_async_soft_delete',
  Dashboard: 'DashboardResourceIT#delete_async_soft_delete',
  Pipeline: 'PipelineResourceIT#delete_async_soft_delete',
  Topic: 'TopicResourceIT#delete_async_soft_delete',
  'Ml Model': 'MlModelResourceIT#delete_async_soft_delete',
  Container: 'ContainerResourceIT#delete_async_soft_delete',
  'Search Index': 'SearchIndexResourceIT#delete_async_soft_delete',
  'Dashboard Data Model':
    'DashboardDataModelResourceIT#delete_async_soft_delete',
  Metric: 'MetricResourceIT#delete_async_soft_delete',
  Chart: 'ChartResourceIT#delete_async_soft_delete',
  Worksheet: 'WorksheetResourceIT#delete_async_soft_delete',
  Directory: 'DirectoryResourceIT#delete_async_soft_delete',
  File: 'FileResourceIT#delete_async_soft_delete',
  Spreadsheet: 'SpreadsheetResourceIT#delete_async_soft_delete',
};

const entities = {
  'Api Endpoint': ApiEndpointClass,
  Table: TableClass,
  'Stored Procedure': StoredProcedureClass,
  Dashboard: DashboardClass,
  Pipeline: PipelineClass,
  Topic: TopicClass,
  'Ml Model': MlModelClass,
  Container: ContainerClass,
  'Search Index': SearchIndexClass,
  'Dashboard Data Model': DashboardDataModelClass,
  Metric: MetricClass,
  Chart: ChartClass,
  Directory: DirectoryClass,
  File: FileClass,
  Spreadsheet: SpreadsheetClass,
  Worksheet: WorksheetClass,
} as const;

const adminUser = new UserClass();
const dataConsumerUser = new UserClass();
const user = new UserClass();
const tableEntity = new TableClass();

const test = base.extend<{
  page: Page;
  dataConsumerPage: Page;
}>({
  page: async ({ browser }, use) => {
    const adminPage = await browser.newPage({ storageState: undefined });
    await adminUser.signIn(adminPage);
    await use(adminPage);
    await adminPage.close();
  },
  dataConsumerPage: async ({ browser }, use) => {
    const page = await browser.newPage({ storageState: undefined });
    await dataConsumerUser.signIn(page);
    await use(page);
    await page.close();
  },
});

test.beforeAll('Setup pre-requests', async () => {
  const { apiContext, afterAction } = await createAdminApiContext();
  await adminUser.create(apiContext);
  await adminUser.setAdminRole(apiContext);
  await dataConsumerUser.create(apiContext);
  await user.create(apiContext);
  await tableEntity.create(apiContext);
  await afterAction();
});

test.afterAll('Cleanup shared entities', async () => {
  const { apiContext, afterAction } = await createAdminApiContext();
  await tableEntity.delete(apiContext);
  await user.delete(apiContext);
  await dataConsumerUser.delete(apiContext);
  await adminUser.delete(apiContext);
  await afterAction();
});

const entityEntries = Object.entries(entities);

pickEntityMatrix(
  __filename,
  entityEntries,
  entityEntries.filter(([, EntityClass]) => EntityClass === TableClass)
).forEach(([key, EntityClass]) => {
  const entity = new EntityClass();
  // For tables, softDeleteEntity counts and clicks the deleted table in its
  // schema's listing, so that table must be alone in its own schema.
  const deleteEntity =
    EntityClass === TableClass
      ? new TableClass({ service: new DatabaseServiceClass() })
      : new EntityClass();

  test.describe(key, () => {
    test.describe.configure({ mode: 'default' });

    const rowSelector =
      entity.type === 'MlModel' ? 'data-testid' : 'data-row-key';

    test.beforeAll('Setup pre-requests', async () => {
      const { apiContext, afterAction } = await createAdminApiContext();

      await entity.create(apiContext);
      await afterAction();
    });

    test.afterAll('Cleanup entity', async () => {
      const { apiContext, afterAction } = await createAdminApiContext();
      await entity.delete(apiContext);
      await afterAction();
    });

    test.beforeEach('Visit entity details page', async ({ page }) => {
      await entity.visitEntityPage(page);
    });

    /**
     * Tests tier management on entities
     * @description Tests assigning a tier to an entity, updating it to a different tier, and removing the tier
     */
    test('Tier Add, Update and Remove', stewardEdits(key), async ({ page }) => {
      await entity.tier(
        page,
        'Tier1',
        COMMON_TIER_TAG[4].name,
        COMMON_TIER_TAG[4].fullyQualifiedName,
        entity
      );
    });

    /**
     * Tests certification management on entities
     * @description Tests adding a certification badge to an entity, updating it to a different certification, and removing it
     */
    test('Certification Add Remove', adminEdits(key), async ({ page }) => {
      await entity.certification(
        page,
        EntityDataClass.certificationTag1,
        EntityDataClass.certificationTag2,
        entity
      );
    });

    /**
     * Tests tag management on entities
     * @description Tests adding tags to an entity, updating the tag selection, and removing tags
     */
    test('Tag Add, Update and Remove', stewardEdits(key), async ({ page }) => {
      test.slow(true);

      await entity.tag(
        page,
        'PersonalData.Personal',
        EntityDataClass.tag1.responseData.displayName,
        entity,
        EntityDataClass.tag1.responseData.fullyQualifiedName
      );
    });

    /**
     * Tests glossary term management on entities
     * @description Tests assigning glossary terms to an entity, updating term selection, and removing glossary terms
     */
    test(
      'Glossary Term Add, Update and Remove',
      stewardEdits(key),
      async ({ page }) => {
        test.slow(true);

        await entity.glossaryTerm(
          page,
          EntityDataClass.glossaryTerm1.responseData,
          EntityDataClass.glossaryTerm2.responseData,
          entity
        );
      }
    );

    if (
      ![
        'Store Procedure',
        'Metric',
        'Chart',
        'Directory',
        'File',
        'Spreadsheet',
      ].includes(entity.type)
    ) {
      /**
       * Tests tag and glossary selector mutual exclusivity
       * @description Verifies that opening the tag selector closes the glossary selector and vice versa
       */
      test(
        'Tag and Glossary Selector should close vice versa',
        isUndefined(entity.childrenTabId) ? ROW_PICKERS : PANEL_FLOWS,
        async ({ page }) => {
          test.slow(true);

          const isMlModel = entity.type === 'MlModel';
          const tagRow = page.locator(
            `[${rowSelector}="${entity.childrenSelectorId ?? ''}"]`
          );
          const glossaryRow = page.locator(
            `[${rowSelector}="${
              isMlModel
                ? entity.childrenSelectorId2
                : entity.childrenSelectorId ?? ''
            }"]`
          );

          // Open Tag Selector
          await openClassificationTagPicker(
            page,
            tagRow.getByTestId('tags-container').getByTestId('add-tag')
          );

          await expect(
            page.getByTestId('classification-tag-picker-popover')
          ).toBeVisible();
          await expect(
            page.getByTestId('glossary-term-picker-popover')
          ).not.toBeAttached();

          // Open Glossary Selector — should close Tag Selector.
          // Uses the helper so the trigger click retries on slow CI, matching every
          // other glossary flow migrated in the picker refactor.
          await openGlossaryPicker(
            page,
            glossaryRow.getByTestId('glossary-container').getByTestId('add-tag')
          );

          await expect(
            page.getByTestId('classification-tag-picker-popover')
          ).not.toBeVisible();

          // Re-open Tag Selector — should close Glossary Selector
          await openClassificationTagPicker(
            page,
            tagRow.getByTestId('tags-container').getByTestId('add-tag')
          );

          await expect(
            page.getByTestId('classification-tag-picker-popover')
          ).toBeVisible();
          await expect(
            page.getByTestId('glossary-term-picker-popover')
          ).not.toBeAttached();
        }
      );
    }

    /**
     * Tests glossary term management for child entities
     * @description Tests adding, updating, and removing glossary terms on child entities within a parent entity
     */
    // Run only if entity has children
    if (!isUndefined(entity.childrenTabId)) {
      if (entity.type === 'Table') {
        test(
          'Column detail panel - Data Quality tab shows test cases',
          COLUMN_PANEL_TABLE,
          async ({ page }) => {
            test.slow();

            const { apiContext, afterAction } = await getApiContext(page);
            const tableEntity = entity as TableClass;
            const tableFQN = entity.entityResponseData?.['fullyQualifiedName'];
            const columnName = tableEntity.columnsName[0];
            let testCase1Name = '';
            let testCase2Name = '';

            try {
              await tableEntity.createTestSuiteAndPipelines(apiContext);

              const testCase1 = await tableEntity.createTestCase(apiContext, {
                name: `pw_col_dq_success_${uuid()}`,
                entityLink: `<#E::table::${tableFQN}::columns::${columnName}>`,
                testDefinition: 'columnValuesToBeBetween',
                parameterValues: [
                  { name: 'minValue', value: 1 },
                  { name: 'maxValue', value: 10 },
                ],
              });

              const testCase2 = await tableEntity.createTestCase(apiContext, {
                name: `pw_col_dq_failed_${uuid()}`,
                entityLink: `<#E::table::${tableFQN}::columns::${columnName}>`,
                testDefinition: 'columnValuesToBeBetween',
                parameterValues: [
                  { name: 'minValue', value: 100 },
                  { name: 'maxValue', value: 200 },
                ],
              });

              testCase1Name = testCase1.name;
              testCase2Name = testCase2.name;

              await tableEntity.addTestCaseResult(
                apiContext,
                testCase1.fullyQualifiedName,
                { testCaseStatus: 'Success', timestamp: getCurrentMillis() }
              );

              await tableEntity.addTestCaseResult(
                apiContext,
                testCase2.fullyQualifiedName,
                {
                  testCaseStatus: 'Failed',
                  result: 'Column value length exceeded maximum',
                  timestamp: getCurrentMillis(),
                }
              );

              await test.step('Open column detail panel and navigate to DQ tab', async () => {
                await redirectToHomePage(page);
                await entity.visitEntityPage(page);

                await page.getByTestId(entity.childrenTabId ?? '').click();
                await waitForAllLoadersToDisappear(page);

                await openColumnDetailPanel({
                  page,
                  rowSelector,
                  columnId: entity.childrenSelectorId ?? '',
                  columnNameTestId: 'column-name',
                  entityType: entity.type as EntityType,
                });

                const dqTabResponsePromise = page.waitForResponse((response) =>
                  response.url().includes('/api/v1/dataQuality/testCases')
                );
                await page.getByTestId('data-quality-tab').click();
                const dqTabResponse = await dqTabResponsePromise;
                expect(dqTabResponse.status()).toBe(200);
                await waitForAllLoadersToDisappear(page);
              });

              await test.step('Verify stat cards and filter by failed', async () => {
                const panelContainer = page.locator('.column-detail-panel');
                const dqContent = panelContainer.locator(
                  '.data-quality-tab-container'
                );

                await expect(dqContent).toBeVisible();

                const successStat = panelContainer.locator(
                  '[data-testid="data-quality-stat-card-success"]'
                );
                const failedStat = panelContainer.locator(
                  '[data-testid="data-quality-stat-card-failed"]'
                );

                await expect(successStat).toBeVisible();
                await expect(failedStat).toBeVisible();

                await expect(successStat).toHaveText('1Passed');
                await expect(failedStat).toHaveText('1Failed');

                await clickDataQualityStatCard(page, 'failed');

                const testCaseCardsSection = dqContent.locator(
                  '.test-case-cards-section'
                );

                await expect(testCaseCardsSection).toBeVisible();

                const failedCards =
                  testCaseCardsSection.locator('.test-case-card');

                await expect(failedCards).toHaveCount(1);
                await expect(
                  failedCards.locator('.test-case-name')
                ).toContainText(testCase2Name);
              });

              await test.step('Filter by success and verify test case card', async () => {
                const panelContainer = page.locator('.column-detail-panel');
                const dqContent = panelContainer.locator(
                  '.data-quality-tab-container'
                );
                await clickDataQualityStatCard(page, 'success');

                const testCaseCardsSection = dqContent.locator(
                  '.test-case-cards-section'
                );
                const successCards =
                  testCaseCardsSection.locator('.test-case-card');

                await expect(successCards).toHaveCount(1);
                await expect(
                  successCards.first().locator('.test-case-name')
                ).toContainText(testCase1Name);

                await closeColumnDetailPanel(page);
              });
            } finally {
              await afterAction();
            }
          }
        );

        test(
          'Column detail panel - Data Quality Incidents tab',
          COLUMN_PANEL_TABLE,
          async ({ page }) => {
            test.slow();

            const { apiContext, afterAction } = await getApiContext(page);
            const tableEntity = entity as TableClass;
            const tableFQN = entity.entityResponseData?.['fullyQualifiedName'];
            const columnName = tableEntity.columnsName[0];

            try {
              await tableEntity.createTestSuiteAndPipelines(apiContext);

              const testCase = await tableEntity.createTestCase(apiContext, {
                name: `pw_col_incident_${uuid()}`,
                entityLink: `<#E::table::${tableFQN}::columns::${columnName}>`,
                testDefinition: 'columnValuesToBeBetween',
                parameterValues: [
                  { name: 'minValue', value: 100 },
                  { name: 'maxValue', value: 200 },
                ],
              });

              await tableEntity.addTestCaseResult(
                apiContext,
                testCase.fullyQualifiedName,
                {
                  testCaseStatus: 'Failed',
                  result: 'Column value length exceeded maximum',
                  timestamp: getCurrentMillis(),
                }
              );

              await test.step('Open column detail panel and navigate to Incidents tab', async () => {
                await redirectToHomePage(page);
                await entity.visitEntityPage(page);

                await page.getByTestId(entity.childrenTabId ?? '').click();
                await waitForAllLoadersToDisappear(page);

                await openColumnDetailPanel({
                  page,
                  rowSelector,
                  columnId: entity.childrenSelectorId ?? '',
                  columnNameTestId: 'column-name',
                  entityType: entity.type as EntityType,
                });

                const dqTabResponsePromise = page.waitForResponse((response) =>
                  response.url().includes('/api/v1/dataQuality/testCases')
                );
                await page.getByTestId('data-quality-tab').click();
                const dqTabResponse = await dqTabResponsePromise;
                expect(dqTabResponse.status()).toBe(200);

                await waitForAllLoadersToDisappear(page);

                const dqContent = page
                  .locator('.column-detail-panel')
                  .locator('.data-quality-tab-container');

                await expect(dqContent).toBeVisible();

                await dqContent
                  .locator('.data-quality-tabs')
                  .getByRole('tab', { name: /incidents/i })
                  .click();
                await waitForAllLoadersToDisappear(page);
              });

              await test.step('Verify incidents stats container and cards', async () => {
                const panelContainer = page.locator('.column-detail-panel');
                const dqContent = panelContainer.locator(
                  '.data-quality-tab-container'
                );
                const incidentsTabContent = dqContent.locator(
                  '.incidents-tab-content'
                );

                await expect(incidentsTabContent).toBeVisible();

                const incidentStatsContainer = incidentsTabContent.locator(
                  '.incidents-stats-container'
                );

                await expect(incidentStatsContainer).toBeVisible();

                await expect(
                  incidentStatsContainer.locator('.incident-stat-card.new-card')
                ).toBeVisible();
                await expect(
                  incidentStatsContainer.locator('.incident-stat-card.ack-card')
                ).toBeVisible();
                await expect(
                  incidentStatsContainer.locator(
                    '.incident-stat-card.assigned-card'
                  )
                ).toBeVisible();
                await expect(
                  incidentStatsContainer.locator('.resolved-section')
                ).toBeVisible();

                const incidentCardsSection = incidentsTabContent.locator(
                  '.incident-cards-section'
                );

                await expect(incidentCardsSection).toBeVisible();

                const incidentCards =
                  incidentCardsSection.locator('.test-case-card');
                const cardCount = await incidentCards.count();

                if (cardCount > 0) {
                  const assigneeSection = incidentCards
                    .first()
                    .locator('.test-case-detail-item')
                    .filter({ hasText: /assignee/i });

                  await expect(assigneeSection).toBeVisible();
                }

                await closeColumnDetailPanel(page);
              });
            } finally {
              await afterAction();
            }
          }
        );
      }
    }

    /**
     * Tests entity following functionality
     * @description Tests following an entity and unfollowing it, verifying follow state changes
     */
    test(`Follow & Un-follow entity`, FOLLOW_FLOW, async ({ page }) => {
      test.slow(true);

      const entityName =
        entity.entityResponseData?.['displayName'] ?? entity.entity.name;
      await entity.followUnfollowEntity(page, entityName);
    });
  });

  /**
   * Tests entity deletion (soft and hard delete)
   * @description Tests soft deleting an entity and then hard deleting it to completely remove it from the system

   */
  test(
    `Delete ${key}`,
    DELETE_ITS[key] ? migratedTo.split(ADMIN_TESTS, DELETE_ITS[key]) : {},
    async ({ page }) => {
      // increase timeout as it using single test for multiple steps
      test.slow(true);

      await redirectToHomePage(page);
      // get the token
      const token = await getToken(page);

      // create a new context with the token
      const apiContext = await getAuthContext(token);
      await deleteEntity.create(apiContext);
      await redirectToHomePage(page);
      await deleteEntity.visitEntityPage(page);

      await test.step('Soft delete', async () => {
        await deleteEntity.softDeleteEntity(
          page,
          deleteEntity.entity.name,
          deleteEntity.entityResponseData?.['displayName']
        );
      });

      await test.step('Hard delete', async () => {
        await deleteEntity.hardDeleteEntity(
          page,
          deleteEntity.entity.name,
          deleteEntity.entityResponseData?.['displayName']
        );
      });
    }
  );
});
