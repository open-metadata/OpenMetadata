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
import { expect, Page } from '@playwright/test';
import { COLLATE_SAAS_RUNNER } from '../constant/serviceForm';
import { FillSupersetFormProps } from '../support/interfaces/ServiceForm.interface';

const escapeRegExp = (value: string) =>
  value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

const getOneOfOptionLabels = (optionName: string) => {
  const spacedLabel = optionName.replace(/([a-z0-9])([A-Z])/g, '$1 $2');

  return [...new Set([optionName, spacedLabel])];
};

// Callers name a oneOf branch by its schema title, but CoreOneOfField renders every
// option through `getFormDisplayLabel`, which spaces camelCase and re-cases known
// acronyms — the title "DBT S3 Config" renders as "dbt S3 Config".
//
// Playwright may not import that function (app code outside src/generated and src/enums
// is restricted), and copying its acronym table here would reintroduce the same drift
// from the other side. Casing is the only thing the table changes, so matching the title
// and its spaced form case-insensitively covers the transform without restating it.
// The pattern stays anchored, so it is as strict as `exact: true` about substrings.
// `getFormDisplayLabel`'s own behaviour is pinned in formBuilderV1LabelUtils.test.ts.
const getOneOfOptionNamePattern = (optionName: string) =>
  new RegExp(
    `^(${getOneOfOptionLabels(optionName).map(escapeRegExp).join('|')})$`,
    'i'
  );

export const selectOneOfOption = async (
  page: Page,
  fieldId: string,
  selectTestId: string,
  optionName: string
) => {
  const field = page.locator(`[data-field-id="${fieldId}"]`);
  const optionNamePattern = getOneOfOptionNamePattern(optionName);

  const tab = field.getByRole('tab', { name: optionNamePattern });

  if (await tab.isVisible({ timeout: 1000 }).catch(() => false)) {
    await tab.click();
    await expect(tab).toHaveAttribute('aria-selected', 'true');

    return;
  }

  const selectWidget = page.getByTestId(selectTestId);

  if (await selectWidget.isVisible({ timeout: 1000 }).catch(() => false)) {
    const trigger = selectWidget.getByRole('button');
    const option = page
      .locator('.core-one-of-field-select-popover')
      .getByRole('option', { name: optionNamePattern });

    await trigger.focus();
    await trigger.click();
    await expect(option).toBeVisible();
    await option.click();
    await expect(trigger).toContainText(optionNamePattern);

    return;
  }

  throw new Error(
    `Unable to select oneOf option "${optionName}" for field "${fieldId}"`
  );
};

export const selectIngestionRunnerFromDropdown = async (
  page: Page,
  runnerDisplayName: string
) => {
  // Select the ingestion runner if the selector is visible. The runner control
  // migrated from an antd Select to a react-aria Select — clicking the trigger
  // opens a role="listbox" of runner options instead of an `.ant-select-dropdown`.
  const runnerSelector = page.getByTestId('select-widget-root/ingestionRunner');

  if (await runnerSelector.isVisible()) {
    const trigger = runnerSelector.getByRole('button');
    const option = page
      .locator('.core-select-widget-popover')
      .getByRole('option', { name: runnerDisplayName, exact: true });

    await trigger.focus();
    await trigger.click();
    await expect(option).toBeVisible();
    await option.click();
    await expect(trigger).toContainText(runnerDisplayName);
  }
};

export const fillSupersetFormDetails = async ({
  page,
  hostPort,
  connectionType,
  connection: {
    username,
    password,
    provider,
    hostPort: connectionHostPort,
    database,
  },
}: FillSupersetFormProps) => {
  await page.locator(String.raw`#root\/hostPort`).clear();
  await page.fill(String.raw`#root\/hostPort`, hostPort);

  if (connectionType === 'SupersetApiConnection') {
    await selectOneOfOption(
      page,
      'root/connection',
      'select-widget-root/connection__oneof_select',
      connectionType
    );

    if (provider) {
      const trigger = page
        .getByTestId('select-widget-root/connection/provider')
        .getByRole('button');
      const option = page
        .locator('.core-select-widget-popover')
        .getByRole('option', { name: provider, exact: true });

      // React Aria dismisses the popover when the form scrolls or re-renders
      // underneath it (e.g. right after the test-connection modal closes), which
      // detaches the option mid-click. Reopen and pick again until it sticks.
      await expect(async () => {
        if (!(await option.isVisible())) {
          await trigger.click();
        }
        await option.click({ timeout: 5_000 });
        await expect(trigger).toContainText(provider, { timeout: 2_000 });
      }).toPass({ timeout: 30_000 });
    }
  } else if (
    connectionType === 'PostgresConnection' ||
    connectionType === 'MysqlConnection'
  ) {
    await selectOneOfOption(
      page,
      'root/connection',
      'select-widget-root/connection__oneof_select',
      connectionType
    );

    if (connectionHostPort) {
      await page.locator(String.raw`#root\/connection\/hostPort`).clear();
      await page.fill(
        String.raw`#root\/connection\/hostPort`,
        connectionHostPort,
        { force: true } // eslint-disable-line playwright/no-force-option -- form field overlay covers input
      );
    }

    if (database) {
      await page.locator(String.raw`#root\/connection\/database`).clear();
      await page.fill(String.raw`#root\/connection\/database`, database, {
        force: true, // eslint-disable-line playwright/no-force-option -- form field overlay covers input
      });
    }
  }

  await page.locator(String.raw`#root\/connection\/username`).clear();
  await page.fill(String.raw`#root\/connection\/username`, username, {
    force: true, // eslint-disable-line playwright/no-force-option -- form field overlay covers input
  });
  if (connectionType === 'SupersetApiConnection') {
    await page.locator(String.raw`#root\/connection\/password`).clear();
    await page.fill(String.raw`#root\/connection\/password`, password, {
      force: true, // eslint-disable-line playwright/no-force-option -- form field overlay covers input
    });
  } else {
    await page
      .locator(String.raw`#root\/connection\/authType\/password`)
      .clear();
    await page.fill(
      String.raw`#root\/connection\/authType\/password`,
      password,
      { force: true } // eslint-disable-line playwright/no-force-option -- form field overlay covers input
    );
  }
  await selectIngestionRunnerFromDropdown(page, COLLATE_SAAS_RUNNER);
};
