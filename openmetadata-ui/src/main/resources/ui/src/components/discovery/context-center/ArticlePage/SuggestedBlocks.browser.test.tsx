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
 * New blocks in Suggesting mode: writing one with the block menu, and deciding on it in the text.
 * The whole signed-in app is real; only the network is mocked.
 */
import { http } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  InlineReview,
  ReplacementType,
} from '../../../../generated/entity/feed/inlineReview';
import {
  articleBody,
  moveCursor,
  openArticle,
  pickMode,
} from '../../../../test/browser/app-mode/articlePage';
import { makeSuggestion } from '../../../../test/browser/fixtures/inlineReviews';
import { makeArticle } from '../../../../test/browser/fixtures/knowledgePages';
import {
  ADMIN,
  DENIED_EVERY_OPERATION,
} from '../../../../test/browser/fixtures/personas';
import { ADMIN_OWNER } from '../../../../test/browser/fixtures/user';
import { worker } from '../../../../test/browser/msw';
import { networkIdle } from '../../../../test/browser/network';
import { suiteTimeout } from '../../../../test/browser/timeouts';

const TEXT = '<p>Withhold address.</p><p>Mask dob.</p>';
const ARTICLE = makeArticle(1, {
  displayName: 'PII Handling',
  description: TEXT,
  version: 0.5,
  owners: [ADMIN_OWNER],
});
const suggestScope = (overrides: Partial<InlineReview> = {}) =>
  makeSuggestion(1, '', '<h2>Scope</h2>', {
    anchor: {
      quote: '',
      prefix: '\nWithhold address.',
      suffix: '\nMask dob.',
    },
    replacementType: ReplacementType.Blocks,
    ...overrides,
  });

const text = () => articleBody().first();
const newBlock = () => page.getByTestId('new-block');
const newText = () => newBlock().getByRole('textbox', { name: 'New block' });
const suggested = () => text().getByRole('group', { name: 'New block' });
const cards = () =>
  page.getByRole('complementary', { name: 'Comments' }).getByRole('article');
const suggest = () =>
  userEvent.click(newBlock().getByRole('button', { name: 'Suggest' }));

/** Starts a new block under a line, the way a person does it. */
const addUnder = async (line: string) => {
  await userEvent.click(text().getByText(line));
  await moveCursor('{End}');
  await userEvent.keyboard('{Enter}');

  await expect.element(newText()).toHaveFocus();
};

describe('New blocks in Suggesting mode', suiteTimeout(120_000), () => {
  beforeEach(() => localStorage.clear());

  test('a reader adds a block from the menu as a suggestion', async () => {
    const { drafts, reviewed } = await openArticle(
      DENIED_EVERY_OPERATION,
      ARTICLE
    );
    await pickMode('Suggesting');
    await addUnder('Withhold address.');
    await userEvent.keyboard('/small');

    await expect
      .element(newBlock().getByRole('menuitem', { name: 'Small heading' }))
      .toBeVisible();

    await userEvent.keyboard('{Enter}Exceptions');
    await suggest();

    await expect.poll(() => reviewed.creates.length).toBe(1);
    expect(reviewed.creates[0]).toEqual({
      kind: 'Suggestion',
      anchor: {
        quote: '',
        prefix: '\nWithhold address.',
        suffix: '\nMask dob.',
      },
      replacement: '<h3>Exceptions</h3>',
      replacementType: 'Blocks',
    });
    await expect
      .element(suggested().getByRole('heading', { name: 'Exceptions' }))
      .toBeVisible();
    await expect.element(newBlock()).not.toBeInTheDocument();
    await expect.element(cards()).toHaveTextContent('New block');
    expect(drafts.saves).toHaveLength(0);

    await networkIdle();
  });

  test('what is typed before the new block has opened goes into it', async () => {
    const { reviewed } = await openArticle(ADMIN, ARTICLE);
    await pickMode('Suggesting');
    await userEvent.click(text().getByText('Mask dob.'));
    await moveCursor('{End}');
    await userEvent.keyboard('{Enter}Phone too.');

    await expect.element(newText()).toHaveTextContent('Phone too.');

    await suggest();

    await expect.poll(() => reviewed.creates.length).toBe(1);
    expect(reviewed.creates[0].replacement).toBe('<p>Phone too.</p>');

    await networkIdle();
  });

  test('the space under the text starts a new block after the last one', async () => {
    const { reviewed } = await openArticle(ADMIN, ARTICLE);
    await pickMode('Suggesting');
    await userEvent.click(
      page.getByRole('button', { name: /^Click to keep writing/ })
    );

    await expect.element(newText()).toHaveFocus();

    await userEvent.keyboard(
      'Phone too.{ControlOrMeta>}{Enter}{/ControlOrMeta}'
    );

    await expect.poll(() => reviewed.creates.length).toBe(1);
    expect(reviewed.creates[0]).toMatchObject({
      anchor: { quote: '', prefix: expect.stringMatching(/Mask dob\.$/) },
      replacement: '<p>Phone too.</p>',
    });

    await networkIdle();
  });

  test('Escape closes the menu first and then the new block', async () => {
    const { reviewed } = await openArticle(ADMIN, ARTICLE);
    await pickMode('Suggesting');
    await addUnder('Mask dob.');
    await userEvent.keyboard('/');
    const menu = newBlock().getByRole('menu', { name: 'Blocks' });

    await expect.element(menu).toBeVisible();

    await userEvent.keyboard('{Escape}');

    await expect.element(menu).not.toBeInTheDocument();
    await expect.element(newBlock()).toBeVisible();

    await userEvent.keyboard('{Escape}');

    await expect.element(newBlock()).not.toBeInTheDocument();
    expect(reviewed.creates).toHaveLength(0);

    await networkIdle();
  });

  test('a block written offline stays open and is sent once', async () => {
    const { reviewed } = await openArticle(ADMIN, ARTICLE);
    await pickMode('Suggesting');
    reviewed.setOffline(true);
    await addUnder('Mask dob.');
    await userEvent.keyboard('Phone too.');
    await suggest();

    await expect.poll(reviewed.getFailedCount).toBe(1);
    await expect.element(newText()).toHaveTextContent('Phone too.');

    reviewed.setOffline(false);
    globalThis.dispatchEvent(new Event('online'));
    await suggest();

    await expect.poll(() => reviewed.creates.length).toBe(1);
    await expect.element(newBlock()).not.toBeInTheDocument();

    await networkIdle();

    expect(reviewed.creates).toHaveLength(1);
  });

  test('nothing about a block changes while it is being sent', async () => {
    const { reviewed } = await openArticle(ADMIN, ARTICLE);
    let send: () => void = () => undefined;
    const sending = new Promise<void>((resolve) => {
      send = resolve;
    });
    worker.use(
      http.post(`/api/v1/inlineReviews/page/${ARTICLE.id}`, async () => {
        await sending;
      })
    );
    await pickMode('Suggesting');
    await addUnder('Mask dob.');
    await userEvent.keyboard('Phone too.');
    await suggest();

    await expect
      .element(newBlock().getByRole('button', { name: 'Cancel' }))
      .toBeDisabled();
    await expect.element(newText()).toHaveAttribute('contenteditable', 'false');

    send();

    await expect.poll(() => reviewed.creates.length).toBe(1);
    await expect.element(newBlock()).not.toBeInTheDocument();
    await expect.element(suggested()).toHaveTextContent('Phone too.');

    await networkIdle();
  });

  test('leaving Suggesting sends the block that was written', async () => {
    const { reviewed } = await openArticle(ADMIN, ARTICLE);
    await pickMode('Suggesting');
    await addUnder('Mask dob.');
    await userEvent.keyboard('Phone too.');
    await pickMode('Editing');

    await expect.poll(() => reviewed.creates.length).toBe(1);
    await expect.element(newBlock()).not.toBeInTheDocument();
    await expect.element(suggested()).toHaveTextContent('Phone too.');

    await networkIdle();
  });

  test('accepting puts the block in the text and undo takes it out', async () => {
    const { drafts, reviewed } = await openArticle(ADMIN, ARTICLE, [
      suggestScope(),
    ]);
    await userEvent.click(suggested().getByRole('button', { name: 'Accept' }));

    await expect.poll(() => reviewed.decisions.length).toBe(1);
    expect(drafts.saves.at(-1)?.content).toBe(
      '<p>Withhold address.</p><h2>Scope</h2><p>Mask dob.</p>'
    );
    await expect.element(suggested()).not.toBeInTheDocument();

    await userEvent.click(cards().getByRole('button', { name: 'Undo' }));

    await expect.poll(() => drafts.saves.at(-1)?.content).toBe(TEXT);
    await expect
      .element(suggested().getByRole('heading', { name: 'Scope' }))
      .toBeVisible();

    await networkIdle();
  });

  test('a refused undo of an accepted block can be tried again', async () => {
    const { drafts, reviewed } = await openArticle(ADMIN, ARTICLE, [
      suggestScope(),
    ]);
    await userEvent.click(suggested().getByRole('button', { name: 'Accept' }));

    await expect.poll(() => reviewed.decisions.length).toBe(1);

    const allowDecisions = reviewed.refuseDecisions(500);
    const undo = cards().getByRole('button', { name: 'Undo' });
    await userEvent.click(undo);

    await expect.poll(reviewed.getFailedCount).toBe(1);

    allowDecisions();
    await userEvent.click(undo);

    await expect.poll(() => reviewed.decisions.length).toBe(2);
    expect(drafts.saves.at(-1)?.content).toBe(TEXT);

    await networkIdle();
  });

  test('a suggestion with blocks that are not well formed can still be rejected', async () => {
    const { reviewed } = await openArticle(ADMIN, ARTICLE, [
      suggestScope({
        replacement:
          '<div data-type="query">SELECT 1</div><div data-type="file-attachment" data-temp-file="{"></div>',
      }),
    ]);

    await expect.element(suggested()).toHaveTextContent('SELECT 1');

    await userEvent.click(
      suggested().getByRole('button', { name: 'Reject change' })
    );

    await expect.poll(() => reviewed.decisions.length).toBe(1);
    await expect.element(suggested()).not.toBeInTheDocument();
  });

  test('rejecting leaves the text alone, and Viewing hides the block', async () => {
    const { drafts, reviewed } = await openArticle(ADMIN, ARTICLE, [
      suggestScope(),
    ]);
    await pickMode('Viewing');

    await expect.element(suggested()).not.toBeInTheDocument();

    await pickMode('Editing');
    await userEvent.click(suggested().getByRole('button', { name: 'Reject' }));

    await expect.poll(() => reviewed.decisions.length).toBe(1);
    await expect.element(suggested()).not.toBeInTheDocument();
    expect(drafts.saves).toHaveLength(0);

    await networkIdle();
  });

  test('the Markdown shows a suggested block and takes a new one', async () => {
    const { drafts, reviewed } = await openArticle(ADMIN, ARTICLE, [
      suggestScope(),
    ]);
    await userEvent.click(page.getByRole('button', { name: 'Markdown' }));
    const source = page.getByLabelText('Markdown source');
    const getSource = () =>
      (source.element() as HTMLTextAreaElement).value.split('---\n\n')[1];

    await expect
      .poll(getSource)
      .toBe('Withhold address.\n\n{++\n\n## Scope\n\n++}\n\nMask dob.');

    await userEvent.fill(
      source,
      `${
        (source.element() as HTMLTextAreaElement).value
      }\n\n{++\n\n### Phone\n\n++}`
    );
    await userEvent.click(text().getByText('Mask dob.'));

    await expect.poll(() => reviewed.creates.length).toBe(1);
    expect(reviewed.creates[0]).toMatchObject({
      anchor: { quote: '', prefix: expect.stringMatching(/Mask dob\.$/) },
      replacement: '<h3>Phone</h3>',
      replacementType: 'Blocks',
    });
    expect(drafts.saves).toHaveLength(0);

    await networkIdle();
  });
});
