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
import { afterEach, describe, expect, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ROUTES } from '../../../constants/constants';
import { User } from '../../../generated/entity/teams/user';
import { AuditLogEntry } from '../../../types/auditLogs.interface';
import { recordDownloads } from '../data-contracts/dataContract';
import { many } from '../fixtures/entities';
import { ADMIN, DATA_CONSUMER, servePersona } from '../fixtures/personas';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import {
  auditEntry,
  serveAuditLogExport,
  serveAuditLogs,
  serveUserSearch,
} from './auditLogs';

closeToastsAfterEach();

const ALICE: User = {
  ...ADMIN_USER,
  id: 'a11ce000-0000-4000-8000-000000000001',
  name: 'alice',
  fullyQualifiedName: 'alice',
  displayName: 'Alice',
  email: 'alice@open-metadata.org',
  isAdmin: false,
};

/** Forty rows over the last forty minutes: tables by admin, glossaries by alice. */
const ENTRIES = many(40, (i) =>
  i % 2
    ? auditEntry(i)
    : auditEntry(i, {
        userName: 'alice',
        entityType: 'glossary',
        entityFQN: `Glossary_${String(i).padStart(2, '0')}`,
      })
);

const list = () => page.getByTestId('audit-log-list');
const rows = () => page.getByTestId('audit-log-list-item');
const menu = () => page.getByTestId('drop-down-menu');
const chip = (category: string) => page.getByTestId(`filter-chip-${category}`);
const clearAll = () => page.getByTestId('clear-filters');
const search = () => page.getByTestId('audit-log-search');
const exportModal = () => page.getByTestId('export-audit-logs-modal');

/** The users the rows' avatars look up by name. */
const serveActors = (users: User[]) =>
  worker.use(
    http.get('/api/v1/users/name/:name', ({ params }) => {
      const user = users.find(({ name }) => name === params.name);

      return user
        ? HttpResponse.json(user)
        : HttpResponse.json(
            {
              code: 404,
              message: `user instance for ${params.name} not found`,
            },
            { status: 404 }
          );
    })
  );

const openAuditLogs = async (entries: AuditLogEntry[] = ENTRIES) => {
  servePersona(ADMIN);
  serveActors([ADMIN_USER, ALICE]);
  const requests = serveAuditLogs(entries);
  await renderWithToasts(ROUTES.AUDIT_LOGS);

  await expect.element(list(), { timeout: scaled(90_000) }).toBeVisible();
  await expect.poll(() => requests.length).toBe(1);

  return requests;
};

/** Waits for the list request a filter change sends, and returns it. */
const nextRequest = async (requests: URLSearchParams[], sent: number) => {
  await expect.poll(() => requests.length).toBe(sent + 1);

  return requests[sent];
};

const pickTime = async (option: string) => {
  await userEvent.click(page.getByTestId('date-picker-menu'));
  await userEvent.click(
    page.getByRole('menuitem', { name: option, exact: true })
  );
};

const pickOption = async (filter: string, key: string) => {
  await userEvent.click(page.getByTestId(`search-dropdown-${filter}`));

  await expect.element(menu()).toBeVisible();

  await userEvent.click(menu().getByTestId(key));
  await userEvent.click(menu().getByTestId('update-btn'));

  await expect.element(menu()).not.toBeInTheDocument();
};

/** Types into the page search and waits out its 300 ms debounce. */
const searchFor = async (
  requests: URLSearchParams[],
  term: string
): Promise<URLSearchParams> => {
  const sent = requests.length;
  await userEvent.fill(search(), term);

  return nextRequest(requests, sent);
};

/**
 * Types into the open User filter and waits for its debounced lookup to
 * answer: until then the menu still lists the unfiltered users, which the
 * answer replaces.
 */
const searchUsers = async (queries: string[], term: string) => {
  await userEvent.fill(menu().getByTestId('search-input'), term);

  await expect.poll(() => queries).toContain(term);

  await networkIdle();
};

/** Picks Today in the export modal's range picker. */
const pickTodayForExport = async () => {
  await userEvent.click(
    exportModal()
      .getByTestId('export-date-range-picker')
      .getByRole('button', { name: 'Calendar Date range picker' })
  );
  await userEvent.click(
    page.getByRole('button', { name: 'Today', exact: true })
  );
  await userEvent.click(page.getByRole('button', { name: 'Apply' }));
};

const openExport = async () => {
  await userEvent.click(page.getByTestId('export-audit-logs-button'));

  await expect.element(exportModal()).toBeVisible();
};

const exportButton = () =>
  exportModal().getByRole('button', { name: 'Export' });

let downloads: ReturnType<typeof recordDownloads> | undefined;

afterEach(() => {
  downloads?.stop();
  downloads = undefined;
  vi.restoreAllMocks();
});

describe('Settings › Audit Logs', suiteTimeout(180_000), () => {
  test('shows the page header', async () => {
    await openAuditLogs();

    const header = page.getByTestId('audit-logs-page-header');

    await expect.element(header).toHaveTextContent(/Audit Logs/);
    await expect
      .element(header)
      .toHaveTextContent(
        /Review who changed what by browsing persisted metadata change events/
      );
  });

  test('applies a time filter and clears it', async () => {
    const requests = await openAuditLogs();

    await expect.element(clearAll()).not.toBeInTheDocument();

    await pickTime('Yesterday');
    const filtered = await nextRequest(requests, 1);

    await expect.element(chip('time')).toHaveTextContent(/Yesterday/);
    expect(filtered.get('startTs')).not.toBeNull();
    expect(filtered.get('endTs')).not.toBeNull();

    await userEvent.click(clearAll());
    const cleared = await nextRequest(requests, 2);

    await expect.element(chip('time')).not.toBeInTheDocument();
    await expect.element(clearAll()).not.toBeInTheDocument();
    expect(cleared.get('startTs')).toBeNull();
  });

  test('keeps filters from different categories together', async () => {
    const requests = await openAuditLogs();
    await pickTime('Yesterday');
    await nextRequest(requests, 1);
    await pickOption('Entity Type', 'table');
    const both = await nextRequest(requests, 2);

    await expect.element(chip('time')).toBeVisible();
    await expect.element(chip('entityType')).toHaveTextContent(/Table/);
    expect(both.get('entityType')).toBe('table');
    expect(both.get('startTs')).not.toBeNull();
  });

  test('searches users within the User filter', async () => {
    const queries = serveUserSearch([ADMIN_USER, ALICE]);
    await openAuditLogs();
    await userEvent.click(page.getByTestId('search-dropdown-User'));

    await expect.element(menu().getByTestId('search-input')).toBeVisible();

    await searchUsers(queries, 'ali');

    await expect.element(menu().getByTestId('alice')).toBeVisible();
    await expect
      .element(menu().getByTestId(ADMIN_USER.name))
      .not.toBeInTheDocument();
  });

  test('narrows the Entity Type options to the search', async () => {
    await openAuditLogs();
    await userEvent.click(page.getByTestId('search-dropdown-Entity Type'));
    await userEvent.fill(menu().getByTestId('search-input'), 'Table');

    await expect
      .element(menu().getByText('Table', { exact: true }))
      .toBeVisible();
    await expect
      .element(menu().getByTestId('glossary'))
      .not.toBeInTheDocument();
  });

  test('removes one filter from its chip', async () => {
    const requests = await openAuditLogs();
    await pickTime('Yesterday');
    await nextRequest(requests, 1);

    await expect.element(chip('time')).toBeVisible();

    await userEvent.click(page.getByTestId('remove-filter-time'));
    const after = await nextRequest(requests, 2);

    await expect.element(chip('time')).not.toBeInTheDocument();
    expect(after.get('startTs')).toBeNull();
  });

  test('replaces the value when another one of the same category is picked', async () => {
    const requests = await openAuditLogs();
    await pickTime('Yesterday');
    const yesterday = await nextRequest(requests, 1);

    await expect.element(chip('time')).toHaveTextContent(/Yesterday/);

    await pickTime('Last 7 days');
    const lastWeek = await nextRequest(requests, 2);

    await expect.element(chip('time')).toHaveTextContent('Time: Last 7 days');
    expect(chip('time').all()).toHaveLength(1);
    expect(Number(lastWeek.get('startTs'))).toBeLessThan(
      Number(yesterday.get('startTs'))
    );
  });

  test('applies the User and Entity Type filters together and removes one', async () => {
    const queries = serveUserSearch([ADMIN_USER, ALICE]);
    const requests = await openAuditLogs();
    await userEvent.click(page.getByTestId('search-dropdown-User'));
    await searchUsers(queries, 'admin');

    await expect.element(menu().getByTestId(ADMIN_USER.name)).toBeVisible();

    await userEvent.click(menu().getByTestId(ADMIN_USER.name));
    await userEvent.click(menu().getByTestId('update-btn'));
    const byUser = await nextRequest(requests, 1);

    await expect.element(chip('user')).toHaveTextContent(/admin/);
    expect(byUser.get('userName')).toBe('admin');

    await pickOption('Entity Type', 'table');
    const both = await nextRequest(requests, 2);

    expect(both.get('userName')).toBe('admin');
    expect(both.get('entityType')).toBe('table');
    await expect.element(chip('entityType')).toBeVisible();
    await expect.element(clearAll()).toBeVisible();
    // Every listed row matches both filters.
    await expect.poll(() => rows().all().length).toBe(15);

    for (const row of rows().all()) {
      await expect
        .element(
          row
            .getByTestId('item-header')
            .getByRole('link', { name: 'admin', exact: true })
        )
        .toBeVisible();
      await expect
        .element(row.getByTestId('entity-type-badge'))
        .toHaveTextContent('Table');
    }

    await userEvent.click(page.getByTestId('remove-filter-user'));
    const byType = await nextRequest(requests, 3);

    expect(byType.get('userName')).toBeNull();
    expect(byType.get('entityType')).toBe('table');
    await expect.element(chip('user')).not.toBeInTheDocument();
    await expect.element(chip('entityType')).toBeVisible();
  });

  test('searches the logs and clears the search', async () => {
    const requests = await openAuditLogs();
    const searched = await searchFor(requests, 'orders_07');

    expect(searched.get('q')).toBe('orders_07');
    await expect.poll(() => rows().all().length).toBe(1);
    await expect.element(clearAll()).toBeVisible();

    await userEvent.click(clearAll());
    const cleared = await nextRequest(requests, 2);

    expect(cleared.get('q')).toBeNull();
    await expect.element(search()).toHaveValue('');
  });

  // The server matches case-insensitively (AuditLogResourceIT#test_search_isCaseInsensitive);
  // the page passes the term on as typed.
  test('sends the search term as typed, in any case', async () => {
    const requests = await openAuditLogs();
    const lower = await searchFor(requests, 'admin');

    expect(lower.get('q')).toBe('admin');

    await userEvent.click(clearAll());
    await nextRequest(requests, 2);
    const upper = await searchFor(requests, 'ADMIN');

    expect(upper.get('q')).toBe('ADMIN');
    await expect.element(list()).toBeVisible();
  });

  test('pages through the logs and changes the page size', async () => {
    const requests = await openAuditLogs();

    expect(requests[0].get('limit')).toBe('15');
    await expect.poll(() => rows().all().length).toBe(15);
    await expect
      .element(page.getByTestId('page-size-selection-dropdown'))
      .toHaveTextContent(/15/);

    await userEvent.click(page.getByTestId('next'));
    const second = await nextRequest(requests, 1);

    expect(second.get('after')).toBe('15');
    await expect.element(page.getByTestId('previous')).toBeEnabled();

    await userEvent.click(page.getByTestId('page-size-selection-dropdown'));
    await userEvent.click(page.getByRole('menuitem', { name: /^50 \// }));
    const bigger = await nextRequest(requests, 2);

    expect(bigger.get('limit')).toBe('50');
    expect(bigger.get('after')).toBeNull();
    await expect.poll(() => rows().all().length).toBe(40);
    await expect
      .element(page.getByTestId('page-size-selection-dropdown'))
      .toHaveTextContent(/50/);
  });

  test('shows each row with its avatar, actor, event type and metadata', async () => {
    await openAuditLogs();

    await expect.poll(() => rows().all().length).toBe(15);

    for (const row of rows().all()) {
      await expect
        .element(row.getByTestId('item-avatar').getByCSS('[data-avatar]'))
        .toBeInTheDocument();
      await expect.element(row.getByTestId('item-header')).toBeVisible();
      await expect.element(row.getByTestId('event-type')).toBeVisible();
      await expect.element(row.getByTestId('item-meta')).toBeVisible();
    }
  });

  test('shows the entity type of every row filtered to tables', async () => {
    const requests = await openAuditLogs();
    await pickOption('Entity Type', 'table');
    await nextRequest(requests, 1);

    await expect.poll(() => rows().all().length).toBe(15);

    for (const badge of page.getByTestId('entity-type-badge').all()) {
      await expect.element(badge).toHaveTextContent('Table');
    }
  });

  test('shows when each event happened, relative to now', async () => {
    await openAuditLogs([auditEntry(1, { eventTs: Date.now() - 5 * 60_000 })]);

    await expect
      .element(rows().getByTestId('timestamp'))
      .toHaveTextContent(/5 minutes ago/);
  });

  test('renders a created glossary found by type and name', async () => {
    const created = auditEntry(41, {
      entityType: 'glossary',
      entityFQN: 'AuditTest_UI',
    });
    const requests = await openAuditLogs([...ENTRIES, created]);
    await pickOption('Entity Type', 'glossary');
    const byType = await nextRequest(requests, 1);
    const byName = await searchFor(requests, 'AuditTest_UI');

    expect(byType.get('entityType')).toBe('glossary');
    expect(byName.get('entityType')).toBe('glossary');
    expect(byName.get('q')).toBe('AuditTest_UI');

    const row = rows().filter({ hasText: 'AuditTest_UI' });

    await expect.poll(() => rows().all().length).toBe(1);
    await expect
      .element(row.getByTestId('event-type'))
      .toHaveTextContent('Entity Created');
    await expect
      .element(row.getByTestId('entity-type-badge'))
      .toHaveTextContent('Glossary');
    await expect
      .element(row.getByTestId('description-content'))
      .toHaveTextContent('AuditTest_UI');
    await expect.element(row.getByTestId('timestamp')).toBeVisible();
  });
});

describe('Settings › Audit Logs › Export', suiteTimeout(180_000), () => {
  test('exports the chosen range and downloads the result', async () => {
    downloads = recordDownloads();
    const exported: Blob[] = [];
    const createObjectURL = URL.createObjectURL.bind(URL);
    vi.spyOn(URL, 'createObjectURL').mockImplementation((blob) => {
      exported.push(blob as Blob);

      return createObjectURL(blob);
    });
    const server = serveAuditLogExport(ENTRIES.slice(0, 2));
    await openAuditLogs();
    await openExport();

    await expect
      .element(exportModal().getByTestId('export-date-range-picker'))
      .toBeVisible();
    await expect.element(exportButton()).toBeDisabled();

    await pickTodayForExport();

    await expect.element(exportButton()).toBeEnabled();

    await userEvent.click(exportButton());

    // The modal polls the job (every 5 s) rather than waiting for a socket event.
    await expect
      .poll(() => downloads?.files.length, { timeout: scaled(20_000) })
      .toBe(1);

    expect(downloads?.files[0]).toMatch(/^audit_logs_\d{8}_\d{6}\.json$/);
    expect(exported).toHaveLength(1);
    expect(JSON.parse(await exported[0].text())).toEqual(ENTRIES.slice(0, 2));
    expect(server.results).toEqual(['42']);

    const [request] = server.exports;

    expect(Number(request.get('endTs'))).toBeGreaterThan(
      Number(request.get('startTs'))
    );
    await expect.element(exportModal()).not.toBeInTheDocument();
  });

  test('exports with the search and filters on the page', async () => {
    downloads = recordDownloads();
    const server = serveAuditLogExport([]);
    const requests = await openAuditLogs();
    await searchFor(requests, 'admin');
    await pickOption('Entity Type', 'table');
    await nextRequest(requests, 2);
    await openExport();
    await pickTodayForExport();
    await userEvent.click(exportButton());

    await expect.poll(() => server.exports.length).toBe(1);

    expect(server.exports[0].get('q')).toBe('admin');
    expect(server.exports[0].get('entityType')).toBe('table');
    // Let the modal finish polling and downloading before teardown.
    await expect
      .element(exportModal(), { timeout: scaled(20_000) })
      .not.toBeInTheDocument();
  });
});

describe(
  'Settings › Audit Logs › without permission',
  suiteTimeout(180_000),
  () => {
    test('a user without the AuditLogs permission sees neither logs nor export', async () => {
      servePersona(DATA_CONSUMER);
      const requests = serveAuditLogs(ENTRIES);
      await renderWithToasts(ROUTES.AUDIT_LOGS, DATA_CONSUMER.user);

      await expect
        .element(page.getByTestId('permission-error-placeholder'), {
          timeout: scaled(90_000),
        })
        .toBeVisible();
      await expect
        .element(page.getByTestId('export-audit-logs-button'))
        .not.toBeInTheDocument();

      expect(requests).toHaveLength(0);
    });
  }
);
