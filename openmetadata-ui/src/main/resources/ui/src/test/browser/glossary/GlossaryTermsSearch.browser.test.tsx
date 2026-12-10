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
 * Searching a glossary's, or a term's, terms. The page sends the text as
 * typed, scoped to the glossary or term it shows; that the server matches
 * any case, within that scope only, is GlossaryTermResourceIT's job.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  glossaryOf,
  searchTerms,
  sent,
  serveGlossaryPage,
  shownTerms,
  termLink,
  TermNode,
  waitForTerms,
} from './glossaryPage';

const GLOSSARY = glossaryOf('PW_Search_Glossary', 2);
const PARENT_FQN = `${GLOSSARY.fullyQualifiedName}.ParentSearchTerm`;

const named = (prefix: string, count: number): TermNode[] =>
  Array.from({ length: count }, (_, i) => ({ name: `${prefix}${i + 1}` }));

const TERMS: TermNode[] = [
  ...named('SearchTestTerm', 15),
  { name: 'ParentSearchTerm', children: named('ChildSearchTerm', 5) },
  ...named('SiblingTerm', 3),
];

const serve = () => serveGlossaryPage([{ glossary: GLOSSARY, terms: TERMS }]);

/** Searches and waits until the page has asked for, and shown, `q`. */
const search = async (requests: ReturnType<typeof serve>, q: string) => {
  const before = sent(requests, 'search', { q }).length;
  await searchTerms(q);

  await expect
    .poll(() => sent(requests, 'search', { q }).length)
    .toBe(before + 1);

  await networkIdle();
};

describe('Glossary terms search', suiteTimeout(150_000), () => {
  test('a search lists the glossary’s matching terms, and clearing it lists the top level again', async () => {
    const requests = serve();
    await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
    await waitForTerms('SearchTestTerm1');

    await search(requests, 'SearchTestTerm5');

    expect(shownTerms()).toEqual(['SearchTestTerm5']);
    expect(sent(requests, 'search').at(-1)?.params).toMatchObject({
      q: 'SearchTestTerm5',
      glossaryFqn: GLOSSARY.fullyQualifiedName,
      offset: '0',
    });

    await search(requests, 'TestTerm');

    expect(shownTerms()).toEqual(
      named('SearchTestTerm', 15).map((t) => t.name)
    );

    const listed = sent(requests, 'list').length;
    await searchTerms('');

    await expect.poll(() => sent(requests, 'list').length).toBe(listed + 1);
    await expect.element(termLink('SearchTestTerm1')).toBeVisible();

    expect(sent(requests, 'list').at(-1)?.params).toMatchObject({
      directChildrenOf: GLOSSARY.fullyQualifiedName,
    });
  });

  test('the text is sent as typed, in any case', async () => {
    const requests = serve();
    await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
    await waitForTerms('SearchTestTerm1');

    for (const q of ['searchtestterm5', 'SEARCHTESTTERM5', 'SeArChTeStTeRm5']) {
      await search(requests, q);

      expect(shownTerms()).toEqual(['SearchTestTerm5']);
    }
  });

  test('a term’s Terms tab searches only within that term', async () => {
    const requests = serve();
    await renderApp(`/glossary/${PARENT_FQN}`);
    await userEvent.click(
      page.getByTestId('terms'),
      // The tab renders before the term's page settles.
      { timeout: scaled(60_000) }
    );
    await waitForTerms('ChildSearchTerm1');

    expect(sent(requests, 'list').at(-1)?.params).toMatchObject({
      directChildrenOf: PARENT_FQN,
    });

    await search(requests, 'SearchTerm');

    expect(sent(requests, 'search').at(-1)?.params).toMatchObject({
      q: 'SearchTerm',
      glossaryFqn: PARENT_FQN,
    });
    expect(shownTerms()).toEqual(
      named('ChildSearchTerm', 5).map((t) => t.name)
    );

    await search(requests, 'ChildSearchTerm3');

    expect(shownTerms()).toEqual(['ChildSearchTerm3']);
  });

  test('a search with no match shows the no-results placeholder until it is cleared', async () => {
    const requests = serve();
    await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
    await waitForTerms('SearchTestTerm1');

    await search(requests, 'NonExistentTermXYZ12345');

    await expect
      .element(page.getByTestId('no-search-results-placeholder'))
      .toBeVisible();

    await searchTerms('');

    await expect.element(termLink('SearchTestTerm1')).toBeVisible();
    await expect
      .element(page.getByTestId('no-search-results-placeholder'))
      .not.toBeInTheDocument();
  });
});
