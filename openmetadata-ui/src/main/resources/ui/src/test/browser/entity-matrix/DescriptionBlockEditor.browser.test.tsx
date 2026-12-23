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
 * playwright/e2e/Features/BlockEditorMathEquations.spec.ts and
 * BlockEditorEmbedLink.spec.ts: the table page's description editor turns a
 * typed `$$…$$` into a math block that survives the save and a reload, and
 * its embed-link form rejects a bad URL without taking the editor down.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ADMIN } from '../fixtures/personas';
import { suiteTimeout } from '../timeouts';
import { entityConfig, mountEntityPage, openPicker } from './entityMatrix';

const table = entityConfig('Table');
const EQUATION = 'x^2 + y^2 = z^2';

const modalEditor = () =>
  page
    .getByCSS('[role="dialog"].description-markdown-editor')
    .getByCSS('.om-block-editor[contenteditable="true"]');
const shownDescription = () => page.getByTestId('asset-description-container');

/** Opens the description editor and puts the caret in it. */
const editDescription = async () => {
  await openPicker(page.getByTestId('edit-description'), modalEditor());
  await userEvent.click(modalEditor());
};

describe('Description block editor', suiteTimeout(60_000), () => {
  // The table starts with no description, so the equation is all it holds.
  // Regression: a math block has no text, and the page showed such a
  // description as "No description" (isDescriptionContentEmpty).
  test('a $$ equation saves as math and still renders after a reload', async () => {
    const { server, reload } = await mountEntityPage(table, ADMIN);
    await editDescription();

    // Typed, not filled: only key input fires the `$$` input rule.
    await userEvent.keyboard(`$$${EQUATION}$$`);

    await expect
      .element(modalEditor().getByCSS('.block-math-equation'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('save'));

    await expect.poll(() => server.patches).toHaveLength(1);

    const [op] = server.patches[0];

    expect(op.path).toBe('/description');
    expect(JSON.stringify(op)).toContain(EQUATION);
    await expect
      .element(shownDescription().getByCSS('.block-math-equation'))
      .toBeVisible();

    await reload();

    await expect
      .element(shownDescription().getByCSS('.block-math-equation .katex'))
      .toBeVisible();
  });

  test('an invalid embed URL shows an error, keeps the editor, and Cancel saves nothing', async () => {
    const { server } = await mountEntityPage(table, ADMIN);
    await editDescription();
    await userEvent.keyboard('{Enter}/Image');

    // Enter before the slash menu shows the command would insert a newline.
    await expect.element(page.getByCSS('#editor-command-Image')).toBeVisible();

    await userEvent.keyboard('{Enter}');
    await userEvent.click(page.getByTestId('add-image-container'));

    const form = page.getByTestId('embed-link-form');

    await expect.element(form).toBeVisible();

    await userEvent.fill(page.getByTestId('embed-input'), 'not-a-valid-url');
    await userEvent.click(form.getByRole('button', { name: /embed image/i }));

    await expect.element(form.getByText('Invalid URL')).toBeVisible();
    // An error boundary would replace the editor.
    await expect.element(modalEditor()).toBeVisible();

    await userEvent.click(form.getByRole('button', { name: 'Close' }));

    await expect.element(form).not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('cancel'));

    await expect.element(modalEditor()).not.toBeInTheDocument();
    await expect.element(page.getByTestId('edit-description')).toBeVisible();
    expect(server.patches).toHaveLength(0);
  });
});
