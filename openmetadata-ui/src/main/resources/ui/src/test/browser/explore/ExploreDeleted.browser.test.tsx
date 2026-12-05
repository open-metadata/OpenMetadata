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
 * playwright/e2e/Flow/ExploreDiscovery.spec.ts: which deleted flag Explore
 * sends. The "Deleted" switch (URL `showDeleted`) sets the `deleted`
 * parameter of the results search and of the quick filters' suggestions; an
 * advanced search with its own Deleted condition makes the page drop the
 * `deleted` parameter (ExplorePureUtils parseSearchParams), so only the clause
 * decides. Real page; only the network is mocked.
 * Which documents a flag returns is the search server's concern
 * (SearchResourceIT).
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  Explore,
  openExplore,
  queryFilterOf,
  serveExplore,
} from '../advanced-search/queryBuilder';
import { scaled, suiteTimeout } from '../timeouts';

const TABLE = 'pw_deleted_table';
const SCHEMA = 'pw_deleted_schema';

const rule = (
  field: string,
  operator: string,
  value: unknown,
  type: string
) => ({
  type: 'rule',
  properties: {
    field,
    operator,
    fieldSrc: 'field',
    value: [value],
    valueSrc: ['value'],
    operatorOptions: null,
    valueType: [type],
    ...(type === 'select'
      ? { asyncListValues: [{ value, title: value }] }
      : {}),
  },
});

/** An advanced search link as other pages build it: the query builder's tree. */
const tree = (deleted?: boolean) => ({
  id: '8baba8ab-89ab-4cde-b012-3197e53630f9',
  type: 'group',
  properties: { conjunction: 'AND', not: false },
  children1: {
    '99a9b98a-4567-489a-bcde-f197e53630f9': {
      type: 'group',
      properties: { conjunction: 'AND', not: false },
      children1: {
        '898ba9bb-0123-4456-b89a-b197e53630f9': rule(
          'name.keyword',
          'select_equals',
          TABLE,
          'select'
        ),
        '9aaa99ba-89ab-4cde-b012-3197e5458b56': rule(
          'databaseSchema.displayName.keyword',
          'select_equals',
          SCHEMA,
          'select'
        ),
        ...(deleted === undefined
          ? {}
          : {
              '9a89a899-cdef-4012-b456-7197e8b38b31': rule(
                'deleted',
                'equal',
                deleted,
                'boolean'
              ),
            }),
      },
    },
  },
});

/**
 * The results search that carries the link's advanced search. The browse
 * tree's counts (\`size=0\`) carry it too.
 */
const resultsSearch = (searches: URLSearchParams[]) =>
  searches
    .filter(
      (q) =>
        q.get('size') !== '0' && (q.get('query_filter') ?? '').includes(TABLE)
    )
    .at(-1);

const filterFor = (deleted?: boolean) => ({
  query: {
    bool: {
      must: [
        {
          bool: {
            must: [
              { term: { 'name.keyword': TABLE } },
              { term: { 'databaseSchema.displayName.keyword': SCHEMA } },
              ...(deleted === undefined ? [] : [{ term: { deleted } }]),
            ],
          },
        },
      ],
    },
  },
});

describe('Explore deleted flag', suiteTimeout(90_000), () => {
  test.each([
    { showDeleted: false, clause: undefined, sent: 'false' },
    { showDeleted: false, clause: true, sent: null },
    { showDeleted: false, clause: false, sent: null },
    { showDeleted: true, clause: undefined, sent: 'true' },
    { showDeleted: true, clause: true, sent: null },
    { showDeleted: true, clause: false, sent: null },
  ])(
    'showDeleted=$showDeleted with deleted=$clause in the filter sends deleted=$sent',
    async ({ showDeleted, clause, sent }) => {
      const explore = serveExplore();
      const params = new URLSearchParams({
        currentPage: '1',
        pageSize: '15',
        ...(showDeleted ? { showDeleted: 'true' } : {}),
        queryFilter: JSON.stringify(tree(clause)),
      });
      await openExplore(`/explore?${params}`);

      await expect
        .poll(
          () => {
            const search = resultsSearch(explore.searches);

            return search && [search.get('deleted'), queryFilterOf(search)];
          },
          { timeout: scaled(30_000) }
        )
        .toEqual([sent, filterFor(clause)]);
    }
  );

  const OWNER = 'pw_deleted_owner';
  const DOMAIN = 'pw_deleted_domain';
  const QUICK_FILTERS = [
    { label: 'Owners', field: 'ownerDisplayName', value: OWNER },
    { label: 'Domains', field: 'domains.displayName.keyword', value: DOMAIN },
  ];
  const menu = () => page.getByTestId('drop-down-menu');

  /** Types \`value\` into a quick filter and returns the suggestion request it sent. */
  const suggest = async (
    explore: Explore,
    label: string,
    field: string,
    value: string
  ) => {
    await userEvent.click(page.getByTestId(`search-dropdown-${label}`));
    await userEvent.fill(page.getByTestId('search-input'), value);

    const typed = () =>
      explore.aggregates.find(
        (q) => q.get('field') === field && q.get('value')?.includes(value)
      );

    // Opening the menu already lists every value; the typed search comes after.
    await expect.poll(() => typed()).toBeDefined();
    await expect.element(menu().getByTestId(value)).toBeVisible();

    return typed();
  };

  test('with Deleted off, quick filters suggest from live assets', async () => {
    const explore = serveExplore({ values: [OWNER, DOMAIN, 'table'] });
    await openExplore();

    for (const { label, field, value } of QUICK_FILTERS) {
      const request = await suggest(explore, label, field, value);

      expect(request?.get('deleted')).toBe('false');

      await userEvent.keyboard('{Escape}');

      await expect.element(menu()).not.toBeInTheDocument();
    }

    await userEvent.click(page.getByTestId('search-dropdown-Data Assets'));

    await expect.element(menu().getByTestId('table')).toBeVisible();

    const dataAssets = explore.aggregates
      .filter((q) => q.get('field')?.startsWith('entityType'))
      .map((q) => q.get('deleted'));

    expect(dataAssets).toContain('false');
    expect(dataAssets).not.toContain('true');
  });

  test('with Deleted on, quick filters suggest and search deleted assets', async () => {
    const explore = serveExplore({ values: [OWNER, DOMAIN, 'table'] });
    await openExplore();
    await userEvent.click(page.getByRole('button', { name: 'Tools' }));
    await userEvent.click(page.getByRole('menuitemradio', { name: 'Deleted' }));

    await expect
      .poll(() => explore.searches.at(-1)?.get('deleted'))
      .toBe('true');

    for (const { label, field, value } of QUICK_FILTERS) {
      const request = await suggest(explore, label, field, value);

      expect(request?.get('deleted')).toBe('true');

      const from = explore.searches.length;
      // Explore's quick filters apply on pick (immediateApply): no Update button.
      await userEvent.click(menu().getByTestId(value));

      await expect
        .poll(() =>
          explore.searches
            .slice(from)
            .some(
              (q) =>
                q.get('deleted') === 'true' &&
                (q.get('query_filter') ?? '').includes(
                  JSON.stringify({ term: { [field]: value } })
                )
            )
        )
        .toBe(true);

      await userEvent.keyboard('{Escape}');

      await expect.element(menu()).not.toBeInTheDocument();
    }

    await userEvent.click(page.getByTestId('search-dropdown-Data Assets'));

    await expect.element(menu().getByTestId('table')).toBeVisible();

    const dataAssets = explore.aggregates
      .filter((q) => q.get('field')?.startsWith('entityType'))
      .map((q) => q.get('deleted'));

    expect(dataAssets).toContain('true');
    expect(dataAssets).not.toContain('false');
  });
});
