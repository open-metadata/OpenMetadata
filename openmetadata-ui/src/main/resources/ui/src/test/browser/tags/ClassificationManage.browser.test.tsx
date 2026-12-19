/*
 *  Copyright 2026 Collate.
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

/**
 * A classification's manage menu: a user classification offers CSV import and
 * export and an editable name; a system one offers neither and keeps its name
 * fixed. Export starts the export job; import opens the bulk import page.
 * That the export job runs is ClassificationResourceIT's job.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EntityExportModalProvider } from '../../../components/Entity/EntityExportModalProvider/EntityExportModalProvider.component';
import { ProviderType } from '../../../generated/entity/classification/classification';
import { serveCsvImport } from '../fixtures/csvImport';
import { ADMIN } from '../fixtures/personas';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { classificationOf, serveClassificationPage, tagOf } from './tagPage';

const USER_CLASSIFICATION = classificationOf('PwUserClassification', 6);
const SYSTEM_CLASSIFICATION = classificationOf('PwSystemClassification', 7, {
  provider: ProviderType.System,
});

const openManage = async (classification = USER_CLASSIFICATION) => {
  const served = serveClassificationPage(ADMIN, classification, [
    tagOf(classification, 'PwManagedTag', 6),
  ]);
  // The app shell provides the export dialog; the import page reads the CSV
  // documentation and the job list.
  serveCsvImport(['name*', 'displayName', 'description'], () => '');
  await renderApp(`/tags/${classification.name}`, ADMIN.user, {
    wrap: (app) => <EntityExportModalProvider>{app}</EntityExportModalProvider>,
  });
  const manage = page.getByTestId('manage-button');

  await expect.element(manage, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.click(manage);

  return served;
};

describe('Classification manage menu', suiteTimeout(150_000), () => {
  test('a user classification offers import and export', async () => {
    await openManage();

    await expect.element(page.getByTestId('import-button')).toBeVisible();
    await expect.element(page.getByTestId('export-button')).toBeVisible();
  });

  test('a system classification offers edit but no import or export', async () => {
    await openManage(SYSTEM_CLASSIFICATION);

    await expect.element(page.getByTestId('edit-classification')).toBeVisible();

    expect(page.getByTestId('import-button').query()).toBeNull();
    expect(page.getByTestId('export-button').query()).toBeNull();
  });

  test('export starts the classification’s CSV export job', async () => {
    const { exports } = await openManage();

    // A CSV-only export starts at once, without the export dialog.
    await userEvent.click(page.getByTestId('export-button'));

    await expect
      .poll(() => exports)
      .toEqual([USER_CLASSIFICATION.fullyQualifiedName]);
  });

  test('import opens the classification’s bulk import page', async () => {
    await openManage();

    await userEvent.click(page.getByTestId('import-button'));

    await expect
      .element(page.getByTestId('upload-file-widget'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    expect(currentUrl()).toBe(
      `/bulk/import/classification/${USER_CLASSIFICATION.fullyQualifiedName}`
    );
  });

  test('editing a user classification sends its new display name', async () => {
    const { server } = await openManage();

    await userEvent.click(page.getByTestId('edit-classification'));
    const form = page.getByTestId('tags-form');

    await expect
      .element(page.getByTestId('drawer-heading'))
      .toHaveTextContent('Edit Classification');

    const name = form.getByTestId('name').getByRole('textbox');

    await expect.element(name).toHaveValue(USER_CLASSIFICATION.name);
    await expect.element(name).toBeEnabled();

    await userEvent.fill(
      form.getByTestId('displayName').getByRole('textbox'),
      'Edited classification'
    );
    await userEvent.click(page.getByTestId('save-button'));

    await expect.element(form).not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent('Edited classification');

    expect(server.patches).toEqual([
      [{ op: 'replace', path: '/displayName', value: 'Edited classification' }],
    ]);
  });

  test('a system classification’s name cannot be edited', async () => {
    await openManage(SYSTEM_CLASSIFICATION);

    await userEvent.click(page.getByTestId('edit-classification'));
    const form = page.getByTestId('tags-form');

    await expect
      .element(form.getByTestId('name').getByRole('textbox'))
      .toBeDisabled();

    await userEvent.click(page.getByTestId('cancel-button'));

    await expect.element(form).not.toBeInTheDocument();

    await networkIdle();
  });
});
