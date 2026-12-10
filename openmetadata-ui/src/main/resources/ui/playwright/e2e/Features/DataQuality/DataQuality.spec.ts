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
import { expect, Page } from '@playwright/test';
import {
  DOMAIN_TAGS,
  PLAYWRIGHT_INGESTION_TAG_OBJ,
} from '../../../constant/config';
import { migratedTo } from '../../../constant/migration';
import { SidebarItem } from '../../../constant/sidebar';
import { Domain } from '../../../support/domain/Domain';
import { TableClass } from '../../../support/entity/TableClass';
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import { ClassificationClass } from '../../../support/tag/ClassificationClass';
import { TagClass } from '../../../support/tag/TagClass';
import { performAdminLogin } from '../../../utils/admin';
import {
  clickOutside,
  createNewPage,
  descriptionBox,
  getApiContext,
  redirectToHomePage,
  toastNotification,
  uuid,
  waitForToastToDisappear,
} from '../../../utils/common';
import {
  dismissTagSuggestions,
  ObservabilityFeature,
  selectAddObservabilityFeature,
  selectTestType,
  waitForIncidentToBeIndexed,
} from '../../../utils/dataQuality';
import {
  customFormatDateTime,
  getCurrentMillis,
} from '../../../utils/dateTime';
import { selectDomainFromNavbar } from '../../../utils/domain';
import { setDomain } from '../../../utils/domainPicker';
import { waitForAllLoadersToDisappear } from '../../../utils/entity';
import {
  glossaryFieldTrigger,
  pickGlossaryTermInField,
  removeGlossaryTermChip,
} from '../../../utils/glossaryPicker';
import { loginAsIsolatedAdmin } from '../../../utils/isolatedDomainUser';
import { sidebarClick } from '../../../utils/sidebar';
import {
  deleteTestCase,
  submitTestCaseForm,
  verifyIncidentBreadcrumbsFromTablePageRedirect,
  verifyTestCaseLastRunBanner,
  visitDataQualityTab,
  waitForTestCaseDetailsResponse,
} from '../../../utils/testCases';
import { waitForResponseWithStatus } from '../../../utils/waitHelpers';
import { test } from '../../fixtures/pages';
import { enableAiAppMode } from '../../Utils/appMode';

// Test data for tags and glossary terms
const TEST_CASES_LIST_BROWSER_TEST =
  'src/test/browser/data-quality/test-cases/TestCasesList.browser.test.tsx';

const testClassification = new ClassificationClass();
const testTag1 = new TagClass({
  classification: testClassification.data.name,
});
const testTag2 = new TagClass({
  classification: testClassification.data.name,
});
const testGlossary = new Glossary();
const testGlossaryTerm1 = new GlossaryTerm(testGlossary);
const testGlossaryTerm2 = new GlossaryTerm(testGlossary);

const testCaseResult = {
  result: 'Found min=10001, max=27809 vs. the expected min=90001, max=96162.',
  testCaseStatus: 'Failed',
  testResultValue: [
    {
      name: 'minValueForMaxInCol',
      value: '10001',
    },
    {
      name: 'maxValueForMaxInCol',
      value: '27809',
    },
  ],
  timestamp: getCurrentMillis(),
};

test.describe(
  'Data Quality',
  {
    tag: [
      `${DOMAIN_TAGS.OBSERVABILITY}:Data_Quality`,
      PLAYWRIGHT_INGESTION_TAG_OBJ.tag,
    ],
  },
  () => {
    let table1: TableClass;
    let table2: TableClass;

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      table1 = new TableClass();
      table2 = new TableClass();
      await table1.create(apiContext);
      await table2.create(apiContext);
      const testCase = await table2.createTestCase(apiContext, {
        name: `email_column_values_to_be_in_set_${uuid()}`,
        entityLink: `<#E::table::${table2.entityResponseData?.['fullyQualifiedName']}::columns::${table2.entity?.columns[3].name}>`,
        parameterValues: [
          { name: 'allowedValues', value: '["gmail","yahoo","collate"]' },
        ],
        testDefinition: 'columnValuesToBeInSet',
      });

      // Create test case result
      await table2.addTestCaseResult(
        apiContext,
        testCase['fullyQualifiedName'],
        testCaseResult
      );

      // Create test tags and glossary terms
      await testClassification.create(apiContext);
      await testTag1.create(apiContext);
      await testTag2.create(apiContext);
      await testGlossary.create(apiContext);
      await testGlossaryTerm1.create(apiContext);
      await testGlossaryTerm2.create(apiContext);

      await afterAction();
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await table1.delete(apiContext);
      await table2.delete(apiContext);

      // Clean up test tags and glossary terms
      await testGlossaryTerm1.delete(apiContext);
      await testGlossaryTerm2.delete(apiContext);
      await testGlossary.delete(apiContext);
      await testTag1.delete(apiContext);
      await testTag2.delete(apiContext);
      await testClassification.delete(apiContext);

      await afterAction();
    });

    test.beforeEach(async ({ page }) => {
      await redirectToHomePage(page);
    });

    /**
     * Data Quality — Comprehensive Coverage
     * @description Validates test case creation, editing, deletion, and tagging across table and column levels.
     * Covers Data Quality tab interactions, incident navigation, and domain assignment.
     *
     * Preconditions
     * - Admin-authenticated session.
     * - Two tables created; table2 has a pre-existing test case with results.
     * - Classifications, tags, and glossary terms are provisioned.
     *
     * Coverage
     * - Test Cases: Create/Edit/Delete at table and column levels with tags and glossary terms.
     * - Data Quality Tab: Navigation, test case list, filtering, and sorting.
     * - Incidents: Breadcrumb navigation from test case to incident page.
     * - Domains: Assignment and filtering.
     *
     * API Interactions
     * - POST `/api/v1/dataQuality/testCases*` for test case creation/updates.
     * - GET `/api/v1/dataQuality/testCases*` for fetching test cases.
     * - GET/POST for tag and glossary term search and assignment.
     * - Ingestion pipeline endpoints for test case deployment.
     */

    /**
     * Table test case
     * @description Creates, edits, and deletes a table-level test case with tags and glossary terms.
     * Verifies incident breadcrumb navigation and test case property changes.
     */
    test('Table test case', async ({ page }) => {
      test.slow();

      const NEW_TABLE_TEST_CASE = {
        name: `table_column_name_to_exist_in_id_${uuid()}`,
        label: 'Table Column Name To Exist',
        type: 'tableColumnNameToExist',
        field: 'testCase',
        description: 'New table test case for TableColumnNameToExist',
      };
      await visitDataQualityTab(page, table1);

      await page.click('[data-testid="profiler-add-table-test-btn"]');
      await selectAddObservabilityFeature(page, ObservabilityFeature.TEST_CASE);

      /**
       * Step: Create table test case
       * @description Creates a table-level test case with name, type, parameters, tags, and glossary terms.
       * Deploys the test case via ingestion pipeline.
       */
      await test.step('Create', async () => {
        await page.fill(
          '[data-testid="test-case-name"] input',
          NEW_TABLE_TEST_CASE.name
        );
        await selectTestType(page, NEW_TABLE_TEST_CASE.label);
        await page.fill(
          '#testCaseFormV1_params_columnName',
          NEW_TABLE_TEST_CASE.field
        );
        await page
          .getByTestId('test-case-form-v1')
          .locator(descriptionBox)
          .fill(NEW_TABLE_TEST_CASE.description);

        // Add tags to test case
        await expect
          .poll(
            async () => {
              await page.getByTestId('tags-input').click();

              return page.getByTestId('search-input').isVisible();
            },
            { timeout: 10_000 }
          )
          .toBe(true);
        const tagsSearchResponse = page.waitForResponse(
          `/api/v1/search/query?q=*index=tag*`
        );
        await page.getByTestId('search-input').fill(testTag1.data.name);
        await tagsSearchResponse;
        await page
          .getByTestId(testTag1.responseData.fullyQualifiedName)
          .click();

        await dismissTagSuggestions(page);
        // Add glossary terms to test case
        await pickGlossaryTermInField(
          page,
          glossaryFieldTrigger(
            page.getByTestId('glossary-terms-selector'),
            'tag-suggestion'
          ),
          {
            name: testGlossaryTerm1.data.name,
            displayName: testGlossaryTerm1.responseData.displayName,
            fullyQualifiedName:
              testGlossaryTerm1.responseData.fullyQualifiedName ?? '',
          }
        );
        await submitTestCaseForm(page);

        await expect(page.getByTestId(NEW_TABLE_TEST_CASE.name)).toBeVisible();
      });

      /**
       * Step: Edit test case
       * @description Modifies test case parameters, replaces tags and glossary terms, and verifies updates persist.
       */
      await test.step('Edit', async () => {
        await page
          .getByTestId(`action-dropdown-${NEW_TABLE_TEST_CASE.name}`)
          .click();
        await page.click(`[data-testid="edit-${NEW_TABLE_TEST_CASE.name}"]`);

        await expect(
          page
            .getByRole('dialog')
            .getByText(`Edit ${NEW_TABLE_TEST_CASE.name}`, { exact: true })
        ).toBeVisible();

        await page.locator('#testCaseFormV1_params_columnName').clear();
        await page.fill('#testCaseFormV1_params_columnName', 'new_column_name');

        // Remove existing tag and add new one
        await page
          .locator('[data-testid="tags-selector"] [data-testid="filter-chip"]')
          .getByRole('button')
          .click();

        await expect
          .poll(
            async () => {
              await page.getByTestId('tags-input').click();

              return page.getByTestId('search-input').isVisible();
            },
            { timeout: 10_000 }
          )
          .toBe(true);
        const newTagsSearchResponse = page.waitForResponse(
          `/api/v1/search/query?q=*index=tag*`
        );
        await page.getByTestId('search-input').fill(testTag2.data.name);
        await newTagsSearchResponse;
        await page
          .getByTestId(testTag2.responseData.fullyQualifiedName)
          .click();

        await dismissTagSuggestions(page);

        // Remove existing glossary term and add new one
        const glossaryField = glossaryFieldTrigger(
          page.getByTestId('glossary-terms-selector'),
          'tag-suggestion'
        );
        await removeGlossaryTermChip(
          glossaryField,
          testGlossaryTerm1.responseData.displayName ??
            testGlossaryTerm1.data.name
        );
        await pickGlossaryTermInField(page, glossaryField, {
          name: testGlossaryTerm2.data.name,
          displayName: testGlossaryTerm2.responseData.displayName,
          fullyQualifiedName:
            testGlossaryTerm2.responseData.fullyQualifiedName ?? '',
        });

        const updateTestCaseResponse = page.waitForResponse(
          '/api/v1/dataQuality/testCases/*'
        );

        await page.getByTestId('create-btn').click();
        await updateTestCaseResponse;
        const updateSuccessMessage = 'Test case updated successfully.';
        await toastNotification(page, updateSuccessMessage);
        await waitForToastToDisappear(page, updateSuccessMessage);

        await page
          .getByTestId(`action-dropdown-${NEW_TABLE_TEST_CASE.name}`)
          .click();

        const testDefinitionResponse = page.waitForResponse(
          '/api/v1/dataQuality/testDefinitions/*'
        );
        await page.click(`[data-testid="edit-${NEW_TABLE_TEST_CASE.name}"]`);
        await testDefinitionResponse;

        await page.locator('#testCaseFormV1_params_columnName').waitFor();

        await expect(
          page.locator('#testCaseFormV1_params_columnName')
        ).toHaveValue('new_column_name');

        await page.getByRole('button', { name: 'Cancel' }).click();
      });

      /**
       * Step: Incident page redirect
       * @description Navigates to incident page via test case menu and verifies breadcrumb navigation.
       */
      await test.step('Redirect to IncidentPage and verify breadcrumb', async () => {
        await verifyIncidentBreadcrumbsFromTablePageRedirect(
          page,
          table1,
          NEW_TABLE_TEST_CASE.name
        );
      });

      /**
       * Step: Delete test case
       * @description Removes the test case and confirms deletion.
       */
      await test.step('Delete', async () => {
        await deleteTestCase(page, NEW_TABLE_TEST_CASE.name);
      });
    });

    /**
     * Column test case
     * @description Creates, edits, and deletes a column-level test case with tags and glossary terms.
     * Validates parameter changes and property persistence.
     */
    test('Column test case', async ({ page }) => {
      test.slow();

      const NEW_COLUMN_TEST_CASE = {
        name: 'email_column_value_lengths_to_be_between',
        column: table1.entity?.columns[3].name,
        type: 'columnValueLengthsToBeBetween',
        label: 'Column Value Lengths To Be Between',
        min: '3',
        max: '6',
        description: 'New table test case for columnValueLengthsToBeBetween',
      };

      await visitDataQualityTab(page, table1);
      await page.click('[data-testid="profiler-add-table-test-btn"]');
      await selectAddObservabilityFeature(page, ObservabilityFeature.TEST_CASE);
      await page
        .getByTestId('select-table-card')
        .getByText('Column Level')
        .click();

      /**
       * Step: Create column test case
       * @description Creates a column-level test case by selecting a column, configuring test parameters,
       * and adding tags and glossary terms.
       */
      await test.step('Create', async () => {
        const testDefinitionResponse = page.waitForResponse(
          '/api/v1/dataQuality/testDefinitions?limit=*&entityType=COLUMN&testPlatform=OpenMetadata&supportedDataType=VARCHAR&supportedService=Mysql*'
        );
        await page.click('[id="root\\/column"]');
        await page
          .getByRole('option')
          .filter({ hasText: NEW_COLUMN_TEST_CASE.column })
          .click();
        await testDefinitionResponse;

        await page.fill(
          '[data-testid="test-case-name"] input',
          NEW_COLUMN_TEST_CASE.name
        );
        await selectTestType(page, NEW_COLUMN_TEST_CASE.label);
        await page.fill(
          '#testCaseFormV1_params_minLength',
          NEW_COLUMN_TEST_CASE.min
        );
        await page.fill(
          '#testCaseFormV1_params_maxLength',
          NEW_COLUMN_TEST_CASE.max
        );
        await page
          .getByTestId('test-case-form-v1')
          .locator(descriptionBox)
          .fill(NEW_COLUMN_TEST_CASE.description);

        // Add tags to column test case
        await expect
          .poll(
            async () => {
              await page.getByTestId('tags-input').click();

              return page.getByTestId('search-input').isVisible();
            },
            { timeout: 5_000 }
          )
          .toBe(true);
        const columnTagsSearchResponse = page.waitForResponse(
          `/api/v1/search/query?q=*index=tag*`
        );
        await page.getByTestId('search-input').fill(testTag1.data.name);
        await columnTagsSearchResponse;
        await page
          .getByTestId(testTag1.responseData.fullyQualifiedName)
          .click();

        await dismissTagSuggestions(page);

        // Add glossary terms to column test case
        await pickGlossaryTermInField(
          page,
          glossaryFieldTrigger(
            page.getByTestId('glossary-terms-selector'),
            'tag-suggestion'
          ),
          {
            name: testGlossaryTerm1.data.name,
            displayName: testGlossaryTerm1.responseData.displayName,
            fullyQualifiedName:
              testGlossaryTerm1.responseData.fullyQualifiedName ?? '',
          }
        );

        await submitTestCaseForm(page);

        await expect(page.getByTestId(NEW_COLUMN_TEST_CASE.name)).toBeVisible();
      });

      await test.step('Edit', async () => {
        await page
          .getByTestId(`action-dropdown-${NEW_COLUMN_TEST_CASE.name}`)
          .click();
        await page.click(`[data-testid="edit-${NEW_COLUMN_TEST_CASE.name}"]`);
        await page.locator('#testCaseFormV1_params_minLength').waitFor();
        await page.locator('#testCaseFormV1_params_minLength').clear();
        await page.fill('#testCaseFormV1_params_minLength', '4');

        // Remove existing tag and add new one for column test case
        await page
          .locator('[data-testid="tags-selector"] [data-testid="filter-chip"]')
          .getByRole('button')
          .click();

        await expect
          .poll(
            async () => {
              await page.getByTestId('tags-input').click();

              return page.getByTestId('search-input').isVisible();
            },
            { timeout: 5_000 }
          )
          .toBe(true);
        const columnNewTagsSearchResponse = page.waitForResponse(
          `/api/v1/search/query?q=*index=tag*`
        );
        await page.getByTestId('search-input').fill(testTag2.data.name);
        await columnNewTagsSearchResponse;
        await page
          .getByTestId(testTag2.responseData.fullyQualifiedName)
          .click();

        await dismissTagSuggestions(page);

        // Remove existing glossary term and add new one for column test case
        const columnGlossaryField = glossaryFieldTrigger(
          page.getByTestId('glossary-terms-selector'),
          'tag-suggestion'
        );
        await removeGlossaryTermChip(
          columnGlossaryField,
          testGlossaryTerm1.responseData.displayName ??
            testGlossaryTerm1.data.name
        );
        await pickGlossaryTermInField(page, columnGlossaryField, {
          name: testGlossaryTerm2.data.name,
          displayName: testGlossaryTerm2.responseData.displayName,
          fullyQualifiedName:
            testGlossaryTerm2.responseData.fullyQualifiedName ?? '',
        });

        const updateTestCaseResponse = page.waitForResponse(
          '/api/v1/dataQuality/testCases/*'
        );

        await page.getByTestId('create-btn').click();
        await updateTestCaseResponse;
        await toastNotification(page, 'Test case updated successfully.');

        await page
          .getByTestId(`action-dropdown-${NEW_COLUMN_TEST_CASE.name}`)
          .click();

        const testDefinitionResponse = page.waitForResponse(
          '/api/v1/dataQuality/testDefinitions/*'
        );
        await page.click(`[data-testid="edit-${NEW_COLUMN_TEST_CASE.name}"]`);
        await testDefinitionResponse;
        await page.locator('#testCaseFormV1_params_minLength').waitFor();
        await expect(
          page.locator('#testCaseFormV1_params_minLength')
        ).toHaveValue('4');

        await page.locator('button').getByText('Cancel').click();
      });

      /**
       * Step: Incident page redirect
       * @description Navigates to incident page for the column test case and verifies breadcrumb.
       */
      await test.step('Redirect to IncidentPage and verify breadcrumb', async () => {
        await verifyIncidentBreadcrumbsFromTablePageRedirect(
          page,
          table1,
          NEW_COLUMN_TEST_CASE.name
        );
      });

      /**
       * Step: Delete column test case
       * @description Removes the column test case.
       */
      await test.step('Delete', async () => {
        await deleteTestCase(page, NEW_COLUMN_TEST_CASE.name);
      });
    });

    test('TestCase with Array params value', async ({ page }) => {
      test.slow();

      const testCase = table2.testCasesResponseData[0];
      const testCaseName = testCase?.['name'];
      await visitDataQualityTab(page, table2);

      await test.step('Array params value should be visible while editing the test case', async () => {
        await expect(
          page.locator(`[data-testid="${testCaseName}"]`)
        ).toBeVisible();

        await page.getByTestId(`action-dropdown-${testCaseName}`).click();

        await expect(
          page.locator(`[data-testid="edit-${testCaseName}"]`)
        ).toBeVisible();

        await page.click(`[data-testid="edit-${testCaseName}"]`);

        await expect(
          page.locator('#testCaseFormV1_params_allowedValues_0_value')
        ).toHaveValue('gmail');
        await expect(
          page.locator('#testCaseFormV1_params_allowedValues_1_value')
        ).toHaveValue('yahoo');
        await expect(
          page.locator('#testCaseFormV1_params_allowedValues_2_value')
        ).toHaveValue('collate');
      });

      await test.step('Validate patch request for edit test case', async () => {
        await page.fill(
          '[id="root\\/displayName"]',
          'Table test case display name'
        );

        // In edit mode the immutable table / column / test-type fields are
        // disabled react-aria comboboxes/selects: the prefilled value renders as
        // a chip/label inside the field container (the underlying input is hidden
        // and empty), so assert on the container text. The table chip shows the
        // fully qualified name (which contains the table name) and the test-type
        // chip shows the test definition name. The name field is a plain disabled
        // text input, so its value is asserted directly.
        await expect(page.getByTestId('selectedTable')).toContainText(
          table2.entityResponseData?.['name']
        );
        await expect(page.locator('[id="root\\/column"]')).toContainText(
          table2.entity?.columns[3].name
        );
        await expect(page.locator('[id="root\\/name"]')).toHaveValue(
          testCaseName
        );
        await expect(page.getByTestId('test-type')).toContainText(
          'columnValuesToBeInSet'
        );

        // Edit test case display name
        const updateTestCaseResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/dataQuality/testCases/') &&
            response.request().method() === 'PATCH'
        );

        await page.getByTestId('create-btn').click();
        const updateResponse1 = await updateTestCaseResponse;
        const body1 = await updateResponse1.request().postData();

        expect(body1).toEqual(
          JSON.stringify([
            {
              op: 'replace',
              path: '/displayName',
              value: 'Table test case display name',
            },
          ])
        );

        await page.getByTestId(`action-dropdown-${testCaseName}`).click();

        // Edit test case description
        const testDefinitionResponse = page.waitForResponse(
          '/api/v1/dataQuality/testDefinitions/*'
        );
        await page.click(`[data-testid="edit-${testCaseName}"]`);
        await testDefinitionResponse;
        await page
          .getByTestId('test-case-form-v1')
          .locator(descriptionBox)
          .fill('Test case description');
        const updateTestCaseResponse2 = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/dataQuality/testCases/') &&
            response.request().method() === 'PATCH'
        );

        await page.getByTestId('create-btn').click();
        const updateResponse2 = await updateTestCaseResponse2;
        const body2 = await updateResponse2.request().postData();

        expect(body2).toEqual(
          JSON.stringify([
            {
              op: 'add',
              path: '/description',
              value: '<p>Test case description</p>',
            },
          ])
        );

        await page.getByTestId(`action-dropdown-${testCaseName}`).click();

        // Edit test case parameter values
        const testDefinitionResponse3 = page.waitForResponse(
          '/api/v1/dataQuality/testDefinitions/*'
        );
        await page.click(`[data-testid="edit-${testCaseName}"]`);
        await testDefinitionResponse3;
        await page
          .locator('#testCaseFormV1_params_allowedValues_0_value')
          .clear();
        await page.fill('#testCaseFormV1_params_allowedValues_0_value', 'test');
        const updateTestCaseResponse3 = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/dataQuality/testCases/') &&
            response.request().method() === 'PATCH'
        );

        await page.getByTestId('create-btn').click();
        const updateResponse3 = await updateTestCaseResponse3;
        const body3 = await updateResponse3.request().postData();

        expect(body3).toEqual(
          JSON.stringify([
            {
              op: 'replace',
              path: '/parameterValues/0/value',
              value: '["test","yahoo","collate"]',
            },
          ])
        );
      });

      await test.step('Update test case display name from Data Quality page', async () => {
        const getTestCase = page.waitForResponse(
          '/api/v1/dataQuality/testCases/search/list?*'
        );
        await sidebarClick(page, SidebarItem.DATA_QUALITY);
        await page
          .getByRole('tab', { name: 'Test Cases', exact: true })
          .click();
        await getTestCase;
        const searchTestCaseResponse = page.waitForResponse(
          `/api/v1/dataQuality/testCases/search/list?*q=*${testCaseName}*`
        );
        await page.fill(
          '[data-testid="searchbar-component"] input',
          testCaseName
        );
        await searchTestCaseResponse;
        await waitForAllLoadersToDisappear(page);

        await page.getByTestId(`action-dropdown-${testCaseName}`).click();

        await page.click(`[data-testid="edit-${testCaseName}"]`);

        await expect(
          page
            .getByRole('dialog')
            .filter({ has: page.getByTestId('test-case-form-v1') })
        ).toBeVisible();

        await expect(page.locator('[id="root\\/displayName"]')).toHaveValue(
          'Table test case display name'
        );

        await page.locator('[id="root\\/displayName"]').clear();
        await page.fill('[id="root\\/displayName"]', 'Updated display name');

        await page.getByTestId('create-btn').click();
        await toastNotification(page, 'Test case updated successfully.');

        await expect(
          page.locator(`[data-testid="${testCaseName}"]`)
        ).toHaveText('Updated display name');
      });
    });

    test('shows exactly one banner for the latest test case run', async ({
      page,
    }) => {
      test.slow();

      const { apiContext, afterAction } = await getApiContext(page);
      const lastRunTable = new TableClass();

      try {
        await lastRunTable.create(apiContext);
        const testCase = await lastRunTable.createTestCase(apiContext, {
          name: `last_run_banner_${uuid()}`,
          testDefinition: 'tableRowCountToBeBetween',
          parameterValues: [
            { name: 'minValue', value: 1 },
            { name: 'maxValue', value: 100 },
          ],
        });
        const testCaseFqn = testCase['fullyQualifiedName'];
        const testCaseDetailsPath = `/test-case/${encodeURIComponent(
          testCaseFqn
        )}/test-case-results`;
        const banners = page.locator(
          '[data-testid^="test-case-last-run-banner-"][role="status"]'
        );
        const waitForTestCaseDetails = () =>
          page.waitForResponse((response) =>
            response.url().includes('/api/v1/dataQuality/testCases/name/')
          );

        await test.step('Show the no-run state before the first result', async () => {
          const testCaseDetailsResponse = waitForTestCaseDetails();
          await page.goto(testCaseDetailsPath, {
            waitUntil: 'domcontentloaded',
          });
          await testCaseDetailsResponse;

          const banner = await verifyTestCaseLastRunBanner(page, 'not-run-yet');

          await expect(banners).toHaveCount(1);
          await expect(banner).toContainText('Last run Not run yet');
          await expect(banner).toContainText(
            'This test has not run yet. Add it to a pipeline to start collecting results.'
          );
          await expect(banner.getByTestId('test-case-next-run')).toHaveText(
            /^Next · Not scheduled$/i
          );
        });

        const runResults = [
          {
            bannerStatus: 'failed' as const,
            result: 'Latest banner failed result',
            testCaseStatus: 'Failed',
            testResultValue: [],
            timestamp: getCurrentMillis(),
          },
          {
            bannerStatus: 'success' as const,
            result: 'Latest banner success result',
            testCaseStatus: 'Success',
            testResultValue: [],
            timestamp: getCurrentMillis() + 1_000,
          },
        ];

        for (const [index, runResult] of runResults.entries()) {
          await test.step(`Replace the banner with ${runResult.testCaseStatus}`, async () => {
            const { bannerStatus, ...resultPayload } = runResult;
            const resultResponse = await apiContext.post(
              `/api/v1/dataQuality/testCases/testCaseResults/${encodeURIComponent(
                testCaseFqn
              )}`,
              { data: resultPayload }
            );

            expect(resultResponse.ok()).toBeTruthy();

            const testCaseDetailsResponse = waitForTestCaseDetails();
            await page.reload({ waitUntil: 'domcontentloaded' });
            await testCaseDetailsResponse;

            const banner = await verifyTestCaseLastRunBanner(
              page,
              bannerStatus
            );

            await expect(banners).toHaveCount(1);
            await expect(banner).toContainText(
              `Last run ${runResult.testCaseStatus}`
            );
            await expect(banner).toContainText(runResult.result);

            if (index === 0) {
              await expect(banner).not.toContainText('Not run yet');
            } else {
              await expect(banner).not.toContainText(
                runResults[index - 1].result
              );
            }
          });
        }
      } finally {
        await lastRunTable.delete(apiContext);
        await afterAction();
      }
    });

    test('shows every section for a scheduled failed test case run', async ({
      page,
    }) => {
      test.slow();

      const { apiContext, afterAction } = await getApiContext(page);
      const failedRunTable = new TableClass();
      const failureResult =
        'Found 0 rows, but the scheduled test expected at least 1 row.';

      try {
        await failedRunTable.create(apiContext);
        await failedRunTable.createTestSuiteAndPipelines(apiContext);

        const testCase = await failedRunTable.createTestCase(apiContext, {
          name: `complete_failed_run_banner_${uuid()}`,
          testDefinition: 'tableRowCountToBeBetween',
          parameterValues: [
            { name: 'minValue', value: 1 },
            { name: 'maxValue', value: 100 },
          ],
        });
        const testCaseFqn = testCase['fullyQualifiedName'];
        const failedTimestamp = getCurrentMillis();

        await failedRunTable.addTestCaseResult(apiContext, testCaseFqn, {
          result: failureResult,
          testCaseStatus: 'Failed',
          // Named as ingestion names it, not after a parameter, so the banner
          // must read the expectation from the test's bounds.
          testResultValue: [{ name: 'rowCount', value: '0' }],
          timestamp: failedTimestamp,
        });
        await waitForIncidentToBeIndexed(
          apiContext,
          testCaseFqn,
          failedTimestamp
        );

        const testCaseDetailsResponse = page.waitForResponse((response) =>
          response.url().includes('/api/v1/dataQuality/testCases/name/')
        );
        await page.goto(
          `/test-case/${encodeURIComponent(testCaseFqn)}/test-case-results`,
          { waitUntil: 'domcontentloaded' }
        );
        await testCaseDetailsResponse;

        const banner = await verifyTestCaseLastRunBanner(page, 'failed');

        await expect(
          page.locator(
            '[data-testid^="test-case-last-run-banner-"][role="status"]'
          )
        ).toHaveCount(1);
        await expect(
          banner.getByTestId('test-case-last-run-icon')
        ).toBeVisible();
        await expect(
          banner.getByTestId('test-case-last-run-prefix')
        ).toHaveText('Last run');
        await expect(
          banner.getByTestId('test-case-last-run-status')
        ).toHaveText('Failed');
        await expect(
          banner.getByTestId('test-case-run-description')
        ).toHaveText(failureResult);
        await expect(
          banner.getByTestId('test-case-result-expected')
        ).toContainText('Result / Expected');
        await expect(banner.getByTestId('test-case-result-value')).toHaveText(
          '0 / 1 – 100'
        );
        await expect(banner.getByTestId('test-case-last-run-time')).toHaveText(
          customFormatDateTime(
            failedTimestamp,
            "MMM dd, yyyy, hh:mm a '(UTC'ZZ')'"
          )
        );
        await expect(banner.getByTestId('test-case-next-run')).toContainText(
          'Next · in '
        );
        await expect(
          banner.getByTestId('test-case-next-run')
        ).not.toContainText('Not scheduled');

        const incident = banner.getByTestId('test-case-last-run-incident');

        await expect(incident).toBeVisible();
        // The id is its own element now, so it carries no trailing separator.
        await expect(incident.getByTestId('test-case-incident-id')).toHaveText(
          /^INC-\d+$/
        );
        // What the test checks, and on which table, not the task's name. The
        // generated table name clamps the title, whose "more" toggle sits in
        // the same element.
        await expect(
          incident.getByTestId('test-case-incident-description')
        ).toContainText(
          `Row count vs. allowed range 1–100 on ${failedRunTable.entity.name}`
        );
        await expect(
          incident.getByTestId('test-case-incident-status')
        ).toHaveText('New');

        const viewIncidentButton = incident.getByTestId('view-incident-button');

        await expect(viewIncidentButton).toHaveText('View incident');
        await viewIncidentButton.click();
        // The link selects the incident's task on the Issues tab.
        await expect(page).toHaveURL(/\/issues\?taskId=[0-9a-f-]{36}$/);
        await expect(page.getByTestId('issue-tab-container')).toBeVisible();
      } finally {
        await failedRunTable.delete(apiContext);
        await afterAction();
      }
    });

    test(
      'TestCase filters',
      migratedTo.split(
        TEST_CASES_LIST_BROWSER_TEST,
        'TestCaseResourceIT#test_searchListFiltersByServiceTagTierPlatformTypeAndDomain'
      ),
      async ({ page, browser }) => {
        test.setTimeout(360000);

        const { apiContext, afterAction } = await getApiContext(page);
        const filterTable1 = new TableClass();

        await filterTable1.create(apiContext);
        const filterTable2 = {
          ...filterTable1.entity,
          name: `${filterTable1.entity.name}-model`,
        };
        const filterTable2Response = await apiContext
          .post('/api/v1/tables', {
            data: filterTable2,
          })
          .then((response) => response.json());
        const domain = new Domain();
        await domain.create(apiContext);

        // Add domain to table
        await filterTable1.visitEntityPage(page);
        await setDomain(page, domain.responseData);
        const testCases = [
          `pw_first_table_column_count_to_be_between_${uuid()}`,
          `pw_second_table_column_count_to_be_between_${uuid()}`,
          `pw_third_table_column_count_to_be_between_${uuid()}`,
        ];
        const smilerNameTestCase = testCases.map((test) => `${test}_version_2`);
        await filterTable1.patch({
          apiContext,
          patchData: [
            {
              op: 'add',
              path: '/tags/0',
              value: {
                tagFQN: 'PII.None',
                name: 'None',
                description: 'Non PII',
                source: 'Classification',
                labelType: 'Manual',
                state: 'Confirmed',
              },
            },
            {
              op: 'add',
              path: '/tags/1',
              value: {
                tagFQN: 'Tier.Tier2',
                name: 'Tier2',
                source: 'Classification',
                labelType: 'Manual',
                state: 'Confirmed',
              },
            },
          ],
        });
        await filterTable1.createTestSuiteAndPipelines(apiContext);

        const testCaseResult = {
          result:
            'Found min=10001, max=27809 vs. the expected min=90001, max=96162.',
          testCaseStatus: 'Failed',
          testResultValue: [
            {
              name: 'minValueForMaxInCol',
              value: '10001',
            },
            {
              name: 'maxValueForMaxInCol',
              value: '27809',
            },
          ],
          timestamp: getCurrentMillis(),
        };
        for (let i = 0; i < testCases.length; i++) {
          const testCase1 = await filterTable1.createTestCase(apiContext, {
            name: testCases[i],
          });
          await filterTable1.addTestCaseResult(
            apiContext,
            testCase1?.['fullyQualifiedName'],
            testCaseResult
          );
          const testCase2 = await filterTable1.createTestCase(apiContext, {
            name: smilerNameTestCase[i],
            entityLink: `<#E::table::${filterTable2Response?.['fullyQualifiedName']}>`,
          });
          await filterTable1.addTestCaseResult(
            apiContext,
            testCase2?.['fullyQualifiedName'],
            testCaseResult
          );
        }

        const verifyFilterTestCase = async (page: Page) => {
          for (const testCase of testCases) {
            const element = page.locator(`[data-testid="${testCase}"]`);

            await expect(element).toBeVisible();
          }
        };

        const verifyFilter2TestCase = async (page: Page, negation = false) => {
          for (const testCase of smilerNameTestCase) {
            const element = page.locator(`[data-testid="${testCase}"]`);
            if (negation) {
              await expect(element).not.toBeVisible();
            } else {
              await expect(element).toBeVisible();
            }
          }
        };

        let isolatedAdmin:
          | Awaited<ReturnType<typeof loginAsIsolatedAdmin>>
          | undefined;

        try {
          await sidebarClick(page, SidebarItem.DATA_QUALITY);

          await page.click('[data-testid="test-cases"]');
          await waitForAllLoadersToDisappear(page);

          // get all the filters; Last Run is already on by default, so clicking it would hide it
          await page.click('[data-testid="advanced-filter"]');
          await page
            .getByTestId('advanced-filter-option-testPlatforms')
            .click();
          await page.click('[data-testid="advanced-filter"]');
          await page.getByTestId('advanced-filter-option-serviceName').click();
          await page.click('[data-testid="advanced-filter"]');
          await page.getByTestId('advanced-filter-option-tier').click();

          // Test case search filter
          const searchTestCaseResponse = page.waitForResponse(
            (url) =>
              url.url().includes('/api/v1/dataQuality/testCases/search/list') &&
              url.url().includes(testCases[0])
          );
          await page
            .getByTestId('searchbar-component')
            .locator('input')
            .fill(testCases[0]);
          await searchTestCaseResponse;

          await expect(
            page.locator(`[data-testid="${testCases[0]}"]`)
          ).toBeVisible();

          // clear the search filter
          const getTestCaseResponse = page.waitForResponse(
            '/api/v1/dataQuality/testCases/search/list?*'
          );
          await page
            .getByTestId('searchbar-component')
            .locator('input')
            .clear();
          await getTestCaseResponse;

          // A pasted URL is full of Lucene reserved characters. The server parses `q` as literal
          // text, so it must answer 200 where a query_string returned a 500 query_shard_exception.
          // This is the only test covering the UI and the server composing on a real stack.
          const pastedUrl = 'https://localhost:8585/table/orders';
          const reservedCharSearchResponse = page.waitForResponse(
            (response) =>
              response
                .url()
                .includes('/api/v1/dataQuality/testCases/search/list') &&
              response.url().includes('8585')
          );
          await page
            .getByTestId('searchbar-component')
            .locator('input')
            .fill(pastedUrl);
          const reservedCharSearch = await reservedCharSearchResponse;

          // The term must reach the API verbatim: the UI no longer escapes or wraps it, so any
          // reintroduced client-side escaping fails here rather than silently changing the query.
          expect(decodeURIComponent(reservedCharSearch.url())).toContain(
            pastedUrl
          );
          expect(reservedCharSearch.status()).toBe(200);

          // clear the reserved-character search
          const clearReservedCharSearch = page.waitForResponse(
            '/api/v1/dataQuality/testCases/search/list?*'
          );
          await page
            .getByTestId('searchbar-component')
            .locator('input')
            .clear();
          await clearReservedCharSearch;

          // Test case filter by service name
          const serviceResponse = page.waitForResponse(
            '/api/v1/search/query?q=*index=databaseService*'
          );
          await page
            .getByTestId('service-select-filter')
            .getByRole('combobox')
            .fill(filterTable1.service.name);
          await serviceResponse;

          const testCaseByServiceName = page.waitForResponse(
            `/api/v1/dataQuality/testCases/search/list?*serviceName=${filterTable1.service.name}*`
          );
          await page
            .getByRole('listbox')
            .getByRole('option', {
              name: filterTable1.service.name,
              exact: true,
            })
            .click();
          await testCaseByServiceName;
          await verifyFilterTestCase(page);
          await verifyFilter2TestCase(page);

          // remove service filter
          const getTestCase = page.waitForResponse(
            '/api/v1/dataQuality/testCases/search/list?*'
          );
          await page
            .getByRole('button', { name: 'Clear Service', exact: true })
            .click();
          await getTestCase;

          // Test case filter by Tags
          const tagResponse = page.waitForResponse(
            '/api/v1/search/query?q=*index=tag*'
          );
          await page
            .getByTestId('tags-select-filter')
            .getByRole('combobox')
            .fill('PII.None');
          await tagResponse;

          const getTestCaseByTag = page.waitForResponse(
            '/api/v1/dataQuality/testCases/search/list?*tags=PII.None*'
          );
          await page
            .getByRole('listbox')
            .getByRole('option', { name: 'PII.None', exact: true })
            .click();
          await getTestCaseByTag;
          await page.keyboard.press('Escape');
          await verifyFilterTestCase(page);
          await verifyFilter2TestCase(page, true);

          // remove tags filter
          const getTestCaseWithoutTag = page.waitForResponse(
            '/api/v1/dataQuality/testCases/search/list?*'
          );
          await page
            .getByRole('button', { name: 'Clear Tags', exact: true })
            .click();
          await getTestCaseWithoutTag;

          // Test case filter by Tier

          await page
            .getByTestId('tier-select-filter')
            .getByRole('combobox')
            .fill('Tier2');
          const getTestCaseByTier = page.waitForResponse(
            '/api/v1/dataQuality/testCases/search/list?*tier=Tier.Tier2*'
          );
          await page
            .getByRole('listbox')
            .getByRole('option')
            .filter({ has: page.getByText('Tier.Tier2', { exact: true }) })
            .click();
          await getTestCaseByTier;
          await verifyFilterTestCase(page);
          await verifyFilter2TestCase(page, true);

          // remove tier filter
          const getTestCaseWithoutTier = page.waitForResponse(
            '/api/v1/dataQuality/testCases/search/list?*'
          );
          await page
            .getByRole('button', { name: 'Clear Tier', exact: true })
            .click();
          await getTestCaseWithoutTier;

          // Test case filter by table name
          const tableSearchResponse = page.waitForResponse(
            `/api/v1/search/query?q=*index=table*`
          );
          await page
            .getByTestId('table-select-filter')
            .getByRole('combobox')
            .fill(filterTable1.entity.name);
          await tableSearchResponse;
          const getTestCaseByTable = page.waitForResponse(
            `/api/v1/dataQuality/testCases/search/list?*entityLink=*${filterTable1.entity.name}*`
          );

          await page
            .getByRole('listbox')
            .getByRole('option')
            .filter({
              has: page.getByText(
                filterTable1.entityResponseData.fullyQualifiedName!,
                { exact: true }
              ),
            })
            .click();
          await getTestCaseByTable;
          await verifyFilterTestCase(page);
          await verifyFilter2TestCase(page, true);

          // Test case filter by test type column
          const testCaseTypeByColumn = page.waitForResponse(
            `/api/v1/dataQuality/testCases/search/list?*testCaseType=column*`
          );
          await page.getByTestId('test-case-type-select-filter').click();
          await page
            .getByRole('listbox')
            .getByRole('option', { name: 'Column', exact: true })
            .click();
          await testCaseTypeByColumn;

          await expect(
            page.locator('[data-testid="empty-placeholder"]')
          ).toBeVisible();

          // Test case filter by test type table
          const testCaseTypeByTable = page.waitForResponse(
            `/api/v1/dataQuality/testCases/search/list?*testCaseType=table*`
          );
          await page.getByTestId('test-case-type-select-filter').click();
          await page
            .getByRole('listbox')
            .getByRole('option', { name: 'Table', exact: true })
            .click();
          await testCaseTypeByTable;
          await verifyFilterTestCase(page);

          // Test case filter by test type all
          const testCaseTypeByAll = page.waitForResponse(
            `/api/v1/dataQuality/testCases/search/list?*testCaseType=all*`
          );
          await page.getByTestId('test-case-type-select-filter').click();
          await page
            .getByRole('listbox')
            .getByRole('option', { name: 'All', exact: true })
            .click();
          await testCaseTypeByAll;

          // Test case filter by status
          const testCaseStatusBySuccess = page.waitForResponse((response) => {
            const url = new URL(response.url());

            return (
              url.pathname === '/api/v1/dataQuality/testCases/search/list' &&
              url.searchParams.get('testCaseStatus') === 'Success'
            );
          });
          const statusFilter = page.getByTestId('status-select-filter');
          await statusFilter.getByRole('combobox').click();
          await page
            .getByRole('listbox')
            .getByRole('option', { name: 'Success', exact: true })
            .click();
          await testCaseStatusBySuccess;

          await expect(
            page.locator('[data-testid="empty-placeholder"]')
          ).toBeVisible();

          // Adding Failed must retain Success because selected statuses are combined with OR.
          const testCaseStatusesBySuccessAndFailed = page.waitForResponse(
            (response) => {
              const url = new URL(response.url());

              return (
                url.pathname === '/api/v1/dataQuality/testCases/search/list' &&
                url.searchParams.get('testCaseStatus') === 'Success,Failed'
              );
            }
          );
          await statusFilter.getByRole('combobox').click();
          await page
            .getByRole('listbox')
            .getByRole('option', { name: 'Failed', exact: true })
            .click();
          await testCaseStatusesBySuccessAndFailed;
          await page.keyboard.press('Escape');
          await verifyFilterTestCase(page);
          await verifyFilter2TestCase(page, true);

          // Test case filter by platform
          const testCasePlatformByDBT = page.waitForResponse(
            `/api/v1/dataQuality/testCases/search/list?*testPlatforms=dbt*`
          );
          await page.getByTestId('platform-select-filter').click();
          await page
            .getByRole('listbox')
            .getByRole('option', { name: 'dbt', exact: true })
            .click();
          await testCasePlatformByDBT;
          await page.keyboard.press('Escape');

          await expect(
            page.locator('[data-testid="empty-placeholder"]')
          ).toBeVisible();

          const getTestCaseWithoutPlatform = page.waitForResponse(
            '/api/v1/dataQuality/testCases/search/list?*'
          );
          await page
            .getByRole('button', { name: 'Clear Platform', exact: true })
            .click();
          await getTestCaseWithoutPlatform;
          const testCasePlatformByOpenMetadata = page.waitForResponse(
            `/api/v1/dataQuality/testCases/search/list?*testPlatforms=OpenMetadata*`
          );
          await page.getByTestId('platform-select-filter').click();
          await page
            .getByRole('listbox')
            .getByRole('option', { name: 'OpenMetadata', exact: true })
            .click();
          await testCasePlatformByOpenMetadata;
          await clickOutside(page);
          await verifyFilterTestCase(page);
          await verifyFilter2TestCase(page, true);
          const url = page.url();
          await page.reload({ waitUntil: 'domcontentloaded' });

          expect(page.url()).toBe(url);

          await page.getByTestId('advanced-filter').click();
          await page
            .getByTestId('advanced-filter-option-testPlatforms')
            .click();

          await expect(
            page.getByTestId('platform-select-filter')
          ).not.toBeVisible();

          await page.reload({ waitUntil: 'domcontentloaded' });

          await expect(
            page.getByTestId('advanced-filter-option-tier')
          ).not.toBeVisible();

          // Apply domain globally. The pick is saved on the user, so make it as a throwaway admin;
          // picking as the shared admin would narrow every concurrent spec's lists.
          isolatedAdmin = await loginAsIsolatedAdmin(browser);
          const domainPage = isolatedAdmin.page;
          await sidebarClick(domainPage, SidebarItem.DATA_QUALITY);
          await selectDomainFromNavbar(domainPage, domain.responseData);

          await domainPage.click('[data-testid="test-cases"]');
          await waitForAllLoadersToDisappear(domainPage);
          await verifyFilterTestCase(domainPage);
          await verifyFilter2TestCase(domainPage, true);
          await visitDataQualityTab(domainPage, filterTable1);
          const searchTestCase = domainPage.waitForResponse(
            (url) =>
              url.url().includes('/api/v1/dataQuality/testCases/search/list') &&
              url.url().includes(testCases[0])
          );
          await domainPage
            .getByTestId('table-profiler-container')
            .getByRole('textbox', { name: 'Search test case' })
            .fill(testCases[0]);
          await searchTestCase;

          await expect(
            domainPage.locator(`[data-testid="${testCases[0]}"]`)
          ).toBeVisible();
          await expect(
            domainPage.locator(`[data-testid="${testCases[1]}"]`)
          ).not.toBeVisible();
          await expect(
            domainPage.locator(`[data-testid="${testCases[2]}"]`)
          ).not.toBeVisible();
        } finally {
          // Deleting the isolated admin also drops its saved pick.
          await isolatedAdmin?.afterAction();
          await filterTable1.delete(apiContext);
          await domain.delete(apiContext);
          await afterAction();
        }
      }
    );

    test(
      'Pagination functionality in test cases list',
      migratedTo.browser(TEST_CASES_LIST_BROWSER_TEST),
      async ({ page }) => {
        test.slow();

        const { apiContext, afterAction } = await getApiContext(page);
        const paginationTable = new TableClass();

        try {
          await paginationTable.create(apiContext);
          await paginationTable.createTestSuiteAndPipelines(apiContext);

          // Create multiple test cases to ensure pagination is always visible
          const testCaseCount = 25; // Create enough test cases to trigger pagination

          for (let i = 0; i < testCaseCount; i++) {
            await paginationTable.createTestCase(apiContext, {
              name: `pagination-test-case-${i + 1}-${uuid()}`,
              testDefinition: 'tableRowCountToBeBetween',
              parameterValues: [
                { name: 'minValue', value: 10 + i },
                { name: 'maxValue', value: 100 + i },
              ],
            });
          }

          await sidebarClick(page, SidebarItem.DATA_QUALITY);
          await page.click('[data-testid="test-cases"]');

          await waitForAllLoadersToDisappear(page);

          await test.step('Verify pagination controls are visible', async () => {
            await expect(
              page.locator('[data-testid="pagination"]')
            ).toBeVisible();
            await expect(
              page.locator('[data-testid="previous"]')
            ).toBeVisible();
            await expect(page.locator('[data-testid="next"]')).toBeVisible();
            await expect(
              page.locator('[data-testid="page-indicator"]')
            ).toBeVisible();
          });

          await test.step('Verify first page state', async () => {
            await expect(
              page.locator('[data-testid="previous"]')
            ).toBeDisabled();
            await expect(
              page.locator('[data-testid="next"]')
            ).not.toBeDisabled();
            await expect(
              page.locator('[data-testid="page-indicator"]')
            ).toContainText('1 of');
          });

          await test.step('Navigate to next page', async () => {
            const nextPageResponse = page.waitForResponse(
              '/api/v1/dataQuality/testCases/search/list?*'
            );
            await page.click('[data-testid="next"]');
            await nextPageResponse;

            await expect(
              page.locator('[data-testid="previous"]')
            ).not.toBeDisabled();
            await expect(
              page.locator('[data-testid="page-indicator"]')
            ).toContainText('2 of');
          });

          await test.step('Navigate back to previous page', async () => {
            const prevPageResponse = page.waitForResponse(
              '/api/v1/dataQuality/testCases/search/list?*'
            );
            await page.click('[data-testid="previous"]');
            await prevPageResponse;

            await expect(
              page.locator('[data-testid="previous"]')
            ).toBeDisabled();
            await expect(
              page.locator('[data-testid="page-indicator"]')
            ).toContainText('1 of');
          });

          await test.step('Searching from a later page resets to the first page', async () => {
            const testCaseName = paginationTable.testCasesResponseData[0].name;
            const searchBar = page.getByTestId('searchbar');
            const isListResponse = (url: URL) =>
              url.pathname.endsWith('/dataQuality/testCases/search/list');

            const nextPageResponse = page.waitForResponse(
              '/api/v1/dataQuality/testCases/search/list?*'
            );
            await page.getByTestId('next').click();
            await nextPageResponse;

            await expect(page.getByTestId('page-indicator')).toContainText(
              '2 of'
            );

            const searchResponse = page.waitForResponse((response) => {
              const url = new URL(response.url());

              return (
                isListResponse(url) &&
                url.searchParams.get('q') === testCaseName
              );
            });
            await searchBar.fill(testCaseName);
            expect((await searchResponse).status()).toBe(200);
            await waitForAllLoadersToDisappear(page);

            // Keeping the page-2 offset for this single-result search rendered the
            // "No matching test cases" empty state instead (issue #33322).
            await expect(page.getByTestId(testCaseName)).toBeVisible();

            const clearSearchResponse = page.waitForResponse((response) => {
              const url = new URL(response.url());

              return isListResponse(url) && !url.searchParams.has('q');
            });
            await searchBar.clear();
            await clearSearchResponse;
            await waitForAllLoadersToDisappear(page);

            await expect(page.getByTestId('page-indicator')).toContainText(
              '1 of'
            );
          });

          await test.step('Test page size dropdown', async () => {
            const pageSizeDropdown = page.getByTestId(
              'page-size-selection-dropdown'
            );
            const pageSizeMenu = page
              .getByRole('menu')
              .filter({ hasText: '/ Page' });

            await expect(pageSizeDropdown).toBeVisible();

            await pageSizeDropdown.click();
            await expect(pageSizeMenu).toBeVisible();

            await expect(pageSizeMenu.getByRole('menuitem')).toHaveCount(3);
          });
        } finally {
          await paginationTable.delete(apiContext);
          await afterAction();
        }
      }
    );

    test('Editing display name does not emit a phantom tags patch op', async ({
      page,
    }) => {
      test.slow();

      const { apiContext, afterAction } = await getApiContext(page);
      const phantomTagsTable = new TableClass();

      try {
        await phantomTagsTable.create(apiContext);
        await phantomTagsTable.createTestCase(apiContext, {
          name: `phantom_tags_test_case_${uuid()}`,
          entityLink: `<#E::table::${phantomTagsTable.entityResponseData?.['fullyQualifiedName']}::columns::${phantomTagsTable.entity?.columns[3].name}>`,
          parameterValues: [
            { name: 'allowedValues', value: '["gmail","yahoo","collate"]' },
          ],
          testDefinition: 'columnValuesToBeInSet',
        });

        const testCaseName =
          phantomTagsTable.testCasesResponseData[0]?.['name'];

        // Drop `tags` from the list response to mimic the search-backed
        // listing that omits relationship fields, reproducing the regression.
        await page.route(
          /dataQuality\/testCases\/search\/list/,
          async (route) => {
            const response = await route.fetch();
            const json = await response.json();
            json.data = (json.data ?? []).map(
              (item: Record<string, unknown>) => {
                const strippedItem = { ...item };
                delete strippedItem.tags;

                return strippedItem;
              }
            );
            await route.fulfill({ json, response });
          }
        );

        await visitDataQualityTab(page, phantomTagsTable);

        await expect(
          page.locator(`[data-testid="${testCaseName}"]`)
        ).toBeVisible();

        await page.getByTestId(`action-dropdown-${testCaseName}`).click();
        await page.click(`[data-testid="edit-${testCaseName}"]`);

        await page.fill(
          '[id="root\\/displayName"]',
          'Phantom tags display name'
        );

        const updateResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/dataQuality/testCases/') &&
            response.request().method() === 'PATCH'
        );
        await page.getByTestId('create-btn').click();
        const patchRequest = await updateResponse;
        const patchBody = JSON.parse(
          (await patchRequest.request().postData()) ?? '[]'
        );

        expect(
          patchBody.some((op: { path: string }) => op.path === '/tags')
        ).toBe(false);
        expect(patchBody).toContainEqual({
          op: 'replace',
          path: '/displayName',
          value: 'Phantom tags display name',
        });
      } finally {
        await phantomTagsTable.delete(apiContext);
        await afterAction();
      }
    });

    test('Test result tooltip stays fixed while the pointer enters its incident link', async ({
      browser,
      page,
    }) => {
      const { apiContext, afterAction } = await createNewPage(browser);
      const tooltipTable = new TableClass();

      try {
        await tooltipTable.create(apiContext);
        const testCase = await tooltipTable.createTestCase(apiContext);
        const testCaseFqn = testCase.fullyQualifiedName as string;
        const failedAt = Date.now();

        await tooltipTable.addTestCaseResult(apiContext, testCaseFqn, {
          result: 'Row count was outside the expected range.',
          testCaseStatus: 'Failed',
          testResultValue: [{ name: 'rowCount', value: '10' }],
          timestamp: failedAt,
        });
        await waitForIncidentToBeIndexed(apiContext, testCaseFqn, failedAt);

        const detailsResponse = waitForTestCaseDetailsResponse(page);
        const resultsResponse = waitForResponseWithStatus(
          page,
          (response) =>
            response.request().method() === 'GET' &&
            response
              .url()
              .includes('/api/v1/dataQuality/testCases/testCaseResults/'),
          200
        );

        await page.goto(
          `/test-case/${encodeURIComponent(testCaseFqn)}/test-case-results`,
          { waitUntil: 'domcontentloaded' }
        );
        await Promise.all([detailsResponse, resultsResponse]);
        await waitForAllLoadersToDisappear(page);

        const plot = page
          .getByTestId('graph-container')
          .getByRole('group', { name: 'Test Case Results' });
        const tooltip = page.getByTestId('test-summary-tooltip');

        await expect(plot).toBeVisible();
        await plot.scrollIntoViewIfNeeded();
        const plotBox = await plot.boundingBox();

        if (!plotBox) {
          throw new Error(
            'Expected the test result chart to have a bounding box'
          );
        }

        // A chart position with no run under it must not open a tooltip.
        await page.mouse.move(
          plotBox.x + plotBox.width / 2,
          plotBox.y + plotBox.height * 0.1
        );
        await expect(tooltip).toBeHidden();

        // Runs are SVG paths with no node per dot, so the keyboard opens the
        // newest run's tooltip. Focus alone may not count as :focus-visible,
        // so End is what starts the navigation.
        await plot.focus();
        await page.keyboard.press('End');
        await expect(tooltip).toBeVisible();

        const incidentLink = tooltip.locator('a.tooltip-incident-link');

        await expect(incidentLink).toBeVisible();
        // The tooltip must stay put while the pointer travels onto the link.
        await incidentLink.hover();
        await expect(incidentLink).toBeVisible();
        await expect
          .poll(() =>
            incidentLink.evaluate((element) => element.matches(':hover'))
          )
          .toBe(true);

        const incidentHref = await incidentLink.getAttribute('href');

        if (!incidentHref) {
          throw new Error('Expected the incident link to have a destination');
        }

        await Promise.all([
          page.waitForURL((url) => url.pathname === incidentHref, {
            waitUntil: 'domcontentloaded',
          }),
          incidentLink.click(),
        ]);
      } finally {
        await tooltipTable.delete(apiContext);
        await afterAction();
      }
    });
  }
);

test.describe(
  'Test Cases Last Run filter',
  { tag: [`${DOMAIN_TAGS.OBSERVABILITY}:Data_Quality`] },
  () => {
    const isTestCaseList = (url: string) =>
      url.includes('/api/v1/dataQuality/testCases/search/list');

    test(
      'Classic mode shows Last Run as All time and clears back to it',
      migratedTo.browser(TEST_CASES_LIST_BROWSER_TEST),
      async ({ page }) => {
        await page.goto('/data-quality/test-cases');
        await waitForAllLoadersToDisappear(page);
        const lastRun = page.getByTestId('date-picker-menu');

        await expect(lastRun).toContainText('All time');

        const filteredList = page.waitForResponse(
          (r) => isTestCaseList(r.url()) && r.url().includes('startTimestamp')
        );
        await lastRun.click();
        await page.getByRole('menuitem', { name: 'Last 7 days' }).click();
        expect((await filteredList).status()).toBe(200);

        await expect(lastRun).toContainText('Last 7 days');

        const unfilteredList = page.waitForResponse(
          (r) => isTestCaseList(r.url()) && !r.url().includes('startTimestamp')
        );
        await page.getByTestId('clear-date-picker').click();
        expect((await unfilteredList).status()).toBe(200);

        await expect(lastRun).toContainText('All time');
      }
    );

    test(
      'AI mode shows Last Run as All time and clears back to it',
      migratedTo.browser(TEST_CASES_LIST_BROWSER_TEST),
      async ({ page }) => {
        await enableAiAppMode(page);
        await page.goto('/observability/data-quality/test-cases');
        await waitForAllLoadersToDisappear(page);
        const lastRun = page
          .getByRole('group', { name: 'Date range picker' })
          .getByRole('button');

        await expect(lastRun).toHaveText('Last Run: All time');

        const filteredList = page.waitForResponse(
          (r) => isTestCaseList(r.url()) && r.url().includes('startTimestamp')
        );
        await lastRun.click();
        await page
          .getByRole('button', { name: 'This week', exact: true })
          .click();
        await page.getByRole('button', { name: 'Apply', exact: true }).click();
        expect((await filteredList).status()).toBe(200);

        await expect(lastRun).not.toHaveText('Last Run: All time');
        await expect(page.getByTestId('clear-date-filter')).toBeVisible();

        const unfilteredList = page.waitForResponse(
          (r) => isTestCaseList(r.url()) && !r.url().includes('startTimestamp')
        );
        await page.getByTestId('clear-date-filter').click();
        expect((await unfilteredList).status()).toBe(200);

        await expect(lastRun).toHaveText('Last Run: All time');
      }
    );
  }
);
