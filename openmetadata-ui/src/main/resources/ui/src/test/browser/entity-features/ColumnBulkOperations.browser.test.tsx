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
 * Column Bulk Operations, ported from
 * playwright/e2e/Features/ColumnBulkOperations.spec.ts: stats, server-side
 * search and filters (and their URL state), selection and the edit drawer,
 * the bulk update the page sends and its completion over the websocket, STRUCT
 * children and cursor paging. Real page; only the network is mocked. That the
 * server applies a bulk update to every occurrence is ColumnBulkUpdateIT's.
 */
import { ToastProvider } from '@openmetadata/ui-core-components';
import { Socket } from 'socket.io-client';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { SOCKET_EVENTS } from '../../../constants/constants';
import { WebSocketContext } from '../../../context/WebSocketProvider/WebSocketProvider';
import { ColumnGridItem } from '../../../generated/api/data/columnGridResponse';
import '../entity-matrix/entityMatrix';
import { pushSocket } from '../fixtures/csvImport';
import { serveGlossary } from '../fixtures/glossary';
import { serveSearch } from '../fixtures/search';
import { worker } from '../msw';
import { currentUrl, renderApp, RenderAppOptions } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  ColumnGridServer,
  gate,
  gridColumn,
  serveColumnGrid,
  TABLES,
} from './columnGrid';

const SHARED = 'shared_col';
const STRUCT = 'address_struct';
const COLUMNS: ColumnGridItem[] = [
  gridColumn(SHARED, TABLES),
  gridColumn('other_col'),
  gridColumn(
    STRUCT,
    [TABLES[0]],
    [
      { name: 'street', dataType: 'VARCHAR' },
      { name: 'city', dataType: 'VARCHAR' },
    ]
  ),
];

const searchInput = () => page.getByPlaceholder('Search columns');
const row = (id: string) => page.getByCSS(`[data-row-id="${id}"]`);
const rowCheckbox = (id: string) =>
  row(id).getByCSS('[slot="selection"]').first();
const drawer = () => page.getByTestId('column-bulk-operations-form-drawer');
const displayNameInput = () =>
  drawer().getByTestId('display-name-input').getByCSS('input');
const pending = () => page.getByTestId('pending-changes-value');
const metadataChip = () => page.getByTestId('filter-chip-metadataStatus');

const open = async (
  url = '/column-bulk-operations',
  columns = COLUMNS,
  hold?: Parameters<typeof serveColumnGrid>[1],
  options?: RenderAppOptions
): Promise<ColumnGridServer> => {
  const server = serveColumnGrid(columns, hold);
  // The edit drawer's tag and glossary pickers load their options.
  serveSearch({ tag: [] });
  serveGlossary();
  await renderApp(url, undefined, options);

  await expect
    .element(page.getByTestId('column-grid-container'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
  await expect.poll(() => server.requests.length).toBeGreaterThan(0);

  return server;
};

const lastRequest = (server: ColumnGridServer) => server.requests.at(-1);

/** Types `term` and waits until the grid was asked for it and shows its rows. */
const search = async (server: ColumnGridServer, term: string) => {
  await userEvent.fill(searchInput(), term);

  await expect
    .poll(() => lastRequest(server)?.get('columnNamePattern'))
    .toBe(term);
  await expect
    .element(page.getByTestId('column-grid-loader'))
    .not.toBeInTheDocument();
};

const select = async (id: string) => {
  await expect.element(rowCheckbox(id)).toBeVisible();

  await userEvent.click(rowCheckbox(id));
};

const openDrawer = async () => {
  await expect.element(page.getByTestId('edit-button')).toBeEnabled();

  await userEvent.click(page.getByTestId('edit-button'));

  await expect.element(drawer()).toBeVisible();
};

const closeDrawer = async () => {
  await userEvent.keyboard('{Escape}');

  await expect.element(drawer()).not.toBeInTheDocument();
};

/** Picks `option` in the metadata status filter and applies it. */
const toggleMetadataStatus = async (option: string) => {
  await userEvent.click(
    page.getByTestId('search-dropdown-Has / Missing Metadata')
  );
  await userEvent.click(page.getByTestId(option));
  await userEvent.click(page.getByTestId('update-btn'));
};

describe('Column Bulk Operations', suiteTimeout(150_000), () => {
  describe('page load and stats', () => {
    test('loads the stats cards and the grid', async () => {
      const server = await open();

      await expect
        .element(page.getByTestId('total-unique-columns-value'))
        .toHaveTextContent('3');
      await expect
        .element(page.getByTestId('total-occurrences-value'))
        .toHaveTextContent('4');
      await expect
        .element(page.getByTestId('pending-changes-card'))
        .toBeVisible();
      await expect
        .element(page.getByTestId('table-view-container'))
        .toBeVisible();
      await expect
        .element(page.getByTestId(`column-row-${SHARED}`))
        .toBeVisible();
      expect(server.requests[0].get('cursor')).toBeNull();
    });

    test('a search with no match shows the no-results state', async () => {
      const server = await open();
      await search(server, 'zzz_nonexistent_column');

      await expect.element(page.getByText('No matching results')).toBeVisible();
      expect(page.getByCSS('tbody tr').elements()).toHaveLength(0);
    });
  });

  describe('filters and search', () => {
    test('the metadata status filter sends metadataStatus and shows its chip', async () => {
      const server = await open();
      await toggleMetadataStatus('MISSING');

      await expect
        .poll(() => lastRequest(server)?.get('metadataStatus'))
        .toBe('MISSING');
      await expect
        .element(metadataChip())
        .toHaveTextContent(/Has \/ Missing Metadata.*Missing/i);
      expect(currentUrl()).toContain('metadataStatus=MISSING');
    });

    test('the asset type filter sends entityTypes', async () => {
      const server = await open();
      await userEvent.click(page.getByRole('button', { name: 'Asset Type' }));
      await userEvent.click(
        page.getByRole('menuitemcheckbox', { name: 'Table' })
      );
      await userEvent.click(page.getByTestId('update-btn'));

      await expect
        .poll(() => lastRequest(server)?.get('entityTypes'))
        .toBe('table');
    });

    test('restores the metadata status filter from the URL', async () => {
      const server = await open(
        '/column-bulk-operations?metadataStatus=INCONSISTENT'
      );

      await expect
        .element(page.getByTestId('column-grid-container'))
        .toBeVisible();
      await expect
        .element(metadataChip())
        .toHaveTextContent(/Has \/ Missing Metadata.*Inconsistent/i);
      expect(
        server.requests.every((q) => q.get('metadataStatus') === 'INCONSISTENT')
      ).toBe(true);
    });

    test('a search asks the server with columnNamePattern', async () => {
      const server = await open();
      await search(server, 'shared');

      await expect
        .element(page.getByTestId(`column-row-${SHARED}`))
        .toBeVisible();
      await expect
        .element(page.getByTestId('column-row-other_col'))
        .not.toBeInTheDocument();
    });

    test('keeps the stats while a search is loading', async () => {
      const held = gate();
      const server = await open(undefined, undefined, (q) =>
        q.has('columnNamePattern') ? held.closed : undefined
      );

      await expect
        .element(page.getByTestId('total-unique-columns-value'))
        .toHaveTextContent('3');

      await userEvent.fill(searchInput(), 'address_zz');

      await expect
        .poll(() => lastRequest(server)?.get('columnNamePattern'))
        .toBe('address_zz');
      await expect
        .element(page.getByTestId('column-grid-loader'))
        .toBeVisible();
      await expect
        .element(page.getByTestId('total-unique-columns-value'))
        .toHaveTextContent('3');
      await expect
        .element(page.getByTestId('total-occurrences-value'))
        .toHaveTextContent('4');

      held.open();

      await expect
        .element(page.getByTestId('total-unique-columns-value'))
        .toHaveTextContent('0');
    });

    test('clearing a filter drops its chip and its URL param', async () => {
      const server = await open(
        '/column-bulk-operations?metadataStatus=MISSING'
      );

      await expect.element(metadataChip()).toHaveTextContent(/Missing/i);

      const from = server.requests.length;
      await toggleMetadataStatus('MISSING');

      await expect.element(metadataChip()).not.toBeInTheDocument();
      await expect
        .poll(() => server.requests.slice(from).length)
        .toBeGreaterThan(0);
      expect(lastRequest(server)?.get('metadataStatus')).toBeNull();
      expect(currentUrl()).not.toContain('metadataStatus');
    });

    test('keeps the latest search when an earlier one answers last', async () => {
      const stale = gate();
      const server = await open(
        undefined,
        [...COLUMNS, gridColumn('stale_col'), gridColumn('fresh_col')],
        (q) =>
          q.get('columnNamePattern') === 'stale' ? stale.closed : undefined
      );

      await userEvent.fill(searchInput(), 'stale');

      await expect
        .poll(() => lastRequest(server)?.get('columnNamePattern'))
        .toBe('stale');

      await search(server, 'fresh');

      await expect
        .element(page.getByTestId('column-row-fresh_col'))
        .toBeVisible();

      // Wait for MSW to deliver the stale reply; the next browser command then
      // runs after the page has handled it. The loader never comes back for a
      // superseded request, so it cannot tell us the reply has landed.
      const delivered = new Promise<void>((resolve) => {
        const onMocked = ({ request }: { request: Request }) => {
          if (
            new URL(request.url).searchParams.get('columnNamePattern') ===
            'stale'
          ) {
            worker.events.removeListener('response:mocked', onMocked);
            resolve();
          }
        };
        worker.events.on('response:mocked', onMocked);
      });
      stale.open();
      await delivered;
      await userEvent.click(searchInput());

      await expect
        .element(page.getByTestId('column-row-fresh_col'))
        .toBeVisible();
      await expect
        .element(page.getByTestId('column-row-stale_col'))
        .not.toBeInTheDocument();
    });

    test('shows the Service chip from the URL', async () => {
      const server = await open(
        '/column-bulk-operations?service.displayName.keyword=sample_data'
      );
      const chip = page.getByTestId('filter-chip-service.displayName.keyword');

      await expect.element(chip).toHaveTextContent(/Service.*sample_data/);
      expect(lastRequest(server)?.get('serviceName')).toBe('sample_data');
    });
  });

  describe('selection and the edit drawer', () => {
    test('the edit button is disabled with nothing selected', async () => {
      await open();

      await expect
        .element(page.getByTestId('edit-button-disabled'))
        .toBeVisible();
    });

    test('editing the selection counts it as pending', async () => {
      await open();
      await select(SHARED);
      await openDrawer();
      await userEvent.fill(displayNameInput(), 'Pending name');
      await userEvent.tab();

      await expect.element(pending()).toHaveTextContent(/^2\/2$/);
    });

    test('a grouped column counts its occurrences, not the group row', async () => {
      await open();

      await expect
        .element(row(SHARED).getByTestId('column-name-cell'))
        .toHaveTextContent('(2)');

      await select(SHARED);
      await openDrawer();

      await expect
        .element(drawer().getByTestId('form-heading'))
        .toHaveTextContent('02');
      await expect
        .element(drawer().getByTestId('column-name-input').getByCSS('input'))
        .toHaveValue('2 columns selected');
    });

    test('submitting shows the pending progress until the job reports', async () => {
      const server = await open();
      await select(SHARED);
      await openDrawer();
      await userEvent.fill(displayNameInput(), 'Progress name');
      await userEvent.click(drawer().getByRole('button', { name: 'Update' }));

      await expect.element(drawer()).not.toBeInTheDocument();
      await expect
        .element(page.getByTestId('pending-changes-progress-spinner'))
        .toBeVisible();
      await expect.element(pending()).toHaveTextContent(/^\d+\/\d+$/);
      expect(server.updates).toHaveLength(1);
    });

    test('the drawer shows every field and closes on Escape', async () => {
      await open();
      await select(SHARED);
      await openDrawer();

      await expect
        .element(drawer().getByTestId('form-heading'))
        .toHaveTextContent(/Edit/);

      for (const field of [
        'display-name-input',
        'description-field',
        'tags-field',
        'glossary-terms-field',
      ]) {
        await expect.element(drawer().getByTestId(field)).toBeVisible();
      }

      await closeDrawer();
    });

    test('selecting every column shows how many are selected', async () => {
      await open();
      await userEvent.click(page.getByCSS('thead [slot="selection"]'));
      await openDrawer();

      const input = drawer().getByTestId('column-name-input').getByCSS('input');

      await expect.element(input).toBeVisible();
      await expect
        .poll(() => (input.element() as HTMLInputElement).value)
        .toMatch(/^\d+ columns selected$/);

      await closeDrawer();
    });

    test('cancelling the selection disables the edit button again', async () => {
      await open();
      await select(SHARED);

      await expect.element(page.getByTestId('edit-button')).toBeEnabled();

      await userEvent.click(page.getByTestId('cancel-selection-button'));

      await expect
        .element(page.getByTestId('edit-button-disabled'))
        .toBeVisible();
    });

    test('closing the drawer without saving discards the edit', async () => {
      const server = await open();
      await select(SHARED);
      await openDrawer();
      await userEvent.fill(displayNameInput(), 'Temporary Display Name');

      await expect
        .element(displayNameInput())
        .toHaveValue('Temporary Display Name');

      await userEvent.click(page.getByTestId('cancel-btn'));

      await expect.element(drawer()).not.toBeInTheDocument();

      await openDrawer();

      await expect
        .element(displayNameInput())
        .not.toHaveValue('Temporary Display Name');
      expect(server.updates).toEqual([]);

      await closeDrawer();
    });

    test('clicking a column name opens the drawer for it', async () => {
      await open();
      await userEvent.click(row('other_col').getByTestId('column-name-cell'));

      await expect.element(drawer()).toBeVisible();
      await expect
        .element(drawer().getByTestId('column-name-input').getByCSS('input'))
        .toHaveValue('other_col');

      await closeDrawer();
    });

    test('the description editor keeps spaces', async () => {
      await open();
      await select(SHARED);
      await openDrawer();
      const editor = drawer()
        .getByCSS('.om-block-editor[contenteditable="true"]')
        .first();
      await userEvent.click(editor);
      await userEvent.fill(editor, 'Testing for whitespace');

      await expect.element(editor).toHaveTextContent('Testing for whitespace');

      await closeDrawer();
    });
  });

  describe('bulk update', () => {
    test('sends the display name for every occurrence of the column', async () => {
      const server = await open();
      await select(SHARED);
      await openDrawer();
      await userEvent.fill(displayNameInput(), 'Shared Display Name');
      await userEvent.click(drawer().getByRole('button', { name: 'Update' }));

      await expect.poll(() => server.updates).toHaveLength(1);
      expect(server.updates[0].columnUpdates).toEqual(
        TABLES.map((table) => ({
          columnFQN: `${table}.${SHARED}`,
          entityType: 'table',
          displayName: 'Shared Display Name',
        }))
      );
    });

    test('shows a success toast and reloads the grid when the job completes', async () => {
      const socket = pushSocket();
      const server = await open(undefined, undefined, undefined, {
        wrap: (app) => (
          <WebSocketContext.Provider
            value={{ socket: socket as unknown as Socket }}>
            <ToastProvider />
            {app}
          </WebSocketContext.Provider>
        ),
      });
      await select(SHARED);
      await openDrawer();
      await userEvent.fill(displayNameInput(), 'Toast name');
      await userEvent.click(drawer().getByRole('button', { name: 'Update' }));

      await expect.poll(() => server.updates).toHaveLength(1);
      await expect
        .element(page.getByTestId('pending-changes-progress-spinner'))
        .toBeVisible();

      const reads = server.requests.length;
      socket.emit(
        SOCKET_EVENTS.BULK_ASSETS_CHANNEL,
        JSON.stringify({
          jobId: 'bulk-job-1',
          status: 'COMPLETED',
          result: { numberOfRowsProcessed: 2, numberOfRowsPassed: 2 },
        })
      );

      await expect
        .element(page.getByText(/bulk update (initiated|completed)/i))
        .toBeVisible();
      await expect
        .element(page.getByTestId('pending-changes-progress-spinner'))
        .not.toBeInTheDocument();
      expect(server.requests.length).toBeGreaterThan(reads);
    });
  });

  describe('STRUCT columns', () => {
    const child = `${STRUCT}-struct-street`;

    const expandStruct = async () => {
      const before = page.getByCSS('tbody tr').elements().length;
      await userEvent.click(
        page.getByTestId(`column-row-${STRUCT}`).getByRole('button').first()
      );

      await expect
        .poll(() => page.getByCSS('tbody tr').elements().length)
        .toBeGreaterThan(before);
    };

    test('expanding a STRUCT column shows its fields', async () => {
      await open();
      await expandStruct();

      await expect.element(row(child)).toBeVisible();
      await expect.element(row(`${STRUCT}-struct-city`)).toBeVisible();
    });

    test('a nested field can be selected and opens the drawer', async () => {
      await open();
      await expandStruct();
      await select(child);
      await openDrawer();

      await expect
        .element(drawer().getByTestId('display-name-input'))
        .toBeVisible();

      await closeDrawer();
    });
  });

  describe('pagination', () => {
    test('Next asks for the next cursor and Previous comes back', async () => {
      const many = Array.from({ length: 30 }, (_, i) =>
        gridColumn(`col_${String(i).padStart(2, '0')}`)
      );
      const server = await open(undefined, many);

      await expect.element(page.getByTestId('column-row-col_00')).toBeVisible();

      await userEvent.click(page.getByRole('button', { name: 'Next' }));

      await expect.element(page.getByTestId('column-row-col_29')).toBeVisible();
      expect(lastRequest(server)?.get('cursor')).toBe(
        server.requests[0].get('size')
      );

      const previous = page.getByRole('button', { name: 'Previous' });

      await expect.element(previous).toBeEnabled();

      await userEvent.click(previous);

      await expect.element(page.getByTestId('column-row-col_00')).toBeVisible();
    });
  });
});
