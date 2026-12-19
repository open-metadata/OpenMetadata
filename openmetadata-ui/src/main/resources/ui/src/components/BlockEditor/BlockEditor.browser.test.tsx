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
 * playwright/e2e/Features/ContextCenterArticles.spec.ts "Rich Text Editor -
 * Admin Role" (KnowledgeCenterTextEditor.common.ts): the article body editor
 * builds blocks from slash commands, formats text from the keyboard and the
 * bubble menu, undoes and pastes, nests lists, and builds code, task, callout
 * and table blocks. Mounted as the article page mounts it, and each test also
 * checks the HTML the editor hands the page to save.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EntityType } from '../../enums/entity.enum';
import { renderWithApp } from '../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../test/browser/timeouts';
import { EntityAttachmentProvider } from '../common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider';
// Registers the `getByCSS` locator.
import '../../test/browser/entity-matrix/entityMatrix';
import BlockEditor from './BlockEditor';

// ProseMirror's `Mod` is Cmd on macOS and Ctrl elsewhere.
const IS_MAC = navigator.platform.includes('Mac');
const MOD = IS_MAC ? 'Meta' : 'Control';
const chord = (key: string, shift = false) =>
  shift
    ? `{${MOD}>}{Shift>}${key}{/Shift}{/${MOD}}`
    : `{${MOD}>}${key}{/${MOD}}`;

// macOS has no Cmd+End: Cmd+ArrowDown moves the caret to the end of the document.
const DOC_END = IS_MAC ? chord('{ArrowDown}') : chord('{End}');

const editor = () => page.getByCSS('.ProseMirror[contenteditable="true"]');

let saved: string;

/** The HTML the editor last handed the article page to save. */
const savedHtml = () => saved;

// The slash-menu title each typed command filters to the top of the list.
const MENU_TITLE: Record<string, string> = {
  Bullet: 'Bullet List',
  Numbered: 'Numbered List',
  CodeBlock: 'Code Block',
  Task: 'Task List',
};

/** Types `/command`, waits until its entry tops the menu, and runs it. */
const slash = async (command: string) => {
  await userEvent.keyboard(`/${command}`);

  // Enter runs the first entry; pressed before the filter settles it runs the wrong one.
  await expect
    .poll(() => document.querySelector('.slash-command-item')?.id)
    .toBe(`editor-command-${MENU_TITLE[command] ?? command}`);

  await userEvent.keyboard('{Enter}');
};

const typeLines = async (lines: string[]) => {
  for (const line of lines) {
    await userEvent.keyboard(`${line}{Enter}`);
  }
};

/** The caret at the end of the document, out of the block it was in. */
const newParagraph = async () => {
  await userEvent.click(editor());
  await userEvent.keyboard(`${DOC_END}{Enter}{Enter}{Enter}`);
};

const clipboardEvent = (type: 'copy' | 'paste', clipboardData: DataTransfer) =>
  editor()
    .element()
    .dispatchEvent(
      new ClipboardEvent(type, {
        bubbles: true,
        cancelable: true,
        clipboardData,
      })
    );

const formatted = (tag: string, text: string) =>
  Array.from(editor().element().querySelectorAll(tag)).some(
    (node) => node.textContent === text
  );

describe('Article body editor', suiteTimeout(60_000), () => {
  beforeEach(async () => {
    saved = '';
    renderWithApp(
      <EntityAttachmentProvider
        allowFileUpload
        entityFqn="pw_editor_article"
        entityType={EntityType.KNOWLEDGE_PAGE}>
        <BlockEditor
          showInlineAlert={false}
          onChange={(html) => {
            saved = html;
          }}
        />
      </EntityAttachmentProvider>,
      { url: '/editor', path: '/editor' }
    );

    await expect.element(editor(), { timeout: scaled(30_000) }).toBeVisible();

    await userEvent.click(editor());
  }, scaled(60_000));

  test('slash commands build headings, lists, a divider and a quote', async () => {
    for (const level of [1, 2, 3]) {
      await userEvent.keyboard('{Enter}');
      await slash(`H${level}`);
      await userEvent.keyboard(`Heading ${level}`);

      await expect
        .element(page.getByRole('heading', { name: `Heading ${level}`, level }))
        .toBeVisible();
    }

    await newParagraph();
    await slash('Bullet');
    await typeLines(['Item 1', 'Item 2', 'Item 3']);

    await expect
      .element(editor().getByCSS('ul').filter({ hasText: 'Item 3' }))
      .toBeVisible();

    await newParagraph();
    await slash('Numbered');
    await typeLines(['First item', 'Second item', 'Third item']);

    await expect
      .element(editor().getByCSS('ol').filter({ hasText: 'Third item' }))
      .toBeVisible();

    await userEvent.click(editor());
    await userEvent.keyboard(`${DOC_END}{Enter}{Backspace}{Enter}`);
    await slash('Divider');

    await expect.element(editor().getByCSS('hr')).toBeVisible();

    await userEvent.click(editor());
    await userEvent.keyboard(`${DOC_END}{Enter}{Enter}`);
    await slash('Quote');
    await userEvent.keyboard('This is a quote');

    await expect
      .element(
        editor().getByCSS('blockquote').filter({ hasText: 'This is a quote' })
      )
      .toBeVisible();
    expect(
      Array.from(editor().element().querySelectorAll('ol, ul')).some((list) =>
        list.textContent?.includes('This is a quote')
      )
    ).toBe(false);

    await expect.poll(savedHtml).toContain('<h1');

    const html = savedHtml();

    for (const fragment of [
      '<h2',
      '<h3',
      '<ul',
      '<ol',
      '<hr',
      '<blockquote',
      'This is a quote',
    ]) {
      expect(html).toContain(fragment);
    }
  });

  test('formats bold, italic and inline code from the keyboard, and links from the bubble menu', async () => {
    await userEvent.keyboard('Visit OpenMetadata');
    await userEvent.tripleClick(editor().getByText('Visit OpenMetadata'));
    await userEvent.click(
      page.getByCSS('.menu-wrapper').getByRole('button', { name: 'Link' })
    );

    const linkDialog = page.getByRole('dialog', { name: 'Add link' });

    await expect.element(linkDialog).toBeVisible();

    await userEvent.fill(page.getByCSS('#href'), 'https://open-metadata.org');
    await userEvent.click(linkDialog.getByRole('button', { name: 'Save' }));

    const link = editor().getByRole('link', { name: 'Visit OpenMetadata' });

    await expect
      .element(link)
      .toHaveAttribute('href', 'https://open-metadata.org');

    for (const [text, shortcut, tag] of [
      ['Bold text', 'b', 'strong'],
      ['Italic text', 'i', 'em'],
      ['inline code', 'e', 'code'],
    ] as const) {
      await userEvent.click(editor());
      await userEvent.keyboard(`${DOC_END}{Enter}${text}`);
      await userEvent.tripleClick(editor().getByText(text));
      await userEvent.keyboard(chord(shortcut));

      await expect.poll(() => formatted(tag, text)).toBe(true);
    }

    await expect.poll(savedHtml).toContain('<code>inline code</code>');

    const html = savedHtml();

    expect(html).toContain('href="https://open-metadata.org"');
    expect(html).toContain('<strong>Bold text</strong>');
    expect(html).toContain('<em>Italic text</em>');
  });

  test('undo and redo, copy and paste, and select all then bold', async () => {
    await userEvent.keyboard('{Enter}First text');

    await expect.element(editor().getByText('First text')).toBeVisible();

    await userEvent.keyboard(chord('z'));

    await expect
      .element(editor().getByText('First text'))
      .not.toBeInTheDocument();

    await userEvent.click(editor());
    await userEvent.keyboard(chord('z', true));

    await expect.element(editor().getByText('First text')).toBeVisible();

    await userEvent.keyboard('{Enter}Text to copy');
    await userEvent.keyboard(chord('a'));
    // Headless Chromium leaves the OS clipboard alone on Mod+C / Mod+V, so the
    // editor's own copy and paste handlers get the events with a DataTransfer.
    const clipboard = new DataTransfer();
    clipboardEvent('copy', clipboard);

    expect(clipboard.getData('text/plain')).toContain('Text to copy');

    await userEvent.keyboard(`${DOC_END}{Enter}`);
    clipboardEvent('paste', clipboard);

    await expect
      .poll(
        () => editor().getByText('Text to copy', { exact: true }).all().length
      )
      .toBe(2);

    await userEvent.keyboard('{Enter}Select all test');
    await userEvent.keyboard(chord('a'));
    await userEvent.keyboard(chord('b'));

    await expect.poll(() => formatted('strong', 'Select all test')).toBe(true);
    await expect.poll(savedHtml).toContain('<strong>Select all test</strong>');
  });

  test('Tab nests list items under the item above, in bullet and numbered lists', async () => {
    for (const [command, tag, parents, children] of [
      [
        'Bullet',
        'ul',
        ['Parent Item 1', 'Parent Item 2'],
        ['Nested Item 1', 'Nested Item 2'],
      ],
      [
        'Numbered',
        'ol',
        ['First Parent', 'Second Parent'],
        ['First Nested', 'Second Nested'],
      ],
    ] as const) {
      await newParagraph();
      await slash(command);
      await typeLines([...parents]);
      await userEvent.keyboard('{Tab}');
      await typeLines([...children]);

      const parent = editor()
        .getByCSS(`${tag} > li`)
        .filter({ hasText: parents[1] });

      for (const child of children) {
        await expect
          .element(parent.getByCSS(`${tag} li`).filter({ hasText: child }))
          .toBeVisible();
      }
    }

    await expect
      .poll(savedHtml)
      .toMatch(/<p>Second Parent<\/p><ol[^>]*><li[^>]*><p>First Nested/);
    expect(savedHtml()).toMatch(
      /<p>Parent Item 2<\/p><ul[^>]*><li[^>]*><p>Nested Item 1/
    );
  });

  test('builds a code block, a task list and a callout', async () => {
    await newParagraph();
    await slash('CodeBlock');
    await userEvent.keyboard('const test = "code block";');

    await expect
      .element(
        editor()
          .getByCSS('pre code')
          .filter({ hasText: 'const test = "code block"' })
      )
      .toBeVisible();

    await newParagraph();
    await slash('Task');
    await userEvent.keyboard('Task 1{Enter}Task 2{Enter}Task 3');

    const task = (name: string) =>
      editor()
        .getByCSS('li')
        .filter({ hasText: name })
        .getByCSS('input[type="checkbox"]');

    for (const name of ['Task 1', 'Task 2', 'Task 3']) {
      await expect.element(task(name)).toBeVisible();
    }

    await userEvent.click(task('Task 1'));

    await expect.element(task('Task 1')).toBeChecked();

    await newParagraph();
    await slash('Callout');
    await userEvent.keyboard('This is an important callout message');

    await expect
      .element(
        editor()
          .getByCSS('[data-type="callout"]')
          .filter({ hasText: 'This is an important callout message' })
      )
      .toBeVisible();
    await expect.poll(savedHtml).toContain('data-type="callout"');

    const html = savedHtml();

    expect(html).toContain('<pre');
    expect(html).toContain('data-type="taskList"');
    expect(html).toContain('data-checked="true"');
  });

  // A table traps the caret in its cells, and so does a callout, so the table
  // gets an editor of its own.
  test('builds a table and fills its cells', async () => {
    await slash('Table');

    const cell = (row: number, col: number) =>
      editor().getByCSS('table tr').nth(row).getByCSS('td, th').nth(col);

    for (const [row, col, text] of [
      [0, 0, 'Header 1'],
      [0, 1, 'Header 2'],
      [1, 0, 'Row 1 Col 1'],
      [1, 1, 'Row 1 Col 2'],
    ] as const) {
      await userEvent.click(cell(row, col));
      await userEvent.keyboard(text);

      await expect.element(cell(row, col)).toHaveTextContent(text);
    }

    await expect.poll(savedHtml).toContain('Row 1 Col 2');

    expect(savedHtml()).toMatch(
      /<table.*Header 1.*Header 2.*Row 1 Col 1.*Row 1 Col 2/
    );
  });
});
