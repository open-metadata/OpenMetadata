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
import { ToastProvider, toastQueue } from '@openmetadata/ui-core-components';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { User } from '../../../generated/entity/teams/user';
import { person, serveUsers } from '../fixtures/users';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const ALICE = person(1);
const BOB = person(2);

const mountList = async (users: User[] = [ALICE, BOB]) => {
  const server = serveUsers(users);
  // The app's toast host (AppContainer) is outside the router renderApp mounts.
  await renderApp('/settings/members/users', undefined, {
    wrap: (app) => (
      <>
        <ToastProvider />
        {app}
      </>
    ),
  });

  await expect
    .element(page.getByTestId(users[0].name), { timeout: scaled(60_000) })
    .toBeVisible();

  return server;
};

describe('Settings › Users › row actions', suiteTimeout(150_000), () => {
  afterEach(() => {
    toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
  });

  // Each action starts from a search, as the Playwright flow does. The search
  // must filter: only the searched user is listed.
  const search = async (user: User, other: User) => {
    await userEvent.fill(page.getByTestId('searchbar'), user.name);

    await expect.element(page.getByTestId(user.name)).toBeVisible();
    await expect.element(page.getByTestId(other.name)).not.toBeInTheDocument();
  };

  test('soft deletes a user, who then leaves the list', async () => {
    const server = await mountList();
    await search(ALICE, BOB);
    await userEvent.click(page.getByTestId(`delete-user-btn-${ALICE.name}`));
    await userEvent.click(page.getByTestId('soft-delete'));
    await userEvent.click(page.getByTestId('confirm-button'));

    await expect
      .element(page.getByText(`"${ALICE.displayName}" deleted successfully!`))
      .toBeVisible();
    await expect.element(page.getByTestId(BOB.name)).toBeVisible();
    await expect.element(page.getByTestId(ALICE.name)).not.toBeInTheDocument();

    expect(server.deletes).toEqual([
      { name: ALICE.name, query: '?hardDelete=false&recursive=false' },
    ]);
  });

  test('restores a soft-deleted user from the Deleted list', async () => {
    const server = await mountList([BOB, { ...ALICE, deleted: true }]);
    await userEvent.click(page.getByTestId('show-deleted'));
    await search(ALICE, BOB);
    await userEvent.click(page.getByTestId(`restore-user-btn-${ALICE.name}`));
    const modal = page.getByTestId('restore-user-modal');

    await expect
      .element(modal)
      .toHaveTextContent(
        `Are you sure you want to restore ${ALICE.displayName}?`
      );

    await userEvent.click(modal.getByRole('button', { name: 'Restore' }));

    await expect
      .element(page.getByText('User restored successfully'))
      .toBeVisible();

    // Restored, so it leaves the Deleted list.
    await expect.element(page.getByTestId(ALICE.name)).not.toBeInTheDocument();

    expect(server.restores).toEqual([ALICE.name]);
    expect(server.current(ALICE.name)?.deleted).toBe(false);
  });

  test('hard deletes a user', async () => {
    const server = await mountList();
    await search(ALICE, BOB);
    await userEvent.click(page.getByTestId(`delete-user-btn-${ALICE.name}`));

    await expect.element(page.getByTestId('delete-modal')).toBeVisible();

    await userEvent.click(page.getByTestId('hard-delete'));
    await userEvent.click(page.getByTestId('confirm-button'));

    await expect
      .element(page.getByText(`"${ALICE.displayName}" deleted successfully!`))
      .toBeVisible();
    await expect.element(page.getByTestId(ALICE.name)).not.toBeInTheDocument();

    expect(server.deletes).toEqual([
      { name: ALICE.name, query: '?hardDelete=true&recursive=false' },
    ]);
  });
});

// Without a search, clearing it changes nothing, so the page must refetch the
// list itself after an action (GitHub issue 39601).
describe(
  'Settings › Users › list refresh without a search',
  suiteTimeout(150_000),
  () => {
    afterEach(() => {
      toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
    });

    const confirmDelete = async (
      user: User,
      mode: 'soft-delete' | 'hard-delete'
    ) => {
      await userEvent.click(page.getByTestId(`delete-user-btn-${user.name}`));

      await expect.element(page.getByTestId('delete-modal')).toBeVisible();

      await userEvent.click(page.getByTestId(mode));
      await userEvent.click(page.getByTestId('confirm-button'));
    };

    test.each([
      ['soft-delete', '?hardDelete=false&recursive=false'],
      ['hard-delete', '?hardDelete=true&recursive=false'],
    ] as const)('a %s removes the row', async (mode, query) => {
      const server = await mountList();
      const listed = server.listCalls.length;
      await confirmDelete(ALICE, mode);

      await expect.poll(() => server.listCalls.length).toBeGreaterThan(listed);
      await expect
        .element(page.getByTestId(ALICE.name))
        .not.toBeInTheDocument();
      await expect.element(page.getByTestId(BOB.name)).toBeVisible();

      expect(server.deletes).toEqual([{ name: ALICE.name, query }]);
      expect(server.searchCalls).toEqual([]);
    });

    test('a restore removes the user from the Deleted list', async () => {
      const server = await mountList([BOB, { ...ALICE, deleted: true }]);
      await userEvent.click(page.getByTestId('show-deleted'));

      await expect.element(page.getByTestId(ALICE.name)).toBeVisible();

      const listed = server.listCalls.length;
      await userEvent.click(page.getByTestId(`restore-user-btn-${ALICE.name}`));
      await userEvent.click(
        page
          .getByTestId('restore-user-modal')
          .getByRole('button', { name: 'Restore' })
      );

      await expect.poll(() => server.listCalls.length).toBeGreaterThan(listed);
      await expect
        .element(page.getByTestId(ALICE.name))
        .not.toBeInTheDocument();

      expect(server.restores).toEqual([ALICE.name]);
      expect(server.listCalls.at(-1)?.searchParams.get('include')).toBe(
        'deleted'
      );
    });

    test('emptying a later page refetches it, then goes back to the first page', async () => {
      const users = Array.from({ length: 16 }, (_, i) => person(i + 1));
      const last = users[15];
      const server = await mountList(users);
      await userEvent.click(page.getByTestId('next'));

      await expect.element(page.getByTestId(last.name)).toBeVisible();

      const pageTwo = server.listCalls.at(-1)?.searchParams.get('after');
      const listed = server.listCalls.length;

      expect(pageTwo).toBeTruthy();

      await confirmDelete(last, 'soft-delete');

      // The page on screen is refetched first (same cursor), comes back empty,
      // and only then does the list go back to the first page.
      await expect.element(page.getByTestId(users[0].name)).toBeVisible();

      const afterCursors = server.listCalls
        .slice(listed)
        .map((url) => url.searchParams.get('after'));

      expect(afterCursors).toEqual([pageTwo, null]);
      expect(page.getByTestId(last.name).query()).toBeNull();
    });
  }
);
