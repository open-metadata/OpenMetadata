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
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Table } from '../../../generated/entity/data/table';
import {
  entityConfig,
  mountEntityPage,
} from '../../../test/browser/entity-matrix/entityMatrix';
import { UNTOUCHED } from '../../../test/browser/fixtures/dataAssets';
import { ADMIN } from '../../../test/browser/fixtures/personas';
import { makeTable } from '../../../test/browser/fixtures/table';
import { person } from '../../../test/browser/fixtures/users';
import { worker } from '../../../test/browser/msw';
import { currentUrl } from '../../../test/browser/renderWithApp';
import { suiteTimeout } from '../../../test/browser/timeouts';

const USER = person(1);
const BOT = person(2, {
  name: 'pwimpbot',
  fullyQualifiedName: 'pwimpbot',
  displayName: 'Impersonating Bot pwimpbot',
  email: 'pwimpbot@example.com',
  isBot: true,
});

const CREATED: Table = makeTable({
  ...UNTOUCHED,
  version: 0.1,
  updatedBy: 'admin',
}) as Table;
// What the server records for a PATCH a bot sends with X-Impersonate-User:
// the user as the author and the bot as `impersonatedBy`.
const IMPERSONATED: Table = {
  ...CREATED,
  version: 0.2,
  description: 'Written by the bot on behalf of the user',
  updatedBy: USER.name,
  impersonatedBy: BOT.name,
  changeDescription: {
    fieldsAdded: [
      {
        name: 'description',
        newValue: 'Written by the bot on behalf of the user',
      },
    ],
    fieldsUpdated: [],
    fieldsDeleted: [],
    previousVersion: 0.1,
  },
};

/** The table's version history and the users it names. */
const serveHistory = () => {
  const versionLists: string[] = [];
  const people = [USER, BOT];
  worker.use(
    http.get('/api/v1/tables/:id/versions', ({ params }) => {
      versionLists.push(String(params.id));

      return HttpResponse.json({
        entityType: 'table',
        versions: [IMPERSONATED, CREATED].map((v) => JSON.stringify(v)),
      });
    }),
    http.get('/api/v1/tables/:id/versions/:version', ({ params }) =>
      HttpResponse.json(params.version === '0.1' ? CREATED : IMPERSONATED)
    ),
    http.get('/api/v1/users/name/:name', ({ params }) => {
      const found = people.find((p) => p.name === params.name);

      return found
        ? HttpResponse.json(found)
        : HttpResponse.json(
            {
              code: 404,
              message: `user instance for ${params.name} not found`,
            },
            { status: 404 }
          );
    })
  );

  return versionLists;
};

describe('Version history › impersonated change', suiteTimeout(150_000), () => {
  test('names the bot that made the change for its author', async () => {
    const versionLists = serveHistory();
    await mountEntityPage(
      { ...entityConfig('Table'), make: () => IMPERSONATED },
      ADMIN
    );

    await userEvent.click(page.getByTestId('version-button'));

    await expect
      .element(
        page
          .getByTestId('version-entry-v0.2')
          .getByTestId('version-impersonated-by')
      )
      .toHaveTextContent(BOT.displayName ?? '');

    const created = page.getByTestId('version-entry-v0.1');

    await expect.element(created).toBeVisible();
    await expect
      .element(created.getByTestId('version-impersonated-by'))
      .not.toBeInTheDocument();
    expect(versionLists).toContain(IMPERSONATED.id);
    expect(currentUrl()).toContain('/versions/0.2');
  });
});
