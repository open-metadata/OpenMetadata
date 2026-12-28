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

import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  articleBody,
  AUTOSAVE_WAIT,
  moveCursor,
  openArticle,
  pickMode,
} from '../../../../test/browser/app-mode/articlePage';
import { makeArticle } from '../../../../test/browser/fixtures/knowledgePages';
import { ADMIN } from '../../../../test/browser/fixtures/personas';
import { suiteTimeout } from '../../../../test/browser/timeouts';

const TABLE =
  '<table><tbody><tr><th><p>Name</p></th><th><p></p></th></tr><tr><td><p>dob</p></td><td><p>Mask</p></td></tr><tr><td><p>email</p></td><td><p>Hash</p></td></tr></tbody></table>';

const open = async (description = TABLE) => {
  const servers = await openArticle(
    ADMIN,
    makeArticle(1, { displayName: 'Table page', description })
  );

  await expect
    .element(articleBody())
    .toHaveAttribute('contenteditable', 'true');

  return servers;
};

const cell = (text: string) => articleBody().getByRole('cell', { name: text });
const button = (name: string) =>
  page.getByRole('button', { name, exact: true });
const pick = async (handle: string, item: string) => {
  await userEvent.click(button(handle));
  await userEvent.click(page.getByRole('menuitem', { name: item }));
};
const readRows = () =>
  [...articleBody().element().querySelectorAll('tr')].map((row) =>
    [...row.querySelectorAll('td p, th p')]
      .map((text) => text.textContent ?? '')
      .join('|')
  );

describe('a table in an article', suiteTimeout(120_000), () => {
  beforeEach(() => localStorage.clear());

  test('a new one has three columns that say their number, and the cursor in the first', async () => {
    await open('<p>Before</p>');
    await userEvent.click(articleBody().getByText('Before'));
    await moveCursor('{End}');
    await userEvent.keyboard('{Enter}/table{Enter}Name');

    // What an empty column says is drawn by CSS, so it never counts as the article's text.
    await expect
      .poll(() =>
        [...articleBody().element().querySelectorAll('[data-placeholder]')].map(
          (prompt) => prompt.getAttribute('data-placeholder')
        )
      )
      .toEqual(['Column 2', 'Column 3']);
    expect(readRows()[0]).toMatch(/^Name/);
    expect(readRows()).toHaveLength(3);
  });

  test('the menus of rows and columns change the table, one undo at a time', async () => {
    const { drafts } = await open();
    await userEvent.click(cell('dob'));

    await pick('Row 1 options', 'Move down');

    await expect.poll(() => readRows()[2]).toBe('dob|Mask');

    await pick('Column 1 options', 'Move right');

    await expect.poll(() => readRows()[2]).toBe('Mask|dob');

    await userEvent.keyboard('{ControlOrMeta>}z{/ControlOrMeta}');

    await expect.poll(() => readRows()[2]).toBe('dob|Mask');

    await userEvent.keyboard('{ControlOrMeta>}z{/ControlOrMeta}');

    await expect.poll(() => readRows()[1]).toBe('dob|Mask');

    await pick('Column 2 options', 'Delete column');

    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .not.toContain('Mask');
  });

  test('a menu says what does not apply, moves by arrows and closes with Escape', async () => {
    await open();
    await userEvent.click(cell('dob'));
    await userEvent.click(button('Row 1 options'));
    const item = (name: string) => page.getByRole('menuitem', { name });

    await expect.element(item('Insert row above')).toHaveFocus();
    await expect.element(item('Move up')).toBeDisabled();

    await userEvent.keyboard('{ArrowUp}');

    await expect.element(item('Delete row')).toHaveFocus();

    await userEvent.keyboard('{Escape}');

    await expect.element(page.getByRole('menu')).not.toBeInTheDocument();
    await expect.element(button('Row 1 options')).toHaveFocus();
  });

  test('Tab goes through the cells and makes a row after the last one', async () => {
    await open();
    await userEvent.click(cell('Hash'));
    await userEvent.keyboard('{Tab}phone{Tab}Drop');

    await expect.poll(readRows).toHaveLength(4);
    expect(readRows()[3]).toBe('phone|Drop');
  });

  test('cells copied from a spreadsheet fill the table and make it bigger', async () => {
    await open();
    await userEvent.click(cell('Hash'));
    const data = new DataTransfer();
    data.setData('text/plain', 'Drop\tNow\nKeep\tLater');
    articleBody()
      .element()
      .dispatchEvent(
        new ClipboardEvent('paste', {
          bubbles: true,
          cancelable: true,
          clipboardData: data,
        })
      );

    await expect
      .poll(readRows)
      .toEqual(['Name||', 'dob|Mask|', 'email|Drop|Now', '|Keep|Later']);
  });

  test('a column is resized by its edge, and Markdown leaves the widths alone', async () => {
    const { drafts } = await open();
    const edge = articleBody().getByTitle('Drag to resize').first();
    await userEvent.hover(edge);
    const { x, y } = edge.element().getBoundingClientRect();
    const width = articleBody()
      .getByRole('table')
      .element()
      .getBoundingClientRect().width;
    edge.element().dispatchEvent(
      new PointerEvent('pointerdown', {
        bubbles: true,
        clientX: x,
        clientY: y,
      })
    );
    window.dispatchEvent(
      new PointerEvent('pointermove', { clientX: x + width / 4, clientY: y })
    );
    window.dispatchEvent(new PointerEvent('pointerup'));

    await expect
      .poll(() => {
        const [first, second] = [
          ...articleBody().element().querySelectorAll('th'),
        ].map((header) => header.getBoundingClientRect().width);

        return Math.round((first / second) * 10) / 10;
      })
      .toBe(3);
    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toMatch(/<col style="width: \d+px;"><col style="width: \d+px;">/);

    await userEvent.click(button('Markdown'));

    await expect
      .element(page.getByLabelText('Markdown source'))
      .toHaveValue(expect.stringContaining('| dob | Mask |'));
  });

  test('a table opens with the widths it was saved with', async () => {
    await open(
      TABLE.replace(
        '<tbody>',
        '<colgroup><col style="width: 600px;"><col style="width: 200px;"></colgroup><tbody>'
      )
    );
    const [first, second] = [
      ...articleBody().element().querySelectorAll('th'),
    ].map((header) => header.getBoundingClientRect().width);

    expect(first / second).toBeCloseTo(3, 1);
  });

  test('only Editing has the controls of a table', async () => {
    await open();

    await expect.element(button('Add a column')).toBeInTheDocument();

    await pickMode('Viewing');

    await expect.element(button('Add a column')).not.toBeInTheDocument();
    await expect.element(button('Row 1 options')).not.toBeInTheDocument();
  });
});

describe('the contents of an article', suiteTimeout(120_000), () => {
  beforeEach(() => localStorage.clear());

  const LONG = ['First', 'Second', 'Third']
    .map((name) => `<h2>${name}</h2>${'<p>Line of text</p>'.repeat(30)}`)
    .join('');
  const contents = () => page.getByRole('navigation', { name: 'Contents' });

  test('open from the edge, take someone to a heading and show where they are', async () => {
    await open(LONG);
    // Only then the text scrolls inside the page here, as it does in the app.
    await userEvent.click(button('Maximize'));
    await userEvent.click(button('Show contents'));
    const entry = contents().getByRole('button', { name: 'Third' });

    await expect.element(entry).toBeVisible();

    await userEvent.click(entry);

    await expect
      .element(articleBody().getByRole('heading', { name: 'Third' }))
      .toBeInViewport();
    await expect.element(entry).toHaveAttribute('aria-current', 'true');
  });

  test('are not there for an article with one heading', async () => {
    await open('<h2>Only one</h2><p>Text</p>');

    await expect.element(contents()).not.toBeInTheDocument();
  });
});
