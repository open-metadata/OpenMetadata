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
 * The table page's Aliases widget, from playwright/e2e/Pages/TableAliases.spec.ts:
 * each alias shows its trailing name with the full FQN as the cell's title,
 * nothing in it can be edited (ingestion overwrites aliases on every run), and
 * a table without aliases has no widget.
 */
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { DetailPageWidgetKeys } from '../../../enums/CustomizeDetailPage.enum';
import { Table } from '../../../generated/entity/data/table';
import { ADMIN } from '../fixtures/personas';
import { scaled, suiteTimeout } from '../timeouts';
import { entityConfig, EntityLike, mountEntityPage } from './entityMatrix';

// Shaped like the FQNs the MSSQL synonym sweep writes to Table.aliases.
const ALIAS_NAMES = ['legacy_customers', 'legacy_orders'];
const ALIASES = ALIAS_NAMES.map((name) => `mssql_synonym_svc.dbo.${name}`);

const TABLE_CONFIG = entityConfig('Table');

const widget = () => page.getByTestId('table-aliases-table');
// The page's grid gives each widget it lays out a test id of its key; an
// empty Aliases widget filters itself out of that layout.
const aliasesCard = () => page.getByTestId(DetailPageWidgetKeys.TABLE_ALIASES);
const tagsCard = () => page.getByTestId(DetailPageWidgetKeys.TAGS);

describe('Table aliases widget', suiteTimeout(90_000), () => {
  test(
    'shows each alias by its trailing name, titled with its FQN, with nothing to edit',
    async () => {
      await mountEntityPage(
        {
          ...TABLE_CONFIG,
          make: () =>
            ({
              ...(TABLE_CONFIG.make() as Table),
              aliases: ALIASES,
            } as EntityLike),
        },
        ADMIN
      );

      await expect.element(aliasesCard()).toBeVisible();
      await expect.element(widget()).toBeVisible();

      for (const [index, name] of ALIAS_NAMES.entries()) {
        const cell = widget().getByText(name, { exact: true });

        await expect.element(cell).toBeVisible();
        await expect.element(cell).toHaveAttribute('title', ALIASES[index]);
      }

      await expect
        .element(widget().getByText(ALIASES[0]))
        .not.toBeInTheDocument();
      expect(widget().getByRole('button').elements()).toEqual([]);
    },
    scaled(90_000)
  );

  test(
    'is not shown for a table without aliases',
    async () => {
      await mountEntityPage(TABLE_CONFIG, ADMIN);

      // Its neighbours render, so the layout the widget left has settled.
      await expect.element(tagsCard()).toBeVisible();
      await expect.element(aliasesCard()).not.toBeInTheDocument();
    },
    scaled(90_000)
  );
});
