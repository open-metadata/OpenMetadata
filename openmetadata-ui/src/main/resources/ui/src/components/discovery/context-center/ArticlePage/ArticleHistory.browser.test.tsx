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
 * The version history of an article in AI mode. The whole signed-in app is real; only the network
 * is mocked.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  articleBody,
  AUTOSAVE_WAIT,
  openArticle,
} from '../../../../test/browser/app-mode/articlePage';
import {
  makeArticle,
  servePageVersions,
} from '../../../../test/browser/fixtures/knowledgePages';
import {
  ADMIN,
  DENIED_EVERY_OPERATION,
} from '../../../../test/browser/fixtures/personas';
import { suiteTimeout } from '../../../../test/browser/timeouts';

const FIRST = '<p>Refunds take five days.</p>';
const SECOND =
  '<p>Refunds take three days.</p><div data-type="rule" data-level="must">Ask the owner</div>';

const makeVersion = (version: number, description: string, by: string) =>
  makeArticle(1, {
    displayName: 'Refunds',
    version,
    description,
    updatedBy: by,
    updatedAt: new Date(2025, 11, 14, 20, 59).getTime(),
  });

const TAGGED = {
  ...makeVersion(0.3, SECOND, 'marcus'),
  changeDescription: {
    fieldsAdded: [{ name: 'tags', newValue: '[{"tagFQN":"Keep"}]' }],
  },
};

const history = () =>
  page.getByRole('complementary', { name: 'Version history' });
const row = (name: RegExp) => history().getByRole('button', { name });
const versionBar = () => page.getByTestId('version-bar');
/** The words of the text on screen that carry one kind of mark. */
const marked = (tag: 'del' | 'ins') =>
  [...page.getByTestId('version-text').element().querySelectorAll(tag)].map(
    (element) => element.textContent
  );

const openHistory = async (persona = ADMIN) => {
  const served = await openArticle(persona, TAGGED);
  servePageVersions([
    TAGGED,
    makeVersion(0.2, SECOND, 'dana'),
    makeVersion(0.1, FIRST, 'dana'),
  ]);
  await userEvent.click(page.getByRole('button', { name: 'Version history' }));

  await expect.element(row(/^v0\.1/)).toBeVisible();

  return served;
};

describe('The version history of an article', suiteTimeout(120_000), () => {
  beforeEach(() => localStorage.clear());

  test('it says what each version changed, by whom, and which one agents read', async () => {
    await openHistory();

    await expect.element(row(/^Now/)).toHaveTextContent('Matches v0.2');
    await expect
      .element(row(/^v0\.2/))
      .toHaveTextContent(
        /^v0\.2Agents read thisAdded 1 rule, changed 1 linedana person, Dec 14, 2025, 8:59.PM$/
      );
    await expect
      .element(row(/^v0\.1/))
      .toHaveTextContent(/^v0\.1Created the article/);
  });

  test('a change of the details is a line between the versions', async () => {
    await openHistory();

    await expect
      .element(history().getByText(/^Added the tag Keep\. marcus person/))
      .toBeVisible();
    await expect.element(row(/^v0\.3/)).not.toBeInTheDocument();
  });

  test('it opens beside the article, which stays in its place in the app', async () => {
    await openHistory();

    await expect
      .element(page.getByRole('button', { name: 'Maximize' }))
      .toBeVisible();
    await expect
      .element(
        page
          .getByTestId('article-header')
          .getByRole('navigation', { name: 'Breadcrumb' })
      )
      .toBeVisible();
  });

  test('a version opens read only, with what it changed marked in the text', async () => {
    await openHistory();
    await userEvent.click(row(/^v0\.2/));

    await expect.element(versionBar()).toHaveTextContent(/^v0\.2dana person/);
    await expect
      .element(page.getByTestId('article-status'))
      .toHaveTextContent('Viewing v0.2, read only');
    await expect
      .element(page.getByTestId('version-text').getByLabelText('Content'))
      .toHaveAttribute('contenteditable', 'false');
    expect(marked('del')).toEqual(['five']);
    expect(marked('ins')).toEqual(['three', 'Ask the owner']);
  });

  test('it can show what changed since a version instead', async () => {
    await openHistory();
    await userEvent.click(row(/^v0\.1/));

    expect(marked('ins')).toEqual(['Refunds take five days.']);

    await userEvent.selectOptions(
      versionBar().getByLabelText('Compare'),
      'What changed since then'
    );

    await expect.poll(() => marked('del')).toEqual(['five']);
    expect(marked('ins')).toEqual(['three', 'Ask the owner']);

    await userEvent.click(page.getByRole('button', { name: 'Back to now' }));

    await expect.element(versionBar()).not.toBeInTheDocument();
    await expect.element(articleBody()).toHaveTextContent('three days');
  });

  test('restoring a version makes it the draft, which undo takes back', async () => {
    const { drafts } = await openHistory();
    await userEvent.click(row(/^v0\.1/));
    await userEvent.click(
      page.getByRole('button', { name: 'Restore as draft' })
    );

    await expect.element(articleBody()).toHaveTextContent(/^Refunds take five/);
    await expect
      .poll(() => drafts.saves.at(-1)?.content, AUTOSAVE_WAIT)
      .toBe(FIRST);
    await expect.element(row(/^Now/)).toHaveTextContent('Your draft');
    await expect.element(row(/^v0\.2/)).toBeVisible();
    expect(drafts.published).toEqual([]);

    await userEvent.click(articleBody());
    await userEvent.keyboard('{ControlOrMeta>}z{/ControlOrMeta}');

    await expect.element(articleBody()).toHaveTextContent('three days');
  });

  test('someone who may not edit can read a version and not restore it', async () => {
    await openHistory(DENIED_EVERY_OPERATION);
    await userEvent.click(row(/^v0\.1/));

    await expect
      .element(page.getByRole('button', { name: 'Back to now' }))
      .toBeVisible();
    await expect
      .element(page.getByRole('button', { name: 'Restore as draft' }))
      .not.toBeInTheDocument();
  });
});
