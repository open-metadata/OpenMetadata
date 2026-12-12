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
 * Version page behaviour from playwright/e2e/VersionPages/EntityVersionPages.spec.ts
 * that is not about one change: an old table version shows that version's
 * columns, and leaving the version view lands on the entity page without a
 * tab. Real pages; only the network is mocked.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DataType, Table } from '../../../generated/entity/data/table';
import {
  entityConfig,
  EntityLike,
  header,
  mountEntityPage,
  PageConfig,
} from '../entity-matrix/entityMatrix';
import { serviceConfigOf } from '../entity-matrix/serviceEntity.contract';
import { UNTOUCHED } from '../fixtures/dataAssets';
import { ADMIN } from '../fixtures/personas';
import { makeColumn, makeTable } from '../fixtures/table';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { suiteTimeout } from '../timeouts';

type Versioned = EntityLike & { version?: number };

const pathname = () => currentUrl().split('?')[0];

/** `GET /<endpoint>/{id}/versions` (newest first) and `/versions/{v}`. */
const serveVersions = (endpoint: string, versions: Versioned[]) => {
  const requested: string[] = [];
  worker.use(
    http.get(`/api/v1/${endpoint}/:id/versions`, () =>
      HttpResponse.json({
        entityType: endpoint,
        versions: [...versions].reverse().map((v) => JSON.stringify(v)),
      })
    ),
    http.get(`/api/v1/${endpoint}/:id/versions/:version`, ({ params }) => {
      requested.push(String(params.version));

      return HttpResponse.json(
        versions.find((v) => String(v.version) === String(params.version))
      );
    }),
    http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN_USER))
  );

  return requested;
};

const ORIGINAL_DESCRIPTION = 'Order amount as first ingested';
const UPDATED_DESCRIPTION =
  'Updated description to verify historical version view';
const ORIGINAL_TYPE = 'decimal(9,1)';
const UPDATED_TYPE = 'decimal(15,3)';

const amount = (description: string, dataTypeDisplay: string) =>
  makeColumn(1, {
    dataType: DataType.Decimal,
    dataTypeDisplay,
    description,
  });

const V1: Table = makeTable({
  ...UNTOUCHED,
  version: 0.1,
  updatedBy: ADMIN_USER.name,
  columns: [amount(ORIGINAL_DESCRIPTION, ORIGINAL_TYPE), makeColumn(2)],
});
// The PATCH the spec sends: column 0's description, dataTypeDisplay,
// precision and scale.
const V2: Table = {
  ...V1,
  version: 0.2,
  columns: [amount(UPDATED_DESCRIPTION, UPDATED_TYPE), makeColumn(2)],
  changeDescription: {
    fieldsAdded: [],
    fieldsUpdated: [
      {
        name: `columns.${V1.columns[0].name}.description`,
        oldValue: ORIGINAL_DESCRIPTION,
        newValue: UPDATED_DESCRIPTION,
      },
      {
        name: `columns.${V1.columns[0].name}.dataTypeDisplay`,
        oldValue: ORIGINAL_TYPE,
        newValue: UPDATED_TYPE,
      },
    ],
    fieldsDeleted: [],
    previousVersion: 0.1,
  },
};

describe('Entity version page', suiteTimeout(150_000), () => {
  test('Table: an old version shows that version’s column description and data type', async () => {
    await mountEntityPage({ ...entityConfig('Table'), make: () => V2 }, ADMIN);
    const requested = serveVersions('tables', [V1, V2]);

    await userEvent.click(page.getByTestId('version-button'));
    await userEvent.click(page.getByTestId('version-selector-v0.1'));

    const row = page.getByCSS(`[data-row-key$="${V1.columns[0].name}"]`);
    const description = row
      .getByTestId('column-description-cell')
      .getByTestId('viewer-container');

    await expect.element(description).toHaveTextContent(ORIGINAL_DESCRIPTION);
    await expect
      .element(description)
      .not.toHaveTextContent(UPDATED_DESCRIPTION);
    await expect.element(row).toHaveTextContent(ORIGINAL_TYPE);
    await expect.element(row).not.toHaveTextContent(UPDATED_TYPE);
    expect(requested).toContain('0.1');
  });

  const closing: [string, PageConfig][] = [
    ['Table', entityConfig('Table')],
    ['Database', serviceConfigOf('Database')],
    ['DatabaseSchema', serviceConfigOf('DatabaseSchema')],
  ];

  test.each(closing)(
    '%s: closing the version view lands on the entity page without a tab',
    async (_, config) => {
      const current = { ...config.make(), version: 0.1 };
      await mountEntityPage({ ...config, make: () => current }, ADMIN);
      const requested = serveVersions(config.endpoint, [current]);
      const entityPath = pathname();

      await userEvent.click(page.getByTestId('version-button'));

      await expect.poll(() => requested).toContain('0.1');

      await userEvent.click(page.getByTestId('version-button'));

      await expect.element(header()).toBeVisible();
      await expect.poll(pathname).toBe(entityPath);
    }
  );
});
