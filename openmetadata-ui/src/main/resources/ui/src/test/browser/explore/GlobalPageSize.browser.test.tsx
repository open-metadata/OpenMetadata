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
 * playwright/e2e/Features/GlobalPageSize.spec.ts: a page size picked on one
 * list is the user's page size everywhere. Picked on a table's columns, Explore
 * searches with it; changed on Explore, the Users list asks for it.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { User } from '../../../generated/entity/teams/user';
import { serveExplore } from '../advanced-search/queryBuilder';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import { many, named } from '../fixtures/entities';
import { isListPage, serveList } from '../fixtures/paging';
import { ADMIN } from '../fixtures/personas';
import { ALL_COLUMNS, serveColumns, TABLE_FQN } from '../fixtures/table';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { scaled, suiteTimeout } from '../timeouts';

const USERS: User[] = many(60, (i) => ({
  ...named('user', i),
  email: `pw_user_${i}@example.com`,
  isAdmin: false,
  isBot: false,
}));

/** The size of the last results search (`size=0` ones only count). */
const resultsSize = (searches: URLSearchParams[]) =>
  searches
    .filter((params) => params.get('size') !== '0')
    .at(-1)
    ?.get('size');

/** In-app navigation, as a sidebar link does it. */
const goTo = (url: string) => {
  globalThis.history.pushState(null, '', url);
  globalThis.dispatchEvent(new PopStateEvent('popstate'));
};

/** A table with 120 columns, so its schema pages and offers page sizes. */
const mountTable = () => {
  const columns: URLSearchParams[] = [];
  const table = entityConfig('Table');
  const opened = mountEntityPage(
    {
      ...table,
      serveExtras: (server) => {
        table.serveExtras(server);
        serveColumns('tables', ALL_COLUMNS);
        worker.use(
          http.get(
            `/api/v1/tables/name/${TABLE_FQN}/columns`,
            ({ request }) => {
              columns.push(new URL(request.url).searchParams);
            }
          )
        );
      },
    },
    ADMIN
  );

  return { columns, opened };
};

describe('Global page size', suiteTimeout(150_000), () => {
  test('a page size picked on one list carries to Explore and the Users list', async () => {
    const users = serveList('/api/v1/users', USERS, isListPage);
    worker.use(
      http.get('/api/v1/users/name/:fqn', ({ params }) =>
        HttpResponse.json(
          USERS.find((u) => u.fullyQualifiedName === params.fqn)
        )
      )
    );
    const { columns, opened } = mountTable();
    await opened;
    const dropdown = page.getByTestId('page-size-selection-dropdown');

    await expect.element(dropdown).toHaveTextContent('15 / Page');

    await userEvent.click(dropdown);
    await userEvent.click(page.getByRole('menuitem', { name: '25 / Page' }));

    await expect.poll(() => columns.at(-1)?.get('limit')).toBe('25');
    await expect.element(dropdown).toHaveTextContent('25 / Page');

    await networkIdle();
    // Served after the table page, whose pickers answer searches too.
    const explore = serveExplore({
      corpus: {
        dataAsset: ALL_COLUMNS.slice(0, 60).map((column, i) => ({
          ...named('table', i + 1),
          name: column.name,
          entityType: 'table',
        })),
      },
      counts: { table: 60 },
      // /explore searches every data asset.
    });
    goTo('/explore');
    const records = page.getByRole('button', { name: 'Records' });

    await expect
      .element(records, { timeout: scaled(60_000) })
      .toHaveTextContent('25');
    await expect.poll(() => resultsSize(explore.searches)).toBe('25');

    await userEvent.click(records);
    await userEvent.click(page.getByTestId('rows-per-page-option-50'));

    await expect.element(records).toHaveTextContent('50');
    await expect.poll(() => resultsSize(explore.searches)).toBe('50');

    await networkIdle();
    goTo('/settings/members/users');

    await expect
      .element(page.getByText('50 / page', { exact: false }), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    await expect.poll(() => users.at(-1)?.searchParams.get('limit')).toBe('50');
  });
});
