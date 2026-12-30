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
 * The routed announcement form asks before unsaved edits are thrown away by any
 * way off the page, and leaves without asking twice once the user has decided.
 */
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { ROUTES } from '../../../../constants/constants';
import { usePersonalSpaceStore } from '../../../../hooks/usePersonalSpaceStore';
import { serveAnnouncements } from '../../../../test/browser/fixtures/announcements';
import { currentUrl, renderApp } from '../../../../test/browser/renderWithApp';
import { scaled } from '../../../../test/browser/timeouts';

const guardModal = () => page.getByTestId('navigation-guard-modal');

// The test id sits on the field wrapper; the textbox is inside it.
const titleInput = () => page.getByTestId('title').getByRole('textbox');

const openFormWithAnEdit = async () => {
  serveAnnouncements();
  await renderApp(ROUTES.SETTINGS_ANNOUNCEMENT_ADD);

  await expect.element(titleInput(), { timeout: scaled(30_000) }).toBeVisible();

  await titleInput().fill('Planned maintenance');
};

const breadcrumb = () =>
  page
    .getByTestId('system-announcement-form-page')
    .getByRole('link', { name: 'Announcements' });

const expectOnList = () =>
  expect.poll(currentUrl).toBe(ROUTES.SETTINGS_ANNOUNCEMENTS);

describe('System announcement form page › unsaved changes', () => {
  test('a breadcrumb asks first, and staying keeps the edit', async () => {
    await openFormWithAnEdit();

    await breadcrumb().click();

    await expect.element(guardModal()).toBeVisible();

    await page.getByRole('button', { name: 'Continue Editing' }).click();

    await expect.element(guardModal()).not.toBeInTheDocument();
    expect(currentUrl()).toBe(ROUTES.SETTINGS_ANNOUNCEMENT_ADD);
    await expect.element(titleInput()).toHaveValue('Planned maintenance');
  });

  test('a breadcrumb leaves once the edit is discarded', async () => {
    await openFormWithAnEdit();

    await breadcrumb().click();
    await page.getByTestId('navigation-guard-discard').click();

    await expectOnList();
  });

  test('browser Back asks first, then returns to the list', async () => {
    await openFormWithAnEdit();

    globalThis.history.back();

    await expect.element(guardModal()).toBeVisible();
    expect(currentUrl()).toBe(ROUTES.SETTINGS_ANNOUNCEMENT_ADD);

    await page.getByTestId('navigation-guard-discard').click();

    await expectOnList();
  });

  test('a confirmed Back reaches the list after the form was dirty twice', async () => {
    serveAnnouncements();
    await renderApp(ROUTES.SETTINGS_ANNOUNCEMENTS);
    await page.getByTestId('add-announcement').click();

    await expect
      .element(titleInput(), { timeout: scaled(30_000) })
      .toBeVisible();

    // Dirty, clean, dirty again: the blocker arms twice and pushes two guard
    // entries, so history.go(-2) alone would land back on this form.
    await titleInput().fill('Planned maintenance');

    await expect
      .poll(() => usePersonalSpaceStore.getState().exitGuard)
      .not.toBeNull();

    await titleInput().fill('');

    await expect
      .poll(() => usePersonalSpaceStore.getState().exitGuard)
      .toBeNull();

    await titleInput().fill('Planned maintenance');

    await expect
      .poll(() => usePersonalSpaceStore.getState().exitGuard)
      .not.toBeNull();

    globalThis.history.back();
    await page.getByTestId('navigation-guard-discard').click();

    await expectOnList();
  });

  test('Cancel asks once, in the form, and then leaves', async () => {
    await openFormWithAnEdit();

    await page.getByTestId('announcement-cancel').click();
    await page.getByRole('button', { name: 'Discard & go' }).click();

    await expectOnList();
  });

  test('a clean form leaves without asking', async () => {
    serveAnnouncements();
    await renderApp(ROUTES.SETTINGS_ANNOUNCEMENT_ADD);

    await expect
      .element(titleInput(), { timeout: scaled(30_000) })
      .toBeVisible();

    await breadcrumb().click();

    await expectOnList();
  });
});
