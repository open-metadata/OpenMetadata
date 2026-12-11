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
 * A tag's own page for each role the spec signs in as: what it shows and
 * offers, and what each edit from the header and the manage menu sends. That
 * the server applies the edits, and refuses them to a role without the
 * operation, is TagResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  replaceEditorText,
  setUserOwners,
  USERS,
} from '../entity-matrix/entityMatrix';
import { ADMIN, DATA_CONSUMER, DATA_STEWARD } from '../fixtures/personas';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl } from '../renderWithApp';
import { suiteTimeout } from '../timeouts';
import { classificationOf, openTagPage, serveTagPage, tagOf } from './tagPage';

const CLASSIFICATION = classificationOf('PwTags', 1, {
  mutuallyExclusive: true,
});
const TAG = tagOf(CLASSIFICATION, 'PwTag', 1);
const CERTIFICATION = classificationOf('Certification', 2);
const GOLD = tagOf(CERTIFICATION, 'Gold', 2);

const openManageItem = async (name: string) => {
  await userEvent.click(page.getByTestId('manage-button'));
  await userEvent.click(page.getByRole('menuitem', { name }));
};

describe('Tag page', suiteTimeout(150_000), () => {
  test.each([
    ['an admin', ADMIN, true],
    ['a data consumer', DATA_CONSUMER, false],
    ['a data steward', DATA_STEWARD, false],
  ])(
    'for %s it shows the tag under its classification, with the manage menu only for EditAll',
    async (_, persona, canManage) => {
      serveTagPage(TAG, CLASSIFICATION, persona);
      await openTagPage(TAG, persona);

      await expect
        .element(page.getByTestId('viewer-container'))
        .toHaveTextContent(TAG.description);
      await expect
        .element(page.getByTestId('data-classification-add-button'))
        .toBeVisible();
      await expect
        .element(page.getByText(CLASSIFICATION.name, { exact: true }))
        .toBeVisible();

      if (canManage) {
        await expect.element(page.getByTestId('manage-button')).toBeVisible();
      } else {
        // The domain widget is lazy; until it mounts, add-domain is absent anyway.
        await expect
          .element(page.getByTestId('KnowledgePanel.Domain'))
          .toHaveTextContent(/domain/i);

        expect(page.getByTestId('manage-button').query()).toBeNull();
        expect(page.getByTestId('add-domain').query()).toBeNull();
      }
    }
  );

  test.each([
    ['an admin', ADMIN],
    ['a data consumer', DATA_CONSUMER],
    ['a data steward', DATA_STEWARD],
  ])(
    'for %s a certification tag offers no Add Assets button',
    async (_, persona) => {
      serveTagPage(GOLD, CERTIFICATION, persona);
      await openTagPage(GOLD, persona);
      await userEvent.click(page.getByTestId('assets'));
      await networkIdle();

      expect(
        page.getByTestId('data-classification-add-button').query()
      ).toBeNull();
    }
  );

  test('a disabled tag shows its badge and offers no Add Assets button', async () => {
    const disabled = { ...TAG, disabled: true };
    serveTagPage(disabled, CLASSIFICATION, ADMIN);
    await openTagPage(disabled, ADMIN);

    await expect.element(page.getByTestId('disabled')).toBeVisible();

    await userEvent.click(page.getByTestId('assets'));

    await expect
      .poll(currentUrl)
      .toBe(`/tag/${disabled.fullyQualifiedName}/assets`);

    await networkIdle();

    expect(
      page.getByTestId('data-classification-add-button').query()
    ).toBeNull();
  });

  test('renaming from the manage menu sends the display name', async () => {
    const server = serveTagPage(TAG, CLASSIFICATION, ADMIN);
    await openTagPage(TAG, ADMIN);

    await openManageItem('Rename');
    const modal = page.getByTestId('entity-name-modal');
    await userEvent.fill(
      modal.getByPlaceholder('Enter display name'),
      'TestDisplayName'
    );
    await userEvent.click(modal.getByTestId('save-button'));

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent('TestDisplayName');

    expect(server.patches).toEqual([
      [{ op: 'replace', path: '/displayName', value: 'TestDisplayName' }],
    ]);
  });

  test('restyling from the manage menu sends the icon and colour', async () => {
    const server = serveTagPage(TAG, CLASSIFICATION, ADMIN);
    await openTagPage(TAG, ADMIN);

    await openManageItem('Style');
    const modal = page.getByTestId('icon-color-modal');
    await userEvent.click(modal.getByTestId('icon-picker-btn'));
    await userEvent.click(
      page.getByRole('button', { name: 'Cube01', exact: true })
    );
    await userEvent.click(
      modal.getByRole('button', { name: 'Select color #1470EF' })
    );
    await userEvent.click(modal.getByTestId('save-button'));

    await expect
      .poll(() => server.current().style)
      .toEqual({
        color: '#1470EF',
        iconURL: 'Cube01',
      });
  });

  test.each([
    ['an admin', ADMIN],
    ['a data consumer', DATA_CONSUMER],
    ['a data steward', DATA_STEWARD],
  ])('for %s an edited description is sent and shown', async (_, persona) => {
    const server = serveTagPage(TAG, CLASSIFICATION, persona);
    await openTagPage(TAG, persona);
    const text = `Updated description for ${TAG.name}.`;

    await userEvent.click(page.getByTestId('edit-description'));
    const dialog = page.getByRole('dialog');
    const editor = dialog.getByCSS('.om-block-editor[contenteditable="true"]');

    // Filling before the editor loads the current text appends to it.
    await expect.element(editor).toHaveTextContent(TAG.description);

    await replaceEditorText(editor, text);
    await userEvent.click(dialog.getByTestId('save'));

    await expect.element(dialog).not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('viewer-container'))
      .toHaveTextContent(text);

    expect(server.patches).toEqual([
      [{ op: 'replace', path: '/description', value: `<p>${text}</p>` }],
    ]);
  });

  test('deleting the tag hard-deletes it and opens its classification', async () => {
    const server = serveTagPage(TAG, CLASSIFICATION, ADMIN);
    // The delete opens the classification's page, which lists the
    // classifications and the classification's remaining tags.
    worker.use(
      http.get('/api/v1/classifications', () =>
        HttpResponse.json({ data: [CLASSIFICATION], paging: { total: 1 } })
      ),
      http.get('/api/v1/tags', () =>
        HttpResponse.json({ data: [], paging: { total: 0 } })
      )
    );
    await openTagPage(TAG, ADMIN);

    await openManageItem('Delete');
    await userEvent.click(
      page.getByTestId('delete-modal').getByTestId('confirm-button')
    );

    await expect
      .poll(() => server.hardDeletes)
      .toEqual([{ id: TAG.id, hardDelete: 'true', recursive: 'true' }]);
    await expect.poll(currentUrl).toBe(`/tags/${CLASSIFICATION.name}`);
  });

  test('an owner is added and removed', async () => {
    const server = serveTagPage(TAG, CLASSIFICATION, ADMIN);
    await openTagPage(TAG, ADMIN);

    await setUserOwners([USERS[0]], false, 'add-owner');

    await expect
      .poll(() => (server.current().owners ?? []).map((o) => o.id))
      .toEqual([USERS[0].id]);
    await expect
      .element(page.getByTestId('owner-link').getByText(USERS[0].displayName))
      .toBeVisible();

    await setUserOwners([], true, 'edit-owner');

    await expect.poll(() => server.current().owners ?? []).toEqual([]);
  });
});
