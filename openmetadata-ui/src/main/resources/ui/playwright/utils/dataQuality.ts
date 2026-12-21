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
import { APIRequestContext, expect, Page, Response } from '@playwright/test';
import { ACTION_TIMEOUT } from '../constant/common';
import { SidebarItem } from '../constant/sidebar';
import { TableClass } from '../support/entity/TableClass';
import { chooseSelectOption, uuid } from './common';
import { waitForAllLoadersToDisappear } from './entity';
import { expectScheduleFrequencySelected } from './scheduleInterval';
import { sidebarClick } from './sidebar';
import { submitTestCaseForm } from './testCases';
import { waitForResponseWithStatus } from './waitHelpers';

/**
 * Selects a test type from the "Select Test Type" field. The field is a
 * searchable autocomplete, so we type the label to filter the list before
 * picking the option — relying on the option being present in the full
 * (scrollable, height-capped) list is brittle and regresses whenever the
 * field's rendering changes. `label` is the test type's display name, which is
 * also what the option is matched by. The test definitions are refetched as
 * the level and column settle, so an option click can land as the list is
 * replaced and pick nothing; retry until the picked chip shows.
 */
export const selectTestType = async (page: Page, label: string) => {
  const testType = page.getByTestId('test-type');
  await page.fill('[id="root\\/testType"]', label);
  await chooseSelectOption(
    testType,
    page.getByRole('option').filter({ hasText: label }).first(),
    testType
      .getByTestId('autocomplete-selected-item')
      .filter({ hasText: label })
  );
};

/**
 * The test case drawer's Form Hint panel titles its doc with the active
 * field's label. includeHidden: an open select's listbox aria-hides the rest
 * of the page, the hint included, while it is still on screen.
 */
export const expectFormHint = async (page: Page, heading: string) => {
  await expect(
    page
      .getByRole('note', { includeHidden: true })
      .getByRole('heading', { name: heading, exact: true, includeHidden: true })
  ).toBeVisible();
};

/**
 * Escape must target an open picker: otherwise it bubbles to the parent drawer.
 */
export const dismissTagSuggestions = async (page: Page) => {
  const pickerSearch = page.getByTestId('search-input');
  if (await pickerSearch.isVisible()) {
    await pickerSearch.press('Escape');
  }
  await expect(pickerSearch).toBeHidden();
};

export enum ObservabilityFeature {
  TEST_CASE = 'Test case',
  CUSTOM_METRIC = 'Custom Metric',
}

export const clickUpdateButton = async (page: Page) => {
  const updateTestCaseResponse = page.waitForResponse(
    (response: Response) =>
      response.url().includes('/api/v1/dataQuality/testCases') &&
      response.request().method() === 'PATCH'
  );
  await page.getByTestId('create-btn').click();
  const response = await updateTestCaseResponse;

  expect(response.status()).toBe(200);
};

export const selectAddObservabilityFeature = async (
  page: Page,
  featureName: ObservabilityFeature
) => {
  await page.getByRole('menuitemradio', { name: featureName }).click();
};

export const clickEditTestCaseButton = async (
  page: Page,
  testCaseName: string
) => {
  const testDefinitionResponse = page.waitForResponse(
    '/api/v1/dataQuality/testDefinitions/*'
  );
  await page.getByTestId(`action-dropdown-${testCaseName}`).click();
  await page.getByTestId(`edit-${testCaseName}`).click();
  await testDefinitionResponse;
};

export const clickCreateTestCaseButton = async (
  page: Page,
  testCaseName: string
) => {
  await submitTestCaseForm(page);

  const testCaseResponse = page.waitForResponse(
    '/api/v1/dataQuality/testCases/search/list?*fields=*'
  );
  await page.getByRole('tab', { name: 'Data Quality' }).click();
  await testCaseResponse;

  await expect(page.getByTestId(testCaseName)).toBeVisible();
};

export const visitCreateTestCasePanelFromEntityPage = async (
  page: Page,
  table: TableClass
) => {
  await table.visitEntityPage(page);
  const profileResponse = page.waitForResponse(
    `/api/v1/tables/${encodeURIComponent(
      table.entityResponseData?.['fullyQualifiedName'] ?? ''
    )}/tableProfile/latest?includeColumnProfile=false`
  );
  await page.getByTestId('profiler').getByText('Data Observability').click();
  await profileResponse;
  await page.getByRole('tab', { name: 'Table Profile' }).click();

  await page.getByTestId('profiler-add-table-test-btn').click();
  const testCaseDoc = page.waitForResponse(
    '/locales/en-US/OpenMetadata/TestCaseForm.md'
  );
  await selectAddObservabilityFeature(page, ObservabilityFeature.TEST_CASE);
  await testCaseDoc;
};

export const addTestCaseToLogicalTestSuite = async (
  page: Page,
  testSuiteName: string,
  testCaseName: string
) => {
  await page.goto(`test-suites/${testSuiteName}`, {
    waitUntil: 'domcontentloaded',
  });
  await waitForAllLoadersToDisappear(page);
  const testCaseResponse = page.waitForResponse(
    '/api/v1/dataQuality/testCases/search/list*'
  );
  await page.click('[data-testid="add-test-case-btn"]');
  await testCaseResponse;
  await page
    .locator("[data-testid='test-case-selection-card'] [data-testid='loader']")
    .waitFor({ state: 'detached' });

  const getTestCase = page.waitForResponse(
    `/api/v1/dataQuality/testCases/search/list?*`
  );
  await page.fill('[data-testid="searchbar"]', testCaseName);
  await getTestCase;

  await page.click(`[data-testid="${testCaseName}"]`);
  const updateTestCase = page.waitForResponse(
    '/api/v1/dataQuality/testCases/logicalTestCases/bulk'
  );
  await page.click('[data-testid="submit"]');
  await updateTestCase;
  await page
    .locator('[data-testid="test-case-selection-card"]')
    .waitFor({ state: 'detached' });
};

export const removeTestCasesFromLogicalTestSuite = async (
  page: Page,
  testCaseNames: string[]
) => {
  for (const name of testCaseNames) {
    await page.getByTestId(`action-dropdown-${name}`).click();
    await page.click(`[data-testid="remove-${name}"]`);
    const removeResponse = page.waitForResponse(
      '/api/v1/dataQuality/testCases/logicalTestCases/*/*'
    );
    await page.click('[data-testid="save-button"]');
    await removeResponse;
  }
};

const ACTION_DROPDOWN_PREFIX = 'action-dropdown-';

export const removeFirstNTestCasesFromLogicalTestSuite = async (
  page: Page,
  count: number
) => {
  const rowActionDropdown = page
    .locator('[data-testid="test-case-table"] tbody')
    .locator(`[data-testid^="${ACTION_DROPDOWN_PREFIX}"]`);

  for (let i = 0; i < count; i++) {
    const trigger = rowActionDropdown.first();
    await trigger.waitFor({ state: 'visible' });
    const fullTestId = await trigger.getAttribute('data-testid');
    const name = fullTestId?.slice(ACTION_DROPDOWN_PREFIX.length) ?? '';

    await trigger.click();
    await page.getByTestId(`remove-${name}`).click();
    const removeResponse = page.waitForResponse(
      '/api/v1/dataQuality/testCases/logicalTestCases/*/*'
    );
    await page.getByTestId('save-button').click();
    await removeResponse;
  }
};

export const addTestSuitePipeline = async (page: Page) => {
  const pipelineTab = page.getByRole('tab', { name: 'Pipeline' });
  await expect(pipelineTab).toBeVisible();
  await pipelineTab.click();
  const emptyStateAddButton = page
    .getByTestId('empty-placeholder')
    .getByRole('button', { name: /add pipeline/i });
  const addPipelineButton = page.getByTestId('add-pipeline-button');
  const addButton = emptyStateAddButton.or(addPipelineButton);
  await expect(addButton).toBeVisible();
  await addButton.click();

  const pipelineDrawer = page.getByTestId('test-suite-pipeline-form-drawer');
  await expect(pipelineDrawer).toBeVisible();

  // The pipeline form's toggle shares this testid with the test-case list's
  // checkbox; the toggle's wrapper is the one holding a switch.
  const selectAllTestCases = pipelineDrawer
    .getByTestId('select-all-test-cases')
    .filter({ has: page.getByRole('switch') });
  await expect(selectAllTestCases).toBeVisible();
  await selectAllTestCases.click();

  await expectScheduleFrequencySelected(page, 'day');

  const deployResponse = waitForResponseWithStatus(
    page,
    (res) =>
      res.url().includes('/api/v1/services/ingestionPipelines/deploy') &&
      res.request().method() === 'POST',
    200
  );
  await pipelineDrawer.getByTestId('deploy-button').click();
  await deployResponse;

  await expect(pipelineDrawer).not.toBeVisible();
  await expect(page.getByTestId('ingestion-list-table')).toBeVisible();
};

export const navigateToDataQualityTestCases = async (page: Page) => {
  await sidebarClick(page, SidebarItem.DATA_QUALITY);
  const listResponse = page.waitForResponse(
    '/api/v1/dataQuality/testCases/search/list?*fields=*'
  );
  await page.getByTestId('test-cases').click();
  await listResponse;
  await page.locator('[data-testid="test-case-container"]').waitFor();
};

export const selectTestCasesByCheckbox = async (
  page: Page,
  count: number = 1
) => {
  const rows = page.locator(
    '[data-testid="test-case-table"] tbody tr[data-key]'
  );
  await expect(rows.filter({ visible: true })).not.toHaveCount(0);

  for (const row of (await rows.all()).slice(0, count)) {
    await row.locator('label[slot="selection"]').click();
  }
};

/**
 * A test case the calling spec created, together with a term that finds it --
 * and only it -- in the Test Cases list search.
 */
export type OwnedTestCase = {
  name: string;
  /**
   * A substring of `name` that is unique across the server. The list search is
   * Elasticsearch-backed and tokenises names on `_`, so searching a whole
   * `test_column_values_not_null_<uuid>` name matches *every*
   * `test_column_values_not_null_*` test case on the server. On a shared server
   * that is dozens of rows, ranked by relevance rather than exactness, and the
   * one we want drops off page 1. The uuid segment is the part that narrows it.
   */
  searchTerm: string;
};

/**
 * Names a test case the calling spec will own, so it can be found again by a
 * term that cannot collide with another spec's test cases.
 */
export const ownedTestCase = (namePrefix: string): OwnedTestCase => {
  const searchTerm = uuid();

  return { name: `${namePrefix}_${searchTerm}`, searchTerm };
};

/**
 * Polls the test case search endpoint until every one of `testCases` is visible
 * to it.
 *
 * The Data Quality > Test Cases list is Elasticsearch-backed, so a test case
 * created over the API is not immediately findable. Call this after creating
 * them and before any UI search. Mirrors the query the list page issues
 * (`q=*term*` + `includeAllTests`) so the poll and the UI agree on what is
 * visible.
 */
export async function waitForTestCasesToBeIndexed(
  apiContext: APIRequestContext,
  testCases: OwnedTestCase[]
): Promise<void> {
  await expect
    .poll(
      async () => {
        for (const testCase of testCases) {
          const res = await apiContext.get(
            `/api/v1/dataQuality/testCases/search/list` +
              `?q=*${testCase.searchTerm}*&includeAllTests=true&limit=50`
          );

          if (!res.ok()) {
            throw new Error(`HTTP ${res.status()} querying ${res.url()}`);
          }

          const body = await res.json();
          const isIndexed = (body.data ?? []).some(
            (indexed: { name?: string }) => indexed.name === testCase.name
          );

          if (!isIndexed) {
            return false;
          }
        }

        return true;
      },
      { timeout: 45_000, intervals: [1_000, 2_000, 5_000] }
    )
    .toBe(true);
}

/**
 * Filters the Test Cases list down to `testCase` and ticks its checkbox.
 *
 * Always prefer this over `selectTestCasesByCheckbox` when the test goes on to
 * act on the selection (adding to a Bundle Suite, asserting a suite's contents,
 * ...). The unfiltered list is sorted by most-recent result descending and is
 * shared with every other spec running against the same server, so row 1 is
 * whichever test case some other worker created seconds ago -- and is liable to
 * be hard-deleted by that worker's cleanup while this test is still using it.
 * Selecting by name keeps a test on entities it owns and controls the lifetime
 * of.
 */
export const searchAndSelectTestCase = async (
  page: Page,
  testCase: OwnedTestCase
) => {
  const searchResponse = waitForResponseWithStatus(
    page,
    (res) =>
      res.request().method() === 'GET' &&
      res.url().includes('/api/v1/dataQuality/testCases/search/list') &&
      res.url().includes(testCase.searchTerm),
    200
  );
  await page.getByTestId('searchbar').fill(testCase.searchTerm);
  await searchResponse;

  const row = page
    .locator('[data-testid="test-case-table"] tbody tr[data-key]')
    .filter({ hasText: testCase.name });

  // `searchTerm` is unique, so the filter resolves to exactly one row. Assert it
  // here rather than relying on `.first()`, so a search that silently returns
  // the wrong set fails on the search instead of somewhere downstream.
  await expect(row).toHaveCount(1);
  await row.locator('label[slot="selection"]').click();
};

export const verifyTestCaseSelectionCount = async (
  page: Page,
  count: number
) => {
  await expect(page.getByText(`${count} test case(s) selected`)).toBeVisible();
  await expect(page.getByTestId('add-selected-to-bundle-suite')).toBeVisible();
};

export const openCreateNewBundleSuiteForm = async (page: Page) => {
  await page.getByTestId('add-selected-to-bundle-suite').click();
  const listResponse = page.waitForResponse(
    '/api/v1/dataQuality/testCases/search/list?*'
  );
  await page.getByTestId('create-new-bundle-suite').click();
  await listResponse;
  await page.locator('.bundle-suite-form').waitFor();
};

export const fillAndSubmitBundleSuiteForm = async (
  page: Page,
  name: string
) => {
  await page.getByTestId('test-suite-name').locator('input').fill(name);
  const createResponse = page.waitForResponse('/api/v1/dataQuality/testSuites');
  await page.getByTestId('submit-button').click();
  await createResponse;
};

export const openAddToExistingBundleSuiteModal = async (page: Page) => {
  await page.getByTestId('add-selected-to-bundle-suite').click();
  const listResponse = page.waitForResponse(
    '/api/v1/dataQuality/testSuites/search/list?*'
  );
  await page.getByTestId('add-to-existing-bundle-suite').click();
  await listResponse;
};

export const selectExistingBundleSuite = async (
  page: Page,
  suiteName: string
) => {
  const modal = page.getByRole('dialog', {
    name: 'Add test cases to Bundle Suite',
  });

  await expect(modal).toBeVisible();

  const dropdownInput = modal.getByRole('combobox', { name: 'Bundle Suite' });
  await dropdownInput.click();
  await dropdownInput.fill(suiteName);

  // Scope to the popover owned by this combobox: a generic listbox locator
  // also matches other listboxes on the page (e.g. the header asset search).
  await expect(dropdownInput).toHaveAttribute('aria-controls', /.+/);
  const listboxId = (await dropdownInput.getAttribute('aria-controls')) ?? '';
  const option = page
    .locator(`[role="listbox"][id="${listboxId}"]`)
    .getByRole('option', { name: suiteName });

  await expect(option).toBeVisible();
  await option.click();
};

export const submitAddToExistingBundleSuite = async (page: Page) => {
  const modal = page.getByRole('dialog', {
    name: 'Add test cases to Bundle Suite',
  });

  const addResponse = page.waitForResponse(
    '/api/v1/dataQuality/testCases/logicalTestCases/bulk'
  );

  await modal.getByRole('button', { name: 'Add', exact: true }).click();
  const response = await addResponse;

  // The modal stays open on a rejected add, so without this the failure only
  // surfaces further down as a confusing "URL never changed" timeout. Surface
  // the server's reason instead.
  expect(
    response.ok(),
    `Adding test cases to the Bundle Suite failed: ${response.status()} ${await response.text()}`
  ).toBe(true);
};

export const verifyBundleSuitePageLoaded = async (
  page: Page,
  suiteName: string,
  expectedTestCaseCount: number
) => {
  await expect(page).toHaveURL(new RegExp(`.*test-suites.*${suiteName}.*`));

  await expect(page.getByTestId('entity-header-name')).toBeVisible();

  const testCaseRows = page
    .getByTestId('test-case-table')
    .locator('[role="rowgroup"]')
    .last()
    .getByRole('row');

  await expect(testCaseRows).toHaveCount(expectedTestCaseCount, {
    timeout: ACTION_TIMEOUT,
  });
};

/** A `dataQualityReport` call captured for assertion in tests. */
export type CapturedReport = { url: string; q: string; index: string };

/**
 * Polls the incident search API until an incident for `testCaseFqn` appears
 * within the [eventTs-60s, eventTs+120s] window.
 * Call this after creating or updating an incident to guarantee the search
 * document contains the state required by subsequent UI assertions.
 * Assignee transitions filter on `updatedAt` because they update an existing
 * incident whose original `timestamp` remains unchanged.
 */
export async function waitForIncidentToBeIndexed(
  apiContext: APIRequestContext,
  testCaseFqn: string,
  eventTs: number,
  expectedStatus?: string,
  expectedAssignee?: string
): Promise<void> {
  await expect
    .poll(
      async () => {
        const res = await apiContext.get(
          '/api/v1/dataQuality/testCases/testCaseIncidentStatus/search/list',
          {
            params: {
              latest: true,
              startTs: eventTs - 60_000,
              endTs: eventTs + 120_000,
              dateField: expectedAssignee ? 'updatedAt' : 'timestamp',
              testCaseFQN: testCaseFqn,
              ...(expectedStatus && {
                testCaseResolutionStatusType: expectedStatus,
              }),
              ...(expectedAssignee && { assignee: expectedAssignee }),
            },
          }
        );

        if (!res.ok()) {
          throw new Error(`HTTP ${res.status()} querying ${res.url()}`);
        }

        const body = await res.json();

        return (body.data ?? []).some(
          (i: {
            testCaseReference?: { fullyQualifiedName?: string };
            testCaseResolutionStatusType?: string;
            testCaseResolutionStatusDetails?: {
              assignee?: { name?: string };
            };
          }) => {
            if (i.testCaseReference?.fullyQualifiedName !== testCaseFqn) {
              return false;
            }

            if (
              expectedStatus &&
              i.testCaseResolutionStatusType !== expectedStatus
            ) {
              return false;
            }

            return expectedAssignee
              ? i.testCaseResolutionStatusDetails?.assignee?.name ===
                  expectedAssignee
              : true;
          }
        );
      },
      { timeout: 60_000, intervals: [1_000, 2_000, 5_000] }
    )
    .toBe(true);
}
