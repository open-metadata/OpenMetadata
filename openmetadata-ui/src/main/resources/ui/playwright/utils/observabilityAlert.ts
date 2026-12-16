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
import { ALERT_MASKED_SECRET } from '../constant/alert';
import {
  AlertDetails,
  ObservabilityCreationDetails,
} from '../constant/alert.interface';
import { SidebarItem } from '../constant/sidebar';
import { TableClass } from '../support/entity/TableClass';
import {
  checkRecentEventDetails,
  inputBasicAlertInformation,
  sourceLabelOf,
  visitAlertDetailsPage,
  waitForRecentEventsToFinishExecution,
} from './alert';
import { clickOutside, redirectToHomePage } from './common';
import {
  ensureAccordionExpanded,
  selectComboBoxOption,
  selectDropdownOption,
} from './destination';
import { waitForAllLoadersToDisappear } from './entity';
import { addInternalDestination } from './notificationAlert';
import { sidebarClick } from './sidebar';

export const visitObservabilityAlertPage = async (page: Page) => {
  await redirectToHomePage(page);
  await waitForAllLoadersToDisappear(page);

  // Set up the response promise before navigation. Armed once, outside the retry
  // below, so whichever attempt actually triggers the request is the one it sees
  // — re-arming per attempt would miss a response that already landed. Its
  // timeout must outlive the retry budget, otherwise it rejects mid-loop.
  const getAlerts = page.waitForResponse(
    (response) => {
      const url = response.url();

      return (
        url.includes('/api/v1/events/subscriptions') &&
        url.includes('alertType=Observability')
      );
    },
    { timeout: 45_000 }
  );

  // `sidebarClick` targets an antd menu item, so the click can be dispatched
  // successfully and still be lost — same mechanism as the source dropdown in
  // `inputBasicAlertInformation` (utils/alert.ts). When that happens the app
  // never navigates, and a one-shot `waitForURL` then spends the entire test
  // budget waiting on a navigation that was never going to start. Retry the
  // click until the URL actually changes.
  await expect(async () => {
    if (!page.url().includes('/observability/alerts')) {
      await sidebarClick(page, SidebarItem.OBSERVABILITY_ALERT);
    }

    // `commit`, not the default `load`: the route change is client-side, and
    // `load` also waits on third-party subresources (the scarf.sh pixel in
    // index.html) that can hang in CI after the page has fully rendered.
    await page.waitForURL('**/observability/alerts', {
      timeout: 10_000,
      waitUntil: 'commit',
    });
  }).toPass({ timeout: 30_000, intervals: [1_000, 2_000] });

  await getAlerts;
};

export const addExternalDestination = async ({
  page,
  destinationNumber,
  category,
  secretKey,
  input = '',
  advancedConfig,
}: {
  page: Page;
  destinationNumber: number;
  category: string;
  input?: string;
  secretKey?: string;
  advancedConfig?: {
    secretKey?: string;
    headers?: Array<{ key: string; value: string }>;
    queryParams?: Array<{ key: string; value: string }>;
  };
}) => {
  await selectComboBoxOption({
    page,
    testId: `destination-category-select-${destinationNumber}`,
    optionName: category,
  });

  if (category === 'Email') {
    await page
      .getByTestId(`email-input-field-${destinationNumber}`)
      .fill(input);
    await page.keyboard.press('Enter');
  } else {
    await page
      .getByTestId(`endpoint-input-field-${destinationNumber}`)
      .fill(input);
  }

  if (category === 'Webhook' && secretKey) {
    await ensureAccordionExpanded(
      page.getByTestId(`destination-${destinationNumber}`),
      'Advanced Configuration'
    );

    await selectDropdownOption({
      page,
      testId: `auth-type-select-${destinationNumber}`,
      optionName: 'Bearer (HMAC Signature)',
    });

    const secretKeyInput = page
      .getByTestId(`secret-key-input-${destinationNumber}`)
      .locator('input');
    await expect(secretKeyInput).toBeVisible();
    await secretKeyInput.fill(secretKey);
  }

  if (advancedConfig) {
    await ensureAccordionExpanded(
      page.getByTestId(`destination-${destinationNumber}`),
      'Advanced Configuration'
    );

    if (advancedConfig.secretKey) {
      const secretKeyInput = page
        .getByTestId(`secret-key-input-${destinationNumber}`)
        .locator('input');
      await expect(secretKeyInput).toBeVisible();
      await secretKeyInput.fill(advancedConfig.secretKey);
    }

    if (advancedConfig.headers) {
      for (let i = 0; i < advancedConfig.headers.length; i++) {
        const header = advancedConfig.headers[i];

        await page
          .getByTestId(`add-header-button-${destinationNumber}`)
          .click();

        const headerKey = page.getByTestId(
          `header-key-input-field-${destinationNumber}-${i}`
        );
        const headerValue = page.getByTestId(
          `header-value-input-field-${destinationNumber}-${i}`
        );

        await expect(headerKey).toBeVisible();
        await expect(headerValue).toBeVisible();
        await headerKey.fill(header.key);
        await headerValue.fill(header.value);
      }
    }

    if (advancedConfig.queryParams) {
      for (let i = 0; i < advancedConfig.queryParams.length; i++) {
        const queryParam = advancedConfig.queryParams[i];

        await page
          .getByTestId(`add-query-param-button-${destinationNumber}`)
          .click();

        await expect(
          page.getByTestId(
            `query-param-key-input-field-${destinationNumber}-${i}`
          )
        ).toBeVisible();
        await expect(
          page.getByTestId(
            `query-param-value-input-field-${destinationNumber}-${i}`
          )
        ).toBeVisible();

        await page
          .getByTestId(`query-param-key-input-field-${destinationNumber}-${i}`)
          .fill(queryParam.key);
        await page
          .getByTestId(
            `query-param-value-input-field-${destinationNumber}-${i}`
          )
          .fill(queryParam.value);
      }
    }
  }

  await clickOutside(page);
};

export const createCommonObservabilityAlert = async ({
  page,
  alertName,
  alertDetails,
  sourceName,
  sourceDisplayName,
  filters,
  actions,
}: {
  page: Page;
  alertName: string;
  alertDetails: ObservabilityCreationDetails;
  sourceName: string;
  sourceDisplayName: string;
  filters: {
    name: string;
    inputSelector: string;
    inputValue: string;
    inputValueId?: string;
    exclude?: boolean;
  }[];
  actions: {
    name: string;
    exclude?: boolean;
    inputs?: Array<{
      inputSelector: string;
      inputValue: string;
      inputValueId?: string;
      waitForAPI?: boolean;
    }>;
  }[];
}) => {
  await inputBasicAlertInformation({
    page,
    name: alertName,
    sourceName,
    sourceDisplayName,
    createButtonId: 'create-observability',
  });

  for (const filter of filters) {
    const filterNumber = filters.indexOf(filter);

    await page.click('[data-testid="add-filters"]');

    // Select filter
    await page.click(`[data-testid="filter-select-${filterNumber}"]`);
    await page.getByRole('option', { name: filter.name, exact: true }).click();

    await page.click(
      `[data-testid="${filter.inputSelector}"] [role="combobox"]`
    );

    // Search and select filter input value
    const searchOptions = page.waitForResponse('/api/v1/search/query?q=*');
    await page.fill(
      `[data-testid="${filter.inputSelector}"] [role="combobox"]`,
      filter.inputValue
    );

    await searchOptions;

    await page
      .getByRole('option', {
        name: filter.inputValueId ?? filter.inputValue,
        exact: true,
      })
      .click();

    await expect(
      page
        .getByTestId(filter.inputSelector)
        .getByText(filter.inputValueId ?? filter.inputValue, { exact: true })
    ).toBeVisible();

    if (filter.exclude) {
      // Change filter effect
      await page.click(`[data-testid="filter-switch-${filterNumber}"]`);
    }
  }

  // Add triggers
  for (const action of actions) {
    const actionNumber = actions.indexOf(action);

    await page.click('[data-testid="add-trigger"]');

    // Select action
    await page.click(`[data-testid="trigger-select-${actionNumber}"]`);

    await expect(page.getByRole('listbox')).toHaveCount(1);
    await page.getByRole('option', { name: action.name, exact: true }).click();
    await expect(page.getByRole('listbox')).toHaveCount(0);

    if (action.inputs && action.inputs.length > 0) {
      for (const input of action.inputs) {
        await page.click(
          `[data-testid="${input.inputSelector}"] [role="combobox"]`
        );

        const getSearchResult = page.waitForResponse(
          '/api/v1/search/query?q=*'
        );
        await page.fill(
          `[data-testid="${input.inputSelector}"] [role="combobox"]`,
          input.inputValue
        );
        if (input.waitForAPI) {
          await getSearchResult;
        }
        // Click the option whose title is the rendered label. Use inputValueId
        // when the displayed label differs from the searched value.
        const optionTitle = input.inputValueId ?? input.inputValue;
        await page
          .getByRole('option', { name: optionTitle, exact: true })
          .click();

        await expect(
          page
            .getByTestId(input.inputSelector)
            .getByText(optionTitle, { exact: true })
        ).toBeVisible();

        await clickOutside(page);
      }
    }

    if (action.exclude) {
      // Change filter effect
      await page.click(`[data-testid="trigger-switch-${actionNumber}"]`);
    }
  }

  // Add Destinations
  for (const destination of alertDetails.destinations) {
    const destinationNumber = alertDetails.destinations.indexOf(destination);

    await page.click('[data-testid="add-destination-button"]');

    if (destination.mode === 'internal') {
      await addInternalDestination({
        page,
        destinationNumber,
        category: destination.category,
        type: destination.type,
        typeId: destination.inputSelector,
        searchText: destination.inputValue,
      });
    } else {
      await addExternalDestination({
        page,
        destinationNumber,
        category: destination.category,
        input: destination.inputValue,
        secretKey: destination.secretKey,
      });
    }
  }
};

export const checkAlertConfigDetails = async ({
  page,
  sourceName,
  tableName,
}: {
  page: Page;
  sourceName: string;
  destinationEndpoint: string;
  tableName: string;
}) => {
  // Verify alert configs
  await expect(page.getByTestId('source-select')).toHaveText(
    sourceLabelOf(sourceName)
  );

  await expect(
    page.getByTestId('filter-select-0').getByRole('button')
  ).toHaveText('Table Name');
  await expect(
    page
      .getByTestId('fqn-list-select')
      .getByTestId('autocomplete-selected-item')
      .filter({ hasText: tableName })
  ).toBeAttached();

  await expect(
    page.getByTestId('trigger-select-0').getByRole('button')
  ).toHaveText('Get Schema Changes');

  await expect(
    page.getByTestId('destination-category-select-0').getByRole('combobox')
  ).toHaveValue('Slack');
  // The endpoint is a credential, so the page shows the mask, never the URL.
  await expect(page.getByTestId('endpoint-input-field-0')).toHaveValue(
    ALERT_MASKED_SECRET
  );
};

export const checkAlertFlowForWithoutPermissionUser = async ({
  page,
  alertDetails,
  sourceName,
  destinationEndpoint,
  table,
}: {
  page: Page;
  alertDetails: AlertDetails;
  sourceName: string;
  destinationEndpoint: string;
  table: TableClass;
}) => {
  await visitObservabilityAlertPage(page);

  // Wait for events to finish execution
  await waitForRecentEventsToFinishExecution(page, alertDetails.name, 1);

  await visitAlertDetailsPage(page, alertDetails);

  await checkAlertConfigDetails({
    page,
    sourceName,
    destinationEndpoint,
    tableName: table.entity.name,
  });
  await checkRecentEventDetails({
    page,
    alertDetails,
    table,
    totalEventsCount: 1,
  });
};

export const checkAlertDetailsForWithPermissionUser = async ({
  page,
  alertDetails,
  sourceName,
  destinationEndpoint,
  table,
}: {
  page: Page;
  alertDetails: AlertDetails;
  sourceName: string;
  destinationEndpoint: string;
  table: TableClass;
}) => {
  await visitObservabilityAlertPage(page);
  await visitAlertDetailsPage(page, alertDetails);

  await checkAlertConfigDetails({
    page,
    sourceName,
    destinationEndpoint,
    tableName: table.entity.name,
  });
  await checkRecentEventDetails({
    page,
    alertDetails,
    table,
    totalEventsCount: 1,
  });
};
