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
import { APIRequestContext, expect, Page } from '@playwright/test';
import { dump as yamlDump, load as yamlLoad } from 'js-yaml';
import { DataProduct } from '../../support/domain/DataProduct';
import { performAdminLogin } from '../../utils/admin';
import {
  chooseSelectOption,
  redirectToHomePage,
  uuid,
} from '../../utils/common';
import { test } from '../fixtures/pages';

// ODPS (Open Data Product Specification) export/import and the data-product
// metadata-edit modal are the critical surface of the data_products feature.
// These flows had zero E2E coverage; this suite exercises both the REST
// contract (export → validate → round-trip import, merge/replace) and the UI
// affordances wired into the data product details page.

const exportOdpsYaml = async (apiContext: APIRequestContext, id: string) => {
  const response = await apiContext.get(
    `/api/v1/dataProducts/${id}/odps/yaml`,
    { headers: { Accept: 'application/yaml' } }
  );

  expect(response.status()).toBe(200);

  return response.text();
};

const openManageMenu = async (page: Page, itemTestId: string) => {
  await page.getByTestId('manage-button').click();
  await expect(page.getByTestId(itemTestId)).toBeVisible();
};

// The metadata modal uses react-aria <Select> with the data-testid on the
// trigger button. Open it, wait for the listbox, then click the option scoped
// to that listbox so the onChange fires and the modal state updates.
const selectOption = async (
  page: Page,
  selectTestId: string,
  optionLabel: string
) => {
  const listbox = page.getByRole('listbox');
  await chooseSelectOption(
    page.getByTestId(selectTestId),
    listbox.getByRole('option', { name: optionLabel, exact: true })
  );
  await expect(listbox).toBeHidden();
};

test.describe('DataProduct ODPS & metadata — UI', () => {
  test.describe.configure({ mode: 'serial' });

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test('imports an ODPS document onto an existing data product via the modal', async ({
    page,
    browser,
  }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    const dataProduct = new DataProduct();
    // ODPS export uses displayName as the document `name`, and import derives the
    // entity name by slugifying it. Use a clean slug for both so the round-trip is
    // identity-preserving and the modal merges into THIS product (not a new one).
    const cleanName = `pwodpsui${uuid()}`;
    dataProduct.data.name = cleanName;
    dataProduct.data.displayName = cleanName;
    dataProduct.data.fullyQualifiedName = cleanName;

    try {
      const created = await dataProduct.create(apiContext);
      const yaml = await exportOdpsYaml(apiContext, created.id);

      await dataProduct.visitEntityPage(page);
      await openManageMenu(page, 'import-odps-button');
      await page.getByTestId('import-odps-button').click();

      await expect(page.getByTestId('odps-import-modal')).toBeVisible();

      const yamlField = page
        .getByTestId('odps-yaml-content')
        .locator('textarea');
      await yamlField.click();
      await yamlField.fill(yaml);

      const validateResponse = page.waitForResponse(
        (response) =>
          response.url().includes('/odps/validate/yaml') &&
          response.request().method() === 'POST'
      );
      await page.getByTestId('odps-validate-button').click();
      const validated = await validateResponse;

      expect(validated.status()).toBe(200);
      await expect(page.getByText('Valid', { exact: true })).toBeVisible();

      const importResponse = page.waitForResponse(
        (response) =>
          response.url().includes('/dataProducts/odps/yaml') &&
          response.request().method() === 'PUT'
      );
      await page.getByTestId('odps-import-submit').click();
      const imported = await importResponse;

      expect(imported.status()).toBe(200);
      await expect(page.getByTestId('odps-import-modal')).toBeHidden();
    } finally {
      await dataProduct.delete(apiContext);
      await afterAction();
    }
  });

  test('re-imports an exported YAML with an edited display name onto the same product', async ({
    page,
    browser,
  }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    const dataProduct = new DataProduct();
    const cleanName = `pwodpsrelabel${uuid()}`;
    dataProduct.data.name = cleanName;
    dataProduct.data.displayName = cleanName;
    dataProduct.data.fullyQualifiedName = cleanName;
    const newLabel = `Relabelled ${cleanName}`;

    try {
      const created = await dataProduct.create(apiContext);
      // productID stays the export's FQN; only the display label changes.
      const doc = yamlLoad(await exportOdpsYaml(apiContext, created.id)) as {
        product: { details: Record<string, { name?: string }> };
      };
      Object.values(doc.product.details).forEach((detail) => {
        detail.name = newLabel;
      });

      await dataProduct.visitEntityPage(page);
      await openManageMenu(page, 'import-odps-button');
      await page.getByTestId('import-odps-button').click();
      await expect(page.getByTestId('odps-import-modal')).toBeVisible();

      const yamlField = page
        .getByTestId('odps-yaml-content')
        .locator('textarea');
      await yamlField.click();
      await yamlField.fill(yamlDump(doc));

      const importResponse = page.waitForResponse(
        (response) =>
          response.url().includes('/dataProducts/odps/yaml') &&
          response.request().method() === 'PUT'
      );
      await page.getByTestId('odps-import-submit').click();
      const imported = await importResponse;

      expect(imported.status()).toBe(200);
      const body = await imported.json();
      expect(body.id).toBe(created.id);
      expect(body.displayName).toBe(newLabel);
      await expect(page.getByTestId('odps-import-modal')).toBeHidden();
    } finally {
      await dataProduct.delete(apiContext);
      await afterAction();
    }
  });

  test('edits data product metadata (type, visibility, priority) via the modal', async ({
    page,
    browser,
  }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    const dataProduct = new DataProduct();

    try {
      const created = await dataProduct.create(apiContext);
      await dataProduct.visitEntityPage(page);

      await openManageMenu(page, 'edit-metadata-button');
      await page.getByTestId('edit-metadata-button').click();

      await expect(
        page.getByTestId('data-product-metadata-modal')
      ).toBeVisible();

      // Use values that differ from the entity defaults (visibility defaults to
      // PRIVATE) so every field produces a real PATCH op and the persistence fix
      // is genuinely exercised.
      await selectOption(page, 'type-select', 'Dataset');
      await selectOption(page, 'visibility-select', 'Public');
      await selectOption(page, 'priority-select', 'Critical');

      const patchResponse = page.waitForResponse(
        (response) =>
          response.url().includes(`/dataProducts/${created.id}`) &&
          response.request().method() === 'PATCH'
      );
      await page.getByTestId('metadata-modal-save').click();
      const patched = await patchResponse;

      expect(patched.status()).toBe(200);

      const refetched = await apiContext.get(
        `/api/v1/dataProducts/${created.id}`
      );
      const body = await refetched.json();

      expect(body.dataProductType).toBe('DATASET');
      expect(body.visibility).toBe('PUBLIC');
      expect(body.portfolioPriority).toBe('CRITICAL');
    } finally {
      await dataProduct.delete(apiContext);
      await afterAction();
    }
  });
});
