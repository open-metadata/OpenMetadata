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
 * The Status filter on a glossary's terms table, with nested terms. The
 * filter narrows the top level and search results only: expanding a row, or
 * Expand All, shows every child whatever its status. Which terms the server
 * returns for a status is GlossaryTermResourceIT's job.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EntityStatus } from '../../../generated/entity/data/glossaryTerm';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  expandRow,
  filterByStatus,
  glossaryOf,
  searchTerms,
  sent,
  serveGlossaryPage,
  shownTerms,
  termLink,
  TermNode,
  TermRequest,
  waitForTerms,
} from './glossaryPage';

const { Approved, Draft, InReview, Rejected, Deprecated } = EntityStatus;

const GLOSSARY = glossaryOf('PW_Status_Glossary', 1);

const TERMS: TermNode[] = [
  { name: 'BasicParent', children: [{ name: 'BasicChild', status: Draft }] },
  {
    name: 'MultiGrandparent',
    children: [
      {
        name: 'MultiParent',
        status: Draft,
        children: [{ name: 'MultiChild', status: InReview }],
      },
    ],
  },
  {
    name: 'MultiChildrenParent',
    children: [
      { name: 'MultiChild1' },
      { name: 'MultiChild2', status: Draft },
      { name: 'MultiChild3', status: InReview },
      { name: 'MultiChild4', status: Rejected },
    ],
  },
  {
    name: 'DeepLevel0',
    children: [
      {
        name: 'DeepLevel1',
        status: Draft,
        children: [
          {
            name: 'DeepLevel2',
            status: InReview,
            children: [
              {
                name: 'DeepLevel3',
                status: Rejected,
                children: [{ name: 'DeepLevel4', status: Deprecated }],
              },
            ],
          },
        ],
      },
    ],
  },
  {
    name: 'ApprovedParent',
    children: [
      { name: 'ApprovedChild1' },
      { name: 'ApprovedChild2' },
      { name: 'MixedStatusChild', status: Draft },
    ],
  },
  {
    name: 'DraftParent',
    status: Draft,
    children: [{ name: 'DraftChild', status: Draft }],
  },
];

const APPROVED_ROOTS = [
  'BasicParent',
  'MultiGrandparent',
  'MultiChildrenParent',
  'DeepLevel0',
  'ApprovedParent',
];

let requests: TermRequest[];

describe('Glossary terms status filter', suiteTimeout(150_000), () => {
  beforeEach(async () => {
    requests = serveGlossaryPage([{ glossary: GLOSSARY, terms: TERMS }]);
    await renderApp(`/glossary/${GLOSSARY.fullyQualifiedName}`);
    await waitForTerms('BasicParent');
  }, scaled(90_000));

  test('the table opens on the Approved, Draft and In Review top-level terms', async () => {
    expect(sent(requests, 'list')).toEqual([
      expect.objectContaining({
        params: expect.objectContaining({
          directChildrenOf: GLOSSARY.fullyQualifiedName,
          entityStatus: 'Approved,Draft,In Review',
        }),
      }),
    ]);
    expect(shownTerms()).toEqual([...APPROVED_ROOTS, 'DraftParent']);
  });

  test('a status lists only the top-level terms with it; expanding one shows every child whatever its status', async () => {
    await filterByStatus([Approved]);

    expect(
      sent(requests, 'list', {
        directChildrenOf: GLOSSARY.fullyQualifiedName,
        entityStatus: Approved,
      })
    ).toHaveLength(1);
    expect(shownTerms()).toEqual(APPROVED_ROOTS);

    await expandRow('BasicParent');

    await expect.element(termLink('BasicChild')).toBeVisible();

    await expandRow('MultiGrandparent');

    await expect.element(termLink('MultiParent')).toBeVisible();
    await expect.element(termLink('MultiChild')).not.toBeInTheDocument();

    // Children load without the filter.
    const children = sent(requests, 'list').filter(
      (r) => r.params.directChildrenOf !== GLOSSARY.fullyQualifiedName
    );

    expect(children.map((r) => r.params.directChildrenOf)).toEqual([
      'PW_Status_Glossary.BasicParent',
      'PW_Status_Glossary.MultiGrandparent',
    ]);
    expect(children.map((r) => r.params.entityStatus)).toEqual([
      undefined,
      undefined,
    ]);
  });

  test('several statuses are sent together and list the terms with any of them', async () => {
    await filterByStatus([Approved, Draft]);

    expect(
      sent(requests, 'list', { entityStatus: 'Approved,Draft' })
    ).toHaveLength(1);
    expect(shownTerms()).toEqual([...APPROVED_ROOTS, 'DraftParent']);

    await filterByStatus([InReview]);

    expect(sent(requests, 'list', { entityStatus: InReview })).toHaveLength(1);

    await expect.element(termLink('BasicParent')).not.toBeInTheDocument();

    await filterByStatus('all');

    // "All" sends no status at all.
    const last = sent(requests, 'list').at(-1);

    expect(last?.params.directChildrenOf).toBe(GLOSSARY.fullyQualifiedName);
    expect(last?.params).not.toHaveProperty('entityStatus');

    await expect.element(termLink('DraftParent')).toBeVisible();
  });

  test('a search and a status are sent together, and only the nested terms matching both are listed', async () => {
    // Re-saving the same status refetches too, so check the latest search.
    const searchThenFilter = async (q: string, statuses: string[]) => {
      await searchTerms(q);

      await expect.poll(() => sent(requests, 'search', { q }).length).toBe(1);

      await networkIdle();
      await filterByStatus(statuses);

      expect(sent(requests, 'search').at(-1)?.params).toMatchObject({
        q,
        glossaryFqn: GLOSSARY.fullyQualifiedName,
        entityStatus: statuses.join(','),
      });
    };

    await searchThenFilter('BasicChild', [Draft]);

    expect(shownTerms()).toEqual(['BasicChild']);

    await filterByStatus([Approved]);

    expect(shownTerms()).toEqual([]);

    await searchThenFilter('BasicParent', [Draft]);

    expect(shownTerms()).toEqual([]);

    await searchThenFilter('MultiChild', [Draft]);

    expect(shownTerms()).toEqual(['MultiChild2']);

    // A deep leaf is listed on its own, without its parents.
    await searchThenFilter('DeepLevel4', [Deprecated]);

    expect(shownTerms()).toEqual(['DeepLevel4']);
  });

  test('clearing the search keeps the status, and clearing the status keeps the search', async () => {
    await searchTerms('BasicParent');

    await expect
      .poll(() => sent(requests, 'search', { q: 'BasicParent' }).length)
      .toBe(1);

    await networkIdle();
    await filterByStatus([Draft]);

    expect(shownTerms()).toEqual([]);

    await filterByStatus('all');

    const search = sent(requests, 'search', { q: 'BasicParent' }).at(-1);

    expect(search?.params).not.toHaveProperty('entityStatus');

    await expect.element(termLink('BasicParent')).toBeVisible();

    await filterByStatus([Approved]);
    await searchTerms('');

    await expect
      .poll(() => sent(requests, 'list', { entityStatus: Approved }).length)
      .toBe(1);

    await networkIdle();

    expect(shownTerms()).toEqual(APPROVED_ROOTS);
  });

  test('changing the status while a row is expanded reloads the top level', async () => {
    await expandRow('BasicParent');

    await expect.element(termLink('BasicChild')).toBeVisible();

    await filterByStatus([Draft]);

    await expect.element(termLink('BasicParent')).not.toBeInTheDocument();

    expect(shownTerms()).toEqual(['DraftParent']);
  });

  test('Expand All loads the whole tree whatever the status, and Collapse All returns to the filtered top level', async () => {
    const expandAll = page.getByTestId('expand-collapse-all-button');
    const everyTerm = [
      'ApprovedParent',
      'ApprovedChild1',
      'ApprovedChild2',
      'MixedStatusChild',
      'DraftParent',
      'DraftChild',
    ];

    for (const statuses of [[Draft], [Approved]]) {
      await filterByStatus(statuses);
      const before = sent(requests, 'tree').length;
      await userEvent.click(expandAll);

      await expect.element(expandAll).toHaveTextContent('Collapse All');

      for (const name of everyTerm) {
        await expect.element(termLink(name)).toBeVisible();
      }

      const tree = sent(requests, 'tree').slice(before);

      expect(tree).toHaveLength(1);
      expect(tree[0].params).toMatchObject({ glossary: GLOSSARY.id });
      expect(tree[0].params).not.toHaveProperty('entityStatus');

      await userEvent.click(expandAll);

      await expect.element(expandAll).toHaveTextContent('Expand All');
      await expect.element(termLink('DraftChild')).not.toBeInTheDocument();

      await networkIdle();
    }

    expect(shownTerms()).toEqual(APPROVED_ROOTS);
  });
});
