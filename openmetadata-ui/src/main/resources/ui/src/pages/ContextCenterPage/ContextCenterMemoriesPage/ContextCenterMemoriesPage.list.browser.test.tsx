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
 * The memories list as the signed-in admin sees it: search, count cards,
 * author/asset filters, sort, the ?memory= deep link, row actions and paging.
 * Each test asserts the rows shown and the list request the page sent.
 */
import { beforeEach, describe, expect, onTestFinished, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ContextMemory } from '../../../generated/entity/context/contextMemory';
import { EntityReference } from '../../../generated/type/entityReference';
import { queryClient } from '../../../queryClient';
import { openPicker } from '../../../test/browser/entity-matrix/entityMatrix';
import {
  AUTHOR,
  memoryId,
  memoryOf,
  serveMemories,
  userRef,
} from '../../../test/browser/fixtures/contextMemories';
import { many, uid } from '../../../test/browser/fixtures/entities';
import { serveEntity } from '../../../test/browser/fixtures/entityPage';
import { ADMIN } from '../../../test/browser/fixtures/personas';
import { serveSearch } from '../../../test/browser/fixtures/search';
import { renderApp } from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const TABLE: EntityReference = {
  id: uid('0b7c3d2e', 1),
  type: 'table',
  name: 'orders',
  displayName: 'Orders Table',
  fullyQualifiedName: 'svc.db.sales.orders',
};

// Search documents as the user and data-asset indexes return them.
const AUTHOR_DOC = { ...AUTHOR, name: AUTHOR.name ?? '', entityType: 'user' };
const TABLE_DOC = { ...TABLE, name: TABLE.name ?? '', entityType: 'table' };

const MINE = memoryOf('shared_memory', userRef(ADMIN), memoryId(1));
const SECOND = memoryOf('second_author_memory', AUTHOR, memoryId(2));
const LINKED = memoryOf('linked_memory', userRef(ADMIN), memoryId(3), {
  primaryEntity: TABLE,
});

const row = (memory: ContextMemory) =>
  page.getByTestId(`memory-row-${memory.id}`);
const dialog = () => page.getByRole('dialog');
// The visibility field's icon button is also named Edit; this is the text button.
const editButton = () =>
  dialog()
    .getByRole('button', { name: 'Edit', exact: true })
    .filter({ hasText: 'Edit' });
const searchBox = () => page.getByTestId('search-input').getByRole('textbox');
const shownRows = () =>
  Array.from(
    document.querySelectorAll<HTMLElement>('[data-testid^="memory-row-"]')
  ).map((el) => el.dataset.testid);
const rowIds = (memories: ContextMemory[]) =>
  memories.map((memory) => `memory-row-${memory.id}`);

/** A fresh list per test: DELETE removes the memory from the array. */
const serve = (memories = [MINE, SECOND, LINKED]) => {
  const server = serveMemories(ADMIN, { memories: [...memories] });
  serveSearch({ user: [AUTHOR_DOC], dataAsset: [TABLE_DOC] });
  const last = () => server.lists[server.lists.length - 1].searchParams;

  return { ...server, last };
};

const openMemoriesPage = async (first: ContextMemory, search = '') => {
  await renderApp(`/context-center/memories${search}`, ADMIN.user);

  await expect.element(row(first), { timeout: scaled(60_000) }).toBeVisible();
};

describe('Context Center memories list', suiteTimeout(90_000), () => {
  beforeEach(() => {
    queryClient.clear();
  });

  test('shows the header with title, breadcrumb and Add Memory button', async () => {
    serve();

    await openMemoriesPage(MINE);

    const header = page.getByTestId('context-center-header');

    await expect.element(header.getByTestId('breadcrumb')).toBeVisible();
    await expect
      .element(header.getByRole('heading'))
      .toHaveTextContent(/Memor/);
    await expect.element(page.getByTestId('add-memory-btn')).toBeVisible();
  });

  test("a memory with a primary entity shows the entity's name on its row", async () => {
    serve();

    await openMemoriesPage(LINKED);

    await expect
      .element(row(LINKED))
      .toHaveTextContent(TABLE.displayName ?? '');
    await expect
      .element(row(MINE))
      .not.toHaveTextContent(TABLE.displayName ?? '');
  });

  test('clicking a row opens the view-only modal and keeps ?memory= in the URL until cancel', async () => {
    serve();
    serveEntity('contextCenter/memories', MINE);

    await openMemoriesPage(MINE);
    await userEvent.click(row(MINE));

    await expect.element(dialog().getByText(MINE.title ?? '')).toBeVisible();
    await expect
      .element(dialog().getByRole('button', { name: 'Delete' }))
      .toBeVisible();
    await expect.element(editButton()).toBeVisible();
    await expect
      .poll(() => new URLSearchParams(location.search).get('memory'))
      .toBe(MINE.name);

    await userEvent.click(dialog().getByRole('button', { name: 'Cancel' }));

    await expect.element(dialog()).not.toBeInTheDocument();
    await expect
      .poll(() => new URLSearchParams(location.search).has('memory'))
      .toBe(false);
  });

  test('search sends q and shows only the matching memory', async () => {
    const { last } = serve();

    await openMemoriesPage(MINE);
    await userEvent.fill(searchBox(), MINE.title ?? '');

    await expect.poll(() => last().get('q')).toBe(MINE.title);
    await expect.element(row(SECOND)).not.toBeInTheDocument();
    await expect.element(row(MINE)).toBeVisible();
    expect(last().get('offset')).toBe('0');
  });

  test('clearing the search refetches without q and restores the list', async () => {
    const { last } = serve();

    await openMemoriesPage(MINE);
    await userEvent.fill(searchBox(), 'zzz_no_match_expected');

    await expect.element(page.getByText('No matching results')).toBeVisible();

    await userEvent.clear(searchBox());

    await expect.element(row(MINE)).toBeVisible();
    await expect.element(row(SECOND)).toBeVisible();
    expect(last().has('q')).toBe(false);
    expect(last().get('limit')).toBe('15');
  });

  test('a search that matches nothing shows the no-results message', async () => {
    const { last } = serve();

    await openMemoriesPage(MINE);
    await userEvent.fill(searchBox(), 'zzz_unlikely_to_match_anything');

    await expect.element(page.getByText('No matching results')).toBeVisible();
    expect(last().get('q')).toBe('zzz_unlikely_to_match_anything');
    expect(shownRows()).toEqual([]);
  });

  test('the Total Memories card returns from Created by Me to every author', async () => {
    const { last } = serve();

    await openMemoriesPage(MINE);
    await userEvent.click(page.getByTestId('memory-count-card-created-by-me'));

    await expect.element(row(SECOND)).not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('memory-count-card-all'));

    await expect.element(row(SECOND)).toBeVisible();
    await expect.element(row(MINE)).toBeVisible();
    await expect
      .element(page.getByTestId('memory-count-card-all'))
      .toHaveAttribute('aria-pressed', 'true');
    expect(last().has('author')).toBe(false);
  });

  test('the Created by Me card lists only memories the signed-in user owns', async () => {
    const { last } = serve();

    await openMemoriesPage(MINE);
    await userEvent.click(page.getByTestId('memory-count-card-created-by-me'));

    await expect.poll(() => last().get('author')).toBe(ADMIN.user.id);
    await expect.element(row(SECOND)).not.toBeInTheDocument();
    await expect.element(row(MINE)).toBeVisible();
    await expect
      .element(page.getByTestId('memory-count-card-created-by-me'))
      .toHaveAttribute('aria-pressed', 'true');
  });

  const pickSecondAuthor = async () => {
    await userEvent.click(page.getByTestId('author-filter-button'));
    await userEvent.fill(
      page.getByPlaceholder('Search Author'),
      AUTHOR.name ?? ''
    );
    await userEvent.click(
      page.getByRole('menuitemradio', { name: AUTHOR.displayName })
    );
  };

  test('picking an author in the author filter lists only their memory', async () => {
    const { last } = serve();

    await openMemoriesPage(MINE);
    await pickSecondAuthor();

    await expect.poll(() => last().get('author')).toBe(AUTHOR.name);
    await expect.element(row(MINE)).not.toBeInTheDocument();
    await expect.element(row(SECOND)).toBeVisible();
    await expect
      .element(page.getByRole('button', { name: 'Clear All' }))
      .toBeVisible();
  });

  test('Clear All resets the author filter and restores the full list', async () => {
    const { last } = serve();

    await openMemoriesPage(MINE);
    await pickSecondAuthor();

    await expect.element(row(MINE)).not.toBeInTheDocument();

    await userEvent.click(page.getByRole('button', { name: 'Clear All' }));

    await expect.element(row(MINE)).toBeVisible();
    await expect.element(row(SECOND)).toBeVisible();
    await expect
      .element(page.getByRole('button', { name: 'Clear All' }))
      .not.toBeInTheDocument();
    expect(last().has('author')).toBe(false);
  });

  test('the sort dropdown offers Recently Updated, Most Used and Updated By', async () => {
    serve();

    await openMemoriesPage(MINE);
    await userEvent.click(page.getByRole('button', { name: /^Sort:/ }));

    const options = page.getByRole('menuitemradio');

    await expect.element(options.nth(2)).toBeVisible();
    expect(options.elements().map((el) => el.textContent?.trim())).toEqual([
      'Recently updated',
      'Most used',
      'Updated by',
    ]);
  });

  test('Most Used asks for appliedCount desc and shows the most cited memory first', async () => {
    const counted = (appliedCount: number) => ({
      outcomes: { appliedCount, countedAt: 1, lastAppliedAt: Date.now() },
    });
    const recent = memoryOf('recent', AUTHOR, memoryId(11), {
      updatedAt: 3,
      ...counted(1),
    });
    const older = memoryOf('older', AUTHOR, memoryId(12), {
      updatedAt: 2,
      ...counted(5),
    });
    const mostCited = memoryOf('most_cited', AUTHOR, memoryId(13), {
      updatedAt: 1,
      ...counted(999),
    });
    const memories = [recent, older, mostCited];
    const { lists } = serve(memories);

    await openMemoriesPage(recent);

    expect(shownRows()).toEqual(rowIds(memories));

    await userEvent.click(page.getByRole('button', { name: /^Sort:/ }));
    await userEvent.click(
      page.getByRole('menuitemradio', { name: 'Most Used' })
    );

    await expect.poll(shownRows).toEqual(rowIds([mostCited, older, recent]));

    const sent = lists[lists.length - 1].searchParams;

    expect(sent.get('sortBy')).toBe('appliedCount');
    expect(sent.get('sortOrder')).toBe('desc');
    await expect
      .element(page.getByRole('button', { name: 'Sort: Most Used' }))
      .toBeVisible();
    await expect
      .element(row(mostCited).getByText('Cited 999 times'))
      .toBeVisible();
    await expect
      .element(row(mostCited).getByTestId('memory-last-used'))
      .toBeVisible();
  });

  test('Updated By asks for updatedBy asc and shows the rows in the order the server returns', async () => {
    // Its name sorts before "admin", its display name after, so the order
    // follows the sort key and not the label shown.
    const earlyUser = {
      id: uid('0a8f0c1e', 31),
      name: 'aaa_sort_author',
      displayName: 'Zed Sort Author',
      email: 'aaa_sort_author@example.com',
    };
    const earlyAuthor = userRef({ user: earlyUser, allowed: [] });
    const adminLatest = memoryOf('admin_latest', userRef(ADMIN), memoryId(21), {
      updatedAt: 2,
    });
    const earlyUpdated = memoryOf('early_updated', earlyAuthor, memoryId(22), {
      updatedAt: 1,
    });
    const { lists } = serveMemories(ADMIN, {
      memories: [adminLatest, earlyUpdated],
      profiles: [earlyUser],
    });

    await openMemoriesPage(adminLatest);

    expect(shownRows()).toEqual(rowIds([adminLatest, earlyUpdated]));
    await expect
      .element(row(earlyUpdated))
      .toHaveTextContent(earlyAuthor.displayName ?? '');

    await userEvent.click(page.getByRole('button', { name: /^Sort:/ }));
    await userEvent.click(
      page.getByRole('menuitemradio', { name: 'Updated By' })
    );

    await expect.poll(shownRows).toEqual(rowIds([earlyUpdated, adminLatest]));

    const sent = lists[lists.length - 1].searchParams;

    expect(sent.get('sortBy')).toBe('updatedBy');
    expect(sent.get('sortOrder')).toBe('asc');
    await expect
      .element(page.getByRole('button', { name: 'Sort: Updated By' }))
      .toBeVisible();
  });

  test('opening the page with ?memory= opens that memory', async () => {
    serve();
    serveEntity('contextCenter/memories', SECOND);

    await openMemoriesPage(MINE, `?memory=${SECOND.name}`);

    await expect.element(dialog().getByText(SECOND.title ?? '')).toBeVisible();
  });

  test("the row's copy button copies the page URL with ?memory=", async () => {
    serve();
    const copy = vi
      .spyOn(navigator.clipboard, 'writeText')
      .mockResolvedValue(undefined);
    onTestFinished(() => copy.mockRestore());

    await openMemoriesPage(MINE);
    await userEvent.click(row(MINE).getByTestId('copy-link-btn'));

    await expect.poll(() => copy.mock.calls.length).toBe(1);

    const url = new URL(String(copy.mock.calls[0][0]));

    expect(url.pathname).toBe('/context-center/memories');
    expect(url.searchParams.get('memory')).toBe(MINE.name);
    // The copy must not also open the row.
    await expect.element(dialog()).not.toBeInTheDocument();
  });

  test("the row's edit button opens the modal in edit mode", async () => {
    serve();
    serveEntity('contextCenter/memories', MINE);

    await openMemoriesPage(MINE);
    await userEvent.click(row(MINE).getByTestId('edit-memory-btn'));

    await expect
      .element(dialog().getByTestId('memory-content-input'))
      .toBeVisible();
    await expect
      .element(dialog().getByRole('button', { name: 'Save Changes' }))
      .toBeVisible();
    await expect
      .element(dialog().getByRole('button', { name: 'Delete' }))
      .toBeVisible();
    await expect
      .element(dialog().getByRole('button', { name: 'Cancel' }))
      .toBeVisible();
    await expect.element(editButton()).not.toBeInTheDocument();
  });

  test('All Assets in the asset filter clears the asset filter', async () => {
    const { last } = serve();
    const trigger = page.getByTestId('asset-filter-button');
    const popover = page.getByTestId('picker-popover');

    await openMemoriesPage(MINE);
    // The trigger's press can be dropped while the toolbar re-renders.
    await openPicker(trigger, popover.getByRole('textbox'));
    await userEvent.fill(popover.getByRole('textbox'), TABLE.name ?? '');
    await userEvent.click(
      popover.getByRole('option', { name: TABLE.displayName })
    );

    await expect.poll(() => last().get('assets')).toBe(TABLE.id);
    await expect.element(row(MINE)).not.toBeInTheDocument();
    await expect.element(row(LINKED)).toBeVisible();
    await expect.element(trigger).toHaveTextContent(TABLE.displayName ?? '');

    // The picked option stays in the DOM until the popover's exit ends.
    await expect.element(popover).not.toBeInTheDocument();

    // Reopening reloads the options and hides All Assets while loading;
    // the listed table marks the load done.
    await openPicker(
      trigger,
      popover.getByRole('option', { name: TABLE.displayName })
    );
    await userEvent.click(popover.getByRole('button', { name: /All Assets/ }));

    await expect.element(row(MINE)).toBeVisible();
    await expect.element(row(SECOND)).toBeVisible();
    await expect.element(trigger).toHaveTextContent('All Assets');
    expect(last().has('assets')).toBe(false);
  });

  test('Delete in the edit modal deletes the memory and drops its row', async () => {
    const { deletes } = serve();
    serveEntity('contextCenter/memories', MINE);

    await openMemoriesPage(MINE);
    await userEvent.click(row(MINE).getByTestId('edit-memory-btn'));
    await userEvent.click(dialog().getByRole('button', { name: 'Delete' }));

    await expect.poll(() => deletes).toEqual([`${MINE.id}?hardDelete=false`]);
    await expect.element(dialog()).not.toBeInTheDocument();
    await expect.element(row(MINE)).not.toBeInTheDocument();
    await expect.element(row(SECOND)).toBeVisible();
  });

  test('16 memories page 15 at a time: Next loads offset 15, Previous returns to offset 0', async () => {
    const memories = many(16, (i) =>
      memoryOf(`pg_${i}`, AUTHOR, memoryId(100 + i), { updatedAt: 100 - i })
    );
    const { last } = serve(memories);
    // The mobile pager is in the DOM too; the desktop one is the navigation.
    const pager = page.getByRole('navigation', { name: 'Pagination' });
    const next = pager.getByRole('button', { name: 'Next' });
    const previous = pager.getByRole('button', { name: 'Previous' });

    await openMemoriesPage(memories[0]);

    expect(shownRows()).toEqual(rowIds(memories.slice(0, 15)));
    expect(last().get('limit')).toBe('15');
    await expect.element(pager.getByText('Page 1 of 2')).toBeVisible();
    await expect.element(next).toBeEnabled();
    await expect.element(previous).toBeDisabled();

    await userEvent.click(next);

    await expect.poll(shownRows).toEqual(rowIds([memories[15]]));
    expect(last().get('offset')).toBe('15');
    await expect.element(pager.getByText('Page 2 of 2')).toBeVisible();

    await userEvent.click(previous);

    await expect.poll(shownRows).toEqual(rowIds(memories.slice(0, 15)));
    expect(last().get('offset')).toBe('0');
  });
});
