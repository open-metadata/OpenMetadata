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
 * playwright/e2e/Features/ChangeSummaryBadge.spec.ts: a description's source,
 * from the entity's change summary, shows as a badge on the table's
 * description, on its columns' descriptions and in the Explore summary panel:
 * AI for Suggested, Automated, Propagated, and none for a manual edit. That a
 * PATCH with `changeSource` records that source is ChangeSummaryResourceIT's
 * job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ChangeSource } from '../../../generated/type/changeSummaryMap';
import { ChangeSummaryEntry } from '../../../rest/changeSummaryAPI';
import { openExplore, serveExplore } from '../advanced-search/queryBuilder';
import { entityConfig, EntityLike } from '../entity-matrix/entityMatrix';
import {
  openPanel,
  panel,
  PANEL_ENTITIES,
} from '../explore-right-panel/exploreRightPanel.contract';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { scaled, suiteTimeout } from '../timeouts';
import { openTable } from './feedTab';

const COLUMN = entityConfig('Table').make().columns?.[0].name ?? '';

const DESCRIPTION_TEXT = 'AI-generated entity description';

const BADGES: [ChangeSource, string][] = [
  [ChangeSource.Suggested, 'ai-suggested-badge'],
  [ChangeSource.Automated, 'automated-badge'],
  [ChangeSource.Propagated, 'propagated-badge'],
];
const ALL_BADGES = BADGES.map(([, badge]) => badge);

/** The change summary the server keeps for every table, by field. */
const serveChangeSummary = (summary: Record<string, ChangeSummaryEntry>) => {
  const reads: URL[] = [];
  worker.use(
    http.get('/api/v1/changeSummary/:type/:id', ({ request }) => {
      const url = new URL(request.url);
      reads.push(url);
      const prefix = url.searchParams.get('fieldPrefix');
      const entries = Object.entries(summary).filter(
        ([field]) => !prefix || field.startsWith(prefix)
      );

      return HttpResponse.json({
        changeSummary: Object.fromEntries(entries),
        totalEntries: entries.length,
      });
    })
  );

  return reads;
};

const entry = (changeSource: ChangeSource): ChangeSummaryEntry => ({
  changeSource,
  changedBy: 'admin',
  changedAt: Date.UTC(2026, 0, 1),
});

const description = () => page.getByTestId('asset-description-container');
const columnDescription = () =>
  page
    .getByRole('row')
    .filter({ has: page.getByText(COLUMN, { exact: true }) })
    .getByTestId('description');

describe('The description source badge', suiteTimeout(150_000), () => {
  test.each(BADGES)(
    'a %s description shows its badge on the table and on its column',
    async (source, badge) => {
      serveChangeSummary({
        description: entry(source),
        [`columns.${COLUMN}.description`]: entry(source),
      });
      await openTable();

      await expect
        .element(description().getByTestId(badge).first())
        .toBeVisible();
      await expect
        .element(columnDescription().getByTestId(badge))
        .toBeVisible();

      for (const other of ALL_BADGES.filter((b) => b !== badge)) {
        expect(description().getByTestId(other).elements()).toEqual([]);
      }
    }
  );

  test('the AI badge’s tooltip says the description was AI generated', async () => {
    serveChangeSummary({ description: entry(ChangeSource.Suggested) });
    await openTable({ description: DESCRIPTION_TEXT });
    const trigger = description()
      .getByRole('button')
      .filter({ has: page.getByTestId('ai-suggested-badge') });

    await expect.element(trigger).toBeVisible();

    // react-aria opens a tooltip on hover only once the page has had a
    // pointer press, so press on the description text first.
    await userEvent.click(description().getByText(DESCRIPTION_TEXT));
    await userEvent.hover(trigger);

    // The trigger names its tooltip once it is open.
    await expect
      .poll(
        () =>
          document.getElementById(
            trigger.element().getAttribute('aria-describedby') ?? ''
          )?.textContent
      )
      .toBe('AI-generated Description');
  });

  test('a manually written description shows no badge', async () => {
    serveChangeSummary({ description: entry(ChangeSource.Manual) });
    await openTable();

    await expect.element(description()).toBeVisible();

    await networkIdle();

    for (const badge of ALL_BADGES) {
      expect(description().getByTestId(badge).elements()).toEqual([]);
    }
  });

  test('the Explore summary panel shows the AI badge on the table’s description', async () => {
    const table = PANEL_ENTITIES.Table.make() as EntityLike;
    const reads = serveChangeSummary({
      description: entry(ChangeSource.Suggested),
    });
    // The badge names who accepted the description.
    worker.use(
      http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN_USER))
    );
    await openPanel(PANEL_ENTITIES.Table, undefined, {
      ...table,
      description: 'AI-generated entity description',
    });

    await expect
      .element(panel().getByTestId('ai-suggested-badge').first())
      .toBeVisible();

    expect(
      reads.some(
        (url) =>
          url.pathname === `/api/v1/changeSummary/table/${table.id}` &&
          url.searchParams.get('fieldPrefix') === 'description'
      )
    ).toBe(true);
  });

  test('the Explore summary panel of a column shows the AI badge from its table’s change summary', async () => {
    const tableId = '4f5a6b7c-0000-4000-8000-000000000101';
    const column = {
      id: '4f5a6b7c-0000-4000-8000-000000000102',
      name: 'user_id',
      displayName: 'user_id',
      fullyQualifiedName: 'pw_svc.pw_db.pw_schema.pw_table.user_id',
      entityType: 'tableColumn',
      description: 'AI-generated column description',
      table: { id: tableId, type: 'table' },
    };
    serveExplore({ corpus: { tableColumn: [column] } });
    const reads = serveChangeSummary({
      'columns.user_id.description': entry(ChangeSource.Suggested),
    });
    worker.use(
      http.get('/api/v1/columns/name/:fqn', () => HttpResponse.json(column)),
      http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN_USER))
    );
    await openExplore('/explore/columns?search=user_id');
    const card = page.getByTestId(
      `table-data-card_${column.fullyQualifiedName}`
    );

    await expect.element(card, { timeout: scaled(30_000) }).toBeVisible();

    await userEvent.click(card);

    await expect
      .element(panel().getByTestId('ai-suggested-badge').first())
      .toBeVisible();

    expect(
      reads.some(
        (url) =>
          url.pathname === `/api/v1/changeSummary/table/${tableId}` &&
          url.searchParams.get('fieldPrefix') === 'columns.user_id.description'
      )
    ).toBe(true);
  });
});
