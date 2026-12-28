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
 * The Explore summary panel's title section, display name edit, and the panel
 * for a column hit (the per-type panels and their tabs are in
 * explore-right-panel/). Ported from
 * playwright/e2e/Features/EntitySummaryPanel.spec.ts.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  openPanel,
  panel,
  PanelConfig,
  PANEL_ENTITIES,
  section,
} from '../explore-right-panel/exploreRightPanel.contract';
import { ALL_COLUMNS, makeTable, TABLE_FQN } from '../fixtures/table';
import { worker } from '../msw';
import { suiteTimeout } from '../timeouts';

const TABLE = PANEL_ENTITIES.Table;
const NEW_NAME = 'PW Renamed Orders';

const TABLE_REF = makeTable();

// A column hit: the panel reads the column through GET /columns/name/{fqn}
// and the parent table's permissions.
const COLUMN: PanelConfig = {
  entityType: 'tableColumn',
  tab: 'columns',
  endpoint: 'columns',
  make: () => ({
    ...ALL_COLUMNS[0],
    id: '9d4e5f60-0000-4000-8000-0000000000c1',
    table: {
      id: TABLE_REF.id,
      type: 'table',
      name: TABLE_REF.name,
      fullyQualifiedName: TABLE_FQN,
    },
  }),
  tabs: [],
};

const openNameModal = async () => {
  await userEvent.click(panel().getByTestId('edit-displayName-button'));
  const modal = page.getByTestId('entity-name-modal');

  await expect.element(modal).toBeVisible();

  return modal;
};

describe('Entity summary panel', suiteTimeout(150_000), () => {
  test('the title section links to the entity page', async () => {
    await openPanel(TABLE);

    await expect.element(section('title-section')).toBeVisible();
    await expect
      .element(panel().getByTestId('entity-link').first())
      .toHaveAttribute('href', `/table/${TABLE_FQN}`);
  });

  test("a column hit opens the panel with its link and overview, read through the column API and its table's permissions", async () => {
    const sent: string[] = [];
    const record = ({ request }: { request: Request }) => {
      const { pathname, searchParams } = new URL(request.url);
      if (
        pathname.startsWith('/api/v1/columns/name/') ||
        pathname.startsWith('/api/v1/permissions/table')
      ) {
        sent.push(`${pathname}?${searchParams.get('entityType') ?? ''}`);
      }
    };
    worker.events.on('request:start', record);

    try {
      await openPanel(COLUMN);

      await expect
        .element(panel().getByTestId('entity-link').first())
        .toHaveTextContent(ALL_COLUMNS[0].name);

      for (const name of ['description-section', 'tags-section']) {
        await expect.element(section(name)).toBeVisible();
      }

      await expect
        .poll(() => [...new Set(sent)].sort())
        .toEqual(
          [
            `/api/v1/columns/name/${encodeURIComponent(
              ALL_COLUMNS[0].fullyQualifiedName ?? ''
            )}?table`,
            `/api/v1/permissions/table/${TABLE_REF.id}?`,
          ].sort()
        );
    } finally {
      worker.events.removeListener('request:start', record);
    }
  });

  test('edits the display name from the panel', async () => {
    const { server } = await openPanel(TABLE);
    const modal = await openNameModal();

    await userEvent.fill(modal.getByCSS('#displayName'), NEW_NAME);
    await userEvent.click(modal.getByTestId('save-button'));

    await expect.element(modal).not.toBeInTheDocument();
    await expect
      .element(panel().getByTestId('entity-link').first())
      .toHaveTextContent(NEW_NAME);
    expect(server.patches).toEqual([
      [{ op: 'add', path: '/displayName', value: NEW_NAME }],
    ]);
  });

  test('cancelling the display name modal sends nothing', async () => {
    const { server } = await openPanel(TABLE);
    const modal = await openNameModal();

    await userEvent.fill(modal.getByCSS('#displayName'), NEW_NAME);
    await userEvent.click(modal.getByRole('button', { name: 'Cancel' }));

    await expect.element(modal).not.toBeInTheDocument();
    expect(server.patches).toEqual([]);
    await expect
      .element(panel().getByTestId('entity-link').first())
      .toHaveTextContent(TABLE.make().name);
  });
});
