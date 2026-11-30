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
import { expect, Locator, Page } from '@playwright/test';
import { ACTION_TIMEOUT } from '../constant/common';
import {
  DataContractSecuritySlaData,
  DATA_CONTRACT_DETAILS,
  DATA_CONTRACT_SECURITY_CONSUMER_DETAILS,
} from '../constant/dataContracts';
import { SidebarItem } from '../constant/sidebar';
import { TableClass } from '../support/entity/TableClass';
import {
  chooseSelectOption,
  getApiContext,
  scrollIntoViewAndSettle,
  selectOptionWithRetry,
} from './common';
import { selectDropdownOption } from './destination';
import { waitForAllLoadersToDisappear } from './entity';
import { confirmODCSExport } from './odcsImportExport';
import { sidebarClick } from './sidebar';

// Terminal states as the backend defines them. `Queued` is intentionally NOT
// included — a queued run has not started, so a caller waiting for terminal
// must not exit on it. This is the one pre-existing bug carried over from the
// old `/(Aborted|Success|Failed|PartialSuccess|Queued)/` pattern.
const TERMINAL_CONTRACT_STATUSES = new Set([
  'Success',
  'Aborted',
  'Failed',
  'PartialSuccess',
]);

/**
 * Wait for a data-contract validation to reach any terminal state.
 *
 * Permissive by design: this helper is shared between positive-path callers
 * (`saveAndTriggerDataContractValidation`, which expects `Success`) and
 * negative-path callers (`triggerContractValidation`, which is used by
 * `DataContractsSemanticRules` tests that deliberately set up rules that
 * SHOULD fail — the test then asserts on the UI's `Failed` badge). Baking
 * "must be Success" into the poll would break the negative-path tests.
 *
 * Callers that expect success should assert on the UI status after this
 * returns; the poll just guarantees the backend has settled so the UI
 * assertion isn't racing an in-flight validation.
 */
const pollContractStatus = async (
  page: Page,
  contractId: string,
  timeoutMs = 300_000
): Promise<void> => {
  const { apiContext } = await getApiContext(page);

  await expect
    .poll(
      async () => {
        const contract = await apiContext
          .get(`/api/v1/dataContracts/${contractId}`)
          .then((r) => (r.ok() ? r.json() : null))
          .catch(() => null);

        const status = contract?.latestResult?.status;

        return status && TERMINAL_CONTRACT_STATUSES.has(status);
      },
      {
        message: `Wait for contract ${contractId} validation to reach a terminal state`,
        timeout: timeoutMs,
        intervals: [3_000, 5_000, 5_000, 10_000, 15_000, 20_000],
      }
    )
    .toBe(true);
};

/**
 * Reload the current entity page and wait until it is ready to assert against.
 *
 * `waitUntil: 'domcontentloaded'` is deliberate. Playwright's default, `load`,
 * is gated on every subresource the document pulls in — the route chunks
 * `React.lazy` requests, service icons, chart assets — and the same server
 * that serves those assets also runs the contract validations these specs
 * trigger. On a loaded CI shard one asset can stall past the 60s navigation
 * timeout while the SPA has long since rendered, so the reload fails on a page
 * that was ready to assert on. `load` was never the signal these callers
 * wanted anyway.
 *
 * The header wait is not redundant: `domcontentloaded` resolves before React
 * mounts, so a bare loader count would pass against an empty `#root` and push
 * the whole page load into the next assertion's 15s expect budget.
 */
export const reloadContractPage = async (page: Page): Promise<void> => {
  await page.reload({ waitUntil: 'domcontentloaded' });

  await expect(page.getByTestId('data-assets-header')).toBeVisible({
    timeout: ACTION_TIMEOUT,
  });

  await waitForAllLoadersToDisappear(page);
};

export const saveAndTriggerDataContractValidation = async (
  page: Page,
  isContractStatusNotVisible?: boolean
): Promise<object | undefined> => {
  const saveContractResponse = page.waitForResponse('/api/v1/dataContracts/*');
  await page.getByTestId('save-contract-btn').click();
  const response = await saveContractResponse;
  expect(
    response.ok(),
    `Data contract save failed with status ${response.status()}`
  ).toBe(true);
  const responseData = await response.json();

  if (isContractStatusNotVisible) {
    await expect(
      page
        .getByTestId('contract-card-title-container')
        .filter({ hasText: 'Contract Status' })
    ).not.toBeVisible();
  }

  const runNowResponse = page.waitForResponse(
    '/api/v1/dataContracts/*/validate'
  );
  await page.getByTestId('manage-contract-actions').click();

  await page
    .getByTestId('contract-run-now-button')
    .waitFor({ state: 'visible' });

  await page.getByTestId('contract-run-now-button').click();
  await runNowResponse;

  // Poll the API until the validation result reaches a terminal state before
  // reloading the page. Without this, the UI status check immediately after
  // the reload is racy: the backend may still be processing the result.
  if (responseData?.id) {
    await waitForContractExecutionWithFallback(
      page,
      responseData.id,
      responseData.name
    );
  }

  await reloadContractPage(page);

  return responseData;
};

export const validateDataContractInsideBundleTestSuites = async (
  page: Page,
  contractName?: string
) => {
  await sidebarClick(page, SidebarItem.DATA_QUALITY);

  const testSuiteResponse = page.waitForResponse(
    '/api/v1/dataQuality/testSuites/search/list?*'
  );
  await page.getByTestId('test-suites').click();
  await testSuiteResponse;

  const bundleSuitesResponse = page.waitForResponse(
    (response) =>
      response.url().includes('/api/v1/dataQuality/testSuites/search/list') &&
      response.request().method() === 'GET' &&
      response.status() === 200
  );

  await page.getByTestId('bundle-suite-radio-btn').click();

  await bundleSuitesResponse;

  await expect(page.getByTestId('test-suite-table')).toBeVisible();

  // Search by the contract name so the suite row is guaranteed on the first
  // page regardless of how many bundle suites exist (avoids pagination misses).
  if (contractName) {
    const suiteSearchResponse = page.waitForResponse(
      '/api/v1/dataQuality/testSuites/search/list?*'
    );
    await page
      .getByTestId('searchbar-component')
      .locator('input')
      .fill(contractName);
    await suiteSearchResponse;
    await waitForAllLoadersToDisappear(page);

    await expect(
      page
        .getByTestId('test-suite-table')
        .getByRole('rowheader', { name: `Data Contract - ${contractName}` })
    ).toBeVisible();
  }
};

// Permissive terminal wait — see `pollContractStatus` for the rationale.
// Same use-site profile: callers that expect success must assert on the UI
// after this returns; callers that expect failure use this to wait then
// verify the `Failed` badge themselves.
export const waitForDataContractExecution = async (
  page: Page,
  contractId: string,
  maxConsecutiveErrors = 3
) => {
  const { apiContext } = await getApiContext(page);
  let consecutiveErrors = 0;

  await expect
    .poll(
      async () => {
        try {
          // Poll the contract entity — latestResult.status is what the backend updates
          // and what the UI reads. Avoids coupling to a resultId that may be stale.
          const contractResponse = await apiContext
            .get(`/api/v1/dataContracts/${contractId}`)
            .then((res) => (res.ok() ? res.json() : null))
            .catch(() => null);

          consecutiveErrors = 0;

          const status = contractResponse?.latestResult?.status;

          return status && TERMINAL_CONTRACT_STATUSES.has(status);
        } catch (error) {
          consecutiveErrors++;
          if (consecutiveErrors >= maxConsecutiveErrors) {
            throw new Error(
              `Failed to get contract execution status after ${maxConsecutiveErrors} consecutive attempts: ${error}`
            );
          }

          throw error;
        }
      },
      {
        message: `Wait for data contract ${contractId} execution to reach a terminal state`,
        timeout: 600_000,
        intervals: [30_000, 20_000, 10_000],
      }
    )
    .toBe(true);
};

/**
 * Waits for the data contract execution to complete. If the contract's latestResult
 * is not updated in time (the test suite takes significant time and the contract result
 * propagation lags), falls back to the DataQuality page to verify the test suite results
 * directly from the Bundle Suites list.
 *
 * Returns true if the contract's own result was available, false if the DQ fallback was used.
 */
export const waitForContractExecutionWithFallback = async (
  page: Page,
  contractId: string,
  contractName: string
): Promise<boolean> => {
  try {
    await waitForDataContractExecution(page, contractId);

    return true;
  } catch {
    // The test suite has results but the contract's latestResult was not updated in time.
    // Verify execution status directly from the DataQuality Bundle Suites page.
    await validateDataContractInsideBundleTestSuites(page, contractName);

    const suiteNameCell = page
      .getByTestId('test-suite-table')
      .getByRole('rowheader', {
        name: `Data Contract - ${contractName}`,
      });

    await expect(suiteNameCell).toBeVisible();

    const testCaseListResponse = page.waitForResponse(
      '/api/v1/dataQuality/testCases/search/list*'
    );
    await suiteNameCell.locator('a').first().click();
    const testCasesJson = await (await testCaseListResponse).json();
    await waitForAllLoadersToDisappear(page);

    await expect(page.getByTestId('manage-button')).toBeVisible();

    type TestCaseEntry = { testCaseResult?: { testCaseStatus?: string } };

    const testCases = testCasesJson?.data ?? [];
    const hasFailure = testCases.some(
      (tc: TestCaseEntry) => tc.testCaseResult?.testCaseStatus === 'Failed'
    );
    const hasAborted = testCases.some(
      (tc: TestCaseEntry) => tc.testCaseResult?.testCaseStatus === 'Aborted'
    );
    const hasSuccess = testCases.some(
      (tc: TestCaseEntry) => tc.testCaseResult?.testCaseStatus === 'Success'
    );

    let suiteStatus = 'Running';

    if (hasFailure) {
      suiteStatus = 'Failed';
    } else if (hasAborted) {
      suiteStatus = 'Aborted';
    } else if (hasSuccess) {
      suiteStatus = 'Success';
    }

    // Permissive terminal-state match here too: the fallback is shared
    // between positive- and negative-path tests, so callers are responsible
    // for asserting on `Success` themselves after this returns.
    // Anchored to the exact values the compute above can produce — the prior
    // regex also listed `Queued` (not terminal, see the top-level comment)
    // and `PartialSuccess` (this branch never sets it), which contradicted
    // the terminal-state definition without changing behaviour.
    expect(suiteStatus).toMatch(/^(Aborted|Success|Failed)$/);

    return false;
  }
};

export const saveSecurityAndSLADetails = async (
  page: Page,
  data: DataContractSecuritySlaData,
  tableData: TableClass,
  addAnotherConsumer?: boolean,
  isUpdate?: boolean
) => {
  await page.getByRole('tab', { name: 'Security' }).click();

  await page
    .getByTestId('data-classification-input')
    .locator('input')
    .fill(data.dataClassificationName);

  await expect(page.getByTestId('add-policy-button')).toBeDisabled();

  await page
    .getByTestId('access-policy-input-0')
    .locator('input')
    .fill(data.consumers.accessPolicyName);

  for (const identity of data.consumers.identities) {
    await page.locator('#identities-input-0').fill(identity);
    await page.locator('#identities-input-0').press('Enter');
  }

  // Add Column Information
  for (const filter of data.consumers.row_filters) {
    await pickContractAutocompleteOption(
      page,
      `columnName-input-0-${filter.index}`,
      tableData.columnsName[filter.index]
    );

    for (const value of filter.values) {
      await page.locator(`#values-0-${filter.index}`).fill(value);
      await page.locator(`#values-0-${filter.index}`).press('Enter');
    }

    if (filter.index === 0) {
      await page.getByTestId('add-row-filter-button-0').click();
    }
  }

  await page.getByTestId('save-policy-button').click();

  await expect(page.getByTestId('add-policy-button')).not.toBeDisabled();
  await expect(page.getByTestId('edit-policy-0')).toBeVisible();
  await expect(page.getByTestId('delete-policy-0')).toBeVisible();
  await expect(page.getByText(data.consumers.accessPolicyName)).toBeVisible();

  if (addAnotherConsumer) {
    await page.getByTestId('add-policy-button').click();

    await page
      .getByTestId('access-policy-input-1')
      .locator('input')
      .fill(DATA_CONTRACT_SECURITY_CONSUMER_DETAILS.accessPolicyName);

    for (const identity of DATA_CONTRACT_SECURITY_CONSUMER_DETAILS.identities) {
      await page.locator('#identities-input-1').fill(identity);
      await page.locator('#identities-input-1').press('Enter');
    }

    // Add Column Information
    for (const filter of DATA_CONTRACT_SECURITY_CONSUMER_DETAILS.row_filters) {
      await pickContractAutocompleteOption(
        page,
        `columnName-input-1-${filter.index}`,
        tableData.columnsName[1]
      );

      for (const value of filter.values) {
        await page.locator(`#values-1-${filter.index}`).fill(value);
        await page.locator(`#values-1-${filter.index}`).press('Enter');
      }

      if (filter.index === 0) {
        await page.getByTestId('add-row-filter-button-1').click();
      }
    }

    await page.getByTestId('save-policy-button').click();

    await expect(
      page.getByText(DATA_CONTRACT_SECURITY_CONSUMER_DETAILS.accessPolicyName)
    ).toBeVisible();

    await page.getByTestId('edit-policy-1').click();

    // identities value check
    await expect(
      page.getByText(
        DATA_CONTRACT_SECURITY_CONSUMER_DETAILS.identities.join('')
      )
    ).toBeVisible();

    await page.getByTestId('cancel-policy-button').click();

    await page.getByTestId('delete-policy-1').click();

    await expect(
      page.getByText(DATA_CONTRACT_SECURITY_CONSUMER_DETAILS.accessPolicyName)
    ).not.toBeVisible();
  }

  await page.getByRole('tab', { name: 'SLA' }).click();

  await page
    .getByTestId('refresh-frequency-interval-input')
    .locator('input')
    .fill(data.refreshFrequencyIntervalInput);
  await page
    .getByTestId('max-latency-value-input')
    .locator('input')
    .fill(data.maxLatencyValueInput);
  await page
    .getByTestId('retention-period-input')
    .locator('input')
    .fill(data.retentionPeriodInput);

  await fillContractAvailabilityTime(page, data.availability);
  await pickContractAutocompleteOption(page, 'timezone-select', data.timezone);

  await selectDropdownOption({
    page,
    testId: 'refresh-frequency-unit-select',
    optionName: data.refreshFrequencyUnitSelect,
  });
  await selectDropdownOption({
    page,
    testId: 'max-latency-unit-select',
    optionName: data.maxLatencyUnitSelect,
  });
  await selectDropdownOption({
    page,
    testId: 'retention-unit-select',
    optionName: data.retentionUnitSelect,
  });

  await pickContractAutocompleteOption(
    page,
    'columnName-select',
    tableData.columnsName[isUpdate ? 1 : 0]
  );

  await expect(page.getByTestId('save-contract-btn')).not.toBeDisabled();

  const saveContractResponse = page.waitForResponse('/api/v1/dataContracts/*');
  await page.getByTestId('save-contract-btn').click();
  await saveContractResponse;

  await waitForAllLoadersToDisappear(page);
};

export const validateSecurityAndSLADetails = async (
  page: Page,
  data: DataContractSecuritySlaData,
  table: TableClass,
  isUpdate?: boolean
) => {
  await page.getByRole('tab', { name: 'Security' }).click();

  await expect(page.getByTestId('add-policy-button')).toBeDisabled();
  await expect(
    page.getByTestId('data-classification-input').locator('input')
  ).toHaveValue(data.dataClassificationName);

  await expect(
    page.getByTestId('access-policy-input-0').locator('input')
  ).toHaveValue(data.consumers.accessPolicyName);

  // identities value check
  await expect(
    page.getByText(data.consumers.identities.join(''))
  ).toBeVisible();

  //   Verify Consumer information
  for (const filter of data.consumers.row_filters) {
    await expect(
      page
        .getByTestId(`columnName-input-0-${filter.index}`)
        .getByText(table.columnsName[filter.index], { exact: true })
    ).toBeVisible();

    await expect(page.getByText(filter.values.join(''))).toBeVisible();
  }

  await page.getByRole('tab', { name: 'SLA' }).click();

  await expect(
    page.getByTestId('refresh-frequency-interval-input').locator('input')
  ).toHaveValue(data.refreshFrequencyIntervalInput);

  await expect(
    page.getByTestId('max-latency-value-input').locator('input')
  ).toHaveValue(data.maxLatencyValueInput);

  await expect(
    page.getByTestId('retention-period-input').locator('input')
  ).toHaveValue(data.retentionPeriodInput);

  await expectContractAvailabilityTime(page, data.availability);

  await expect(
    page
      .getByTestId('timezone-select')
      .getByText(data.timezone, { exact: true })
  ).toBeVisible();

  await expect(
    page
      .getByTestId('columnName-select')
      .getByText(table.columnsName[isUpdate ? 1 : 0], { exact: true })
  ).toBeVisible();

  await expect(page.getByTestId('refresh-frequency-unit-select')).toContainText(
    data.refreshFrequencyUnitSelect
  );

  await expect(page.getByTestId('max-latency-unit-select')).toContainText(
    data.maxLatencyUnitSelect
  );

  await expect(page.getByTestId('retention-unit-select')).toContainText(
    data.retentionUnitSelect
  );
};

/** The contract title field keeps its test id on the wrapper around the input. */
export const fillContractName = async (page: Page, name: string) => {
  await page.getByTestId('contract-name').locator('input').fill(name);
};

export const selectContractStatus = async (page: Page, status: string) => {
  await selectDropdownOption({
    page,
    testId: 'contract-status',
    optionName: status,
  });
};

/**
 * Types `value` into a core Autocomplete with the field centred, then lets
 * chooseSelectOption own the click. The listbox is a non-modal popover that
 * closes on any ancestor scroll, including the one Playwright makes to bring
 * an option below the fold into view, and a one-shot option.click() then
 * waits out the whole test timeout on the detached node (run 46342111798).
 * The typed filter is Autocomplete state, so the ArrowDown reopen keeps it.
 */
const typeAndPickAutocompleteOption = async (
  page: Page,
  input: Locator,
  value: string,
  picked: Locator
) => {
  await scrollIntoViewAndSettle(input);
  await input.fill(value);
  await chooseSelectOption(
    input,
    page.getByRole('option', { name: value, exact: true }),
    picked
  );
};

export const selectContractOwners = async (page: Page, names: string[]) => {
  const field = page.getByTestId('contract-owners');
  const input = field.getByRole('combobox');

  for (const name of names) {
    await typeAndPickAutocompleteOption(
      page,
      input,
      name,
      field.getByText(name)
    );
  }

  await input.press('Escape');
};

/**
 * A core Autocomplete does not select on Enter, and a single-select one
 * ignores a pick while it holds a chip, so a previous pick is removed first.
 */
export const pickContractAutocompleteOption = async (
  page: Page,
  testId: string,
  value: string
) => {
  const field = page.getByTestId(testId);
  const chips = field.getByTestId('autocomplete-selected-item');
  const removeSelection = chips.getByRole('button');

  if (await removeSelection.isVisible()) {
    await removeSelection.click();
  }
  await expect(chips).toHaveCount(0);

  await typeAndPickAutocompleteOption(
    page,
    field.getByRole('combobox'),
    value,
    chips.getByText(value, { exact: true })
  );
};

/** The availability time is a segmented field: focus the hour, then type HHmm. */
export const fillContractAvailabilityTime = async (
  page: Page,
  time: string
) => {
  await page.getByTestId('availability').locator('[data-type="hour"]').click();
  await page.keyboard.type(time.replace(':', ''));
};

export const expectContractAvailabilityTime = async (
  page: Page,
  time: string
) => {
  const [hour, minute] = time.split(':');
  const field = page.getByTestId('availability');

  await expect(field.locator('[data-type="hour"]')).toHaveText(hour);
  await expect(field.locator('[data-type="minute"]')).toHaveText(minute);
};

export const performInitialStepForRules = async (page: Page) => {
  await page.click('[data-testid="contract"]');
  await waitForAllLoadersToDisappear(page);

  await expect(page.getByTestId('no-data-placeholder')).toBeVisible();
  await expect(page.getByTestId('add-contract-button')).toBeVisible();

  await page.getByTestId('add-contract-button').click();

  await expect(page.getByTestId('add-contract-menu')).toBeVisible();
  await page.getByTestId('create-contract-button').click();

  await expect(page.getByTestId('add-contract-card')).toBeVisible();

  await fillContractName(page, DATA_CONTRACT_DETAILS.name);
};

export const navigateToContractTab = async (page: Page) => {
  await page.click('[data-testid="contract"]');
  await waitForAllLoadersToDisappear(page);
};

export const openContractActionsDropdown = async (page: Page) => {
  await page.getByTestId('manage-contract-actions').click();
  await page.getByTestId('contract-action-dropdown').waitFor({
    state: 'visible',
  });
};

export const clickAddContractButton = async (page: Page) => {
  await expect(page.getByTestId('no-data-placeholder')).toBeVisible();
  await expect(page.getByTestId('add-contract-button')).toBeVisible();
  await page.getByTestId('add-contract-button').click();
  await expect(page.getByTestId('add-contract-menu')).toBeVisible();
  await page.getByTestId('create-contract-button').click();
  await expect(page.getByTestId('add-contract-card')).toBeVisible();
};

export const clickEditContractButton = async (page: Page) => {
  await openContractActionsDropdown(page);
  await page.getByTestId('contract-edit-button').click();
};

export const deleteContract = async (
  page: Page,
  contractName?: string
): Promise<void> => {
  const deleteContractResponse = page.waitForResponse(
    'api/v1/dataContracts/*?hardDelete=true&recursive=true'
  );

  await openContractActionsDropdown(page);
  await page.getByTestId('delete-contract-button').click();

  if (contractName) {
    await expect(
      page.getByTestId('modal-header').getByText(contractName)
    ).toBeVisible();
  } else {
    await expect(page.getByTestId('modal-header')).toBeVisible();
  }

  await page.getByTestId('confirm-button').click();
  await deleteContractResponse;
};

export const saveContractAndWait = async (page: Page): Promise<void> => {
  const saveContractResponse = page.waitForResponse('/api/v1/dataContracts/*');
  await page.getByTestId('save-contract-btn').click();
  await saveContractResponse;

  await waitForAllLoadersToDisappear(page);
};

export const triggerContractValidation = async (
  page: Page,
  contractId?: string
): Promise<void> => {
  const runNowResponse = page.waitForResponse(
    '/api/v1/dataContracts/*/validate'
  );

  await openContractActionsDropdown(page);
  await page.getByTestId('contract-run-now-button').click();
  await runNowResponse;

  // If a contractId is supplied, poll until the validation reaches a terminal
  // state so callers can safely assert on the UI status after a reload.
  if (contractId) {
    await pollContractStatus(page, contractId);
  }
};

export const exportContractYaml = async (
  page: Page,
  type: 'native' | 'odcs' = 'native',
  odcsVersion?: string
): Promise<string> => {
  const downloadPromise = page.waitForEvent('download');

  await openContractActionsDropdown(page);

  if (type === 'odcs') {
    await page.getByTestId('export-odcs-contract-button').click();
    if (odcsVersion) {
      const dialog = page.getByTestId('odcs-export-modal');
      await expect(dialog).toBeVisible();
      const selector = dialog.getByRole('button', { name: /Version/ });
      await scrollIntoViewAndSettle(selector);
      await selectOptionWithRetry(
        selector,
        page.getByRole('option', { name: odcsVersion, exact: true })
      );
      await expect(selector).toContainText(odcsVersion);
    }
    await confirmODCSExport(page);
  } else {
    await page.getByTestId('export-contract-button').click();
  }

  const download = await downloadPromise;

  return download.suggestedFilename();
};

export const importOdcsViaDropdown = async (
  page: Page,
  yamlContent: string,
  filename: string
): Promise<void> => {
  await page.getByTestId('add-contract-button').click();

  await page.getByTestId('import-odcs-contract-button').click();

  // const importResponse = page.waitForResponse(
  //   '/api/v1/dataContracts/odcs/yaml**'
  // );

  const fileInput = page.getByTestId('file-upload-input');
  await fileInput.setInputFiles({
    name: filename,
    mimeType: 'application/yaml',
    buffer: Buffer.from(yamlContent),
  });

  await page.getByTestId('import-button').click();
  // await importResponse;
};

export const importOMViaDropdown = async (
  page: Page,
  yamlContent: string,
  filename: string
): Promise<void> => {
  await page.getByTestId('add-contract-button').click();

  await page.getByTestId('import-openmetadata-contract-button').click();

  const fileInput = page.getByTestId('file-upload-input');
  await fileInput.setInputFiles({
    name: filename,
    mimeType: 'application/yaml',
    buffer: Buffer.from(yamlContent),
  });

  await page.getByTestId('import-button').click();
};
