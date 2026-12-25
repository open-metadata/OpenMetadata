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
 * The blocks of an article in AI mode: the menu a slash opens, the handle beside a block, and the
 * controls inside blocks. The whole signed-in app is real; only the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  articleBody,
  AUTOSAVE_WAIT,
  openArticle,
  typeInArticle,
} from '../../../../test/browser/app-mode/articlePage';
import { makeArticle } from '../../../../test/browser/fixtures/knowledgePages';
import {
  ADMIN,
  DENIED_EVERY_OPERATION,
} from '../../../../test/browser/fixtures/personas';
import { worker } from '../../../../test/browser/msw';
import { suiteTimeout } from '../../../../test/browser/timeouts';

const open = (description: string, persona = ADMIN) =>
  openArticle(
    persona,
    makeArticle(1, { displayName: 'PII Handling', description })
  );

const menu = () => page.getByRole('menu', { name: 'Blocks' });
const item = (name: string) => menu().getByRole('menuitem', { name });
const actions = () => page.getByRole('menu', { name: 'Block actions' });

const openActions = async (words: string) => {
  await userEvent.hover(articleBody().getByText(words));
  await userEvent.click(page.getByRole('button', { name: 'Block actions' }));

  await expect.element(actions()).toBeVisible();
};

const PASTE_INTO = makeArticle(1, {
  displayName: 'PII Handling',
  description: '<p>Before.</p>',
});
const PASTED_METRIC = {
  id: 'b2f7c1de-0000-4000-8000-0000000000b1',
  name: 'late_rate',
  fullyQualifiedName: 'late_rate',
};

describe('Blocks of an article', suiteTimeout(120_000), () => {
  beforeEach(() => localStorage.clear());

  test('a slash opens the menu, typing filters it and Enter adds the block', async () => {
    const { drafts } = await open('<p>Before.</p>');
    await typeInArticle('{Enter}/');

    await expect.element(item('Verified query')).toBeInTheDocument();

    await userEvent.keyboard('rul');

    await expect.element(item('Rule')).toBeVisible();
    expect(menu().getByRole('menuitem').elements()).toHaveLength(1);

    await userEvent.keyboard('{Enter}Mask the date of birth');

    await expect.element(menu()).not.toBeInTheDocument();
    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toBe(
        '<p>Before.</p><div data-level="must" data-type="rule">Mask the date of birth</div>'
      );
  });

  test('arrow keys choose in the menu', async () => {
    const { drafts } = await open('<p>Before.</p>');
    await typeInArticle('{Enter}/{ArrowDown}{Enter}Scope');

    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toBe('<p>Before.</p><h2>Scope</h2>');
  });

  test('Escape closes the menu and keeps the slash as text', async () => {
    const { drafts } = await open('<p>Before.</p>');
    await typeInArticle('{Enter}/etc');

    await expect.element(menu()).toHaveTextContent('No blocks match');

    await userEvent.keyboard('{Escape}/hosts');

    await expect.element(menu()).not.toBeInTheDocument();
    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toBe('<p>Before.</p><p>/etc/hosts</p>');
  });

  test('Markdown typed at the start of a line becomes a block, and Backspace takes it back', async () => {
    const { drafts } = await open('<p>Before.</p>');
    await typeInArticle('{Enter}## Scope{Home}');

    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toBe('<p>Before.</p><h2>Scope</h2>');

    await userEvent.keyboard('{Backspace}');

    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toBe('<p>Before.</p><p>Scope</p>');
  });

  test('the handle turns a block into another kind', async () => {
    const { drafts } = await open('<p>One</p><p>Two</p>');
    await openActions('Two');

    await expect
      .element(actions().getByRole('menuitemradio', { name: 'Text' }))
      .toBeChecked();

    await userEvent.click(
      actions().getByRole('menuitemradio', { name: 'Agent note' })
    );

    await expect.element(articleBody()).toHaveTextContent('For agents');
    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toBe('<p>One</p><div data-type="agents">Two</div>');
  });

  test('moving keeps the menu open on the block that moved', async () => {
    const { drafts } = await open('<p>One</p><p>Two</p><p>Three</p>');
    await openActions('Three');
    await userEvent.click(actions().getByRole('menuitem', { name: 'Move up' }));
    await userEvent.click(actions().getByRole('menuitem', { name: 'Move up' }));

    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toBe('<p>Three</p><p>One</p><p>Two</p>');
  });

  test('the handle starts a comment on the words of its block', async () => {
    const { reviewed } = await open('<p>One</p><p>Two words</p>');
    await openActions('Two words');
    await userEvent.click(actions().getByRole('menuitem', { name: 'Comment' }));
    const column = page.getByRole('complementary', { name: 'Comments' });
    await userEvent.fill(column.getByRole('textbox').first(), 'Which two?');
    await userEvent.click(
      column.getByRole('button', { name: 'Comment', exact: true })
    );

    await expect.poll(() => reviewed.creates.length).toBe(1);
    expect(reviewed.creates[0].anchor.quote).toBe('Two words');
  });

  test('the controls inside blocks change what is saved', async () => {
    const { drafts } = await open(
      '<div data-type="rule" data-level="must">Mask it</div><table><tbody><tr><th><p>Column</p></th></tr></tbody></table>'
    );
    await userEvent.click(page.getByRole('button', { name: 'Change level' }));

    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toContain('data-level="should"');

    await userEvent.click(page.getByRole('button', { name: 'Add a row' }));

    await expect
      .poll(() => articleBody().getByRole('row').elements().length)
      .toBe(2);
  });

  test('an opened toggle stays open while its detail is written', async () => {
    const { drafts } = await open(
      '<div data-type="toggle"><p>Exceptions</p><p>None</p></div>'
    );
    await userEvent.click(page.getByRole('button', { name: 'Open or close' }));
    await userEvent.click(articleBody().getByText('None'));
    await userEvent.keyboard('{End} so far');

    await expect.element(articleBody().getByText('None so far')).toBeVisible();
    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toBe(
        '<div data-type="toggle"><p>Exceptions</p><p>None so far</p></div>'
      );
  });

  test('a reader opens a toggle and changes nothing', async () => {
    const { drafts } = await open(
      '<div data-type="toggle"><p>Exceptions</p><p>None so far</p></div><div data-type="rule" data-level="must">Mask it</div>',
      DENIED_EVERY_OPERATION
    );
    const detail = articleBody().getByText('None so far');

    await expect.element(detail).not.toBeVisible();

    await userEvent.click(page.getByRole('button', { name: 'Open or close' }));

    await expect.element(detail).toBeVisible();

    await userEvent.click(page.getByRole('button', { name: 'Change level' }));

    await expect.element(articleBody()).toHaveTextContent('Must');
    await expect
      .element(page.getByRole('button', { name: 'Block actions' }))
      .not.toBeInTheDocument();
    expect(drafts.saves).toHaveLength(0);
  });

  const TABLE_ID = 'b2f7c1de-0000-4000-8000-000000000001';
  const withItem = (kind: string) =>
    `<p>Before.</p><div data-type="catalog-item" data-kind="${kind}" data-id="${TABLE_ID}"></div>`;
  const serveTable = (respond: () => Response) =>
    worker.use(http.get(`/api/v1/tables/${TABLE_ID}`, respond));
  const TABLE = {
    id: TABLE_ID,
    name: 'consumers',
    fullyQualifiedName: 'raw.bureau.consumers',
    owners: [{ id: 'o1', type: 'team', name: 'Credit Risk' }],
    testSuite: { id: 's1', type: 'testSuite' },
  };

  test('a live block shows the item as it is now', async () => {
    serveTable(() => HttpResponse.json(TABLE));
    worker.use(
      http.get('/api/v1/dataQuality/testSuites/executionSummary', () =>
        HttpResponse.json({ success: 11, failed: 1, total: 12 })
      )
    );
    await open(withItem('quality'));

    await expect
      .element(articleBody().getByRole('link', { name: 'consumers' }))
      .toBeVisible();
    await expect
      .element(articleBody())
      .toHaveTextContent('Table, owned by Credit Risk');
    await expect
      .element(articleBody())
      .toHaveTextContent('11 of 12 tests pass');
  });

  test('a live block keeps the name of a deleted item but does not link to it', async () => {
    serveTable(() => HttpResponse.json({ ...TABLE, deleted: true }));
    await open(withItem('table'));

    await expect.element(articleBody().getByText('Deleted')).toBeVisible();
    await expect.element(articleBody()).toHaveTextContent('consumers');
    expect(articleBody().getByRole('link').elements()).toHaveLength(0);
  });

  test.each([
    [403, 'You don’t have access to this item.'],
    [404, 'This item no longer exists.'],
  ])(
    'a live block answered with %i says why it is empty',
    async (status, message) => {
      serveTable(() =>
        HttpResponse.json({ message: 'raw.bureau.consumers' }, { status })
      );
      await open(withItem('table'));

      await expect.element(articleBody()).toHaveTextContent(message);
      await expect.element(articleBody()).not.toHaveTextContent('consumers');
    }
  );

  test('an editor is told which blocks show deleted items', async () => {
    serveTable(() => HttpResponse.json({ ...TABLE, deleted: true }));
    await open(withItem('table') + '<p>After.</p>');
    const note = page.getByTestId('missing-items-note');

    await expect
      .element(note)
      .toHaveTextContent(
        'A block shows an item that is no longer in the catalog:'
      );

    await userEvent.click(note.getByRole('button', { name: 'consumers' }));

    await expect.element(articleBody()).toHaveFocus();

    await userEvent.keyboard('{Backspace}');

    await expect.element(note).not.toBeInTheDocument();
    await expect.element(articleBody()).toHaveTextContent('After.');
  });

  test('a reader is not told about blocks they cannot change', async () => {
    serveTable(() => HttpResponse.json({ ...TABLE, deleted: true }));
    await open(withItem('table'), DENIED_EVERY_OPERATION);

    await expect.element(articleBody().getByText('Deleted')).toBeVisible();
    await expect
      .element(page.getByTestId('missing-items-note'))
      .not.toBeInTheDocument();
  });

  test('a verified query saves its question and its SQL', async () => {
    const { drafts } = await open('<p>Before.</p>');
    await typeInArticle('{Enter}/verified{Enter}1');
    await userEvent.fill(
      page.getByRole('textbox', { name: 'Question' }),
      'How many are late?'
    );

    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toBe(
        '<p>Before.</p><div data-question="How many are late?" data-type="query"><pre>SELECT 1</pre></div>'
      );
  });

  describe('Pasting', () => {
    /** Pastes what another app put on the clipboard, by its type. */
    const paste = async (contents: Record<string, string>) => {
      const clipboardData = new DataTransfer();
      Object.entries(contents).forEach(([type, text]) =>
        clipboardData.setData(type, text)
      );
      await userEvent.click(articleBody());
      await userEvent.keyboard('{End}{Enter}');
      articleBody()
        .element()
        .dispatchEvent(
          new ClipboardEvent('paste', {
            bubbles: true,
            cancelable: true,
            clipboardData,
          })
        );
    };

    test('Markdown becomes blocks, live ones included', async () => {
      const { drafts } = await openArticle(ADMIN, PASTE_INTO, [], () =>
        worker.use(
          http.get('/api/v1/metrics/name/late_rate', () =>
            HttpResponse.json(PASTED_METRIC)
          ),
          http.get(`/api/v1/metrics/${PASTED_METRIC.id}`, () =>
            HttpResponse.json(PASTED_METRIC)
          )
        )
      );
      await paste({
        'text/plain':
          '## Scope\n\n- One\n- Two\n\n::metric{fqn="late_rate"}\n\n:::rule{level="must"}\nMask it.\n:::',
      });

      await expect
        .element(articleBody().getByRole('heading', { name: 'Scope' }))
        .toBeVisible();
      await expect.element(articleBody().getByText('Mask it.')).toBeVisible();
      await expect
        .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
        .toContain(PASTED_METRIC.id);
      expect(articleBody().getByRole('listitem').elements()).toHaveLength(2);
      await expect
        .element(articleBody().getByText('Before.'))
        .toBeInTheDocument();
    });

    test('text copied from a page keeps the formatting it brings', async () => {
      await openArticle(ADMIN, PASTE_INTO);
      await paste({
        'text/plain': '## not a heading',
        'text/html': '<p><strong>## not a heading</strong></p>',
      });

      await expect
        .element(articleBody().getByText('## not a heading'))
        .toBeVisible();
      await expect
        .element(articleBody().getByRole('heading'))
        .not.toBeInTheDocument();
    });
  });
});
