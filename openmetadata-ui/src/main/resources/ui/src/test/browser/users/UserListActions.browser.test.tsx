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
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const ALICE = person(1);
const BOB = person(2);

const mountList = async (users: User[], tab = 'users') => {
  const server = serveUsers(users);
  // The app's toast host (AppContainer) is outside the router renderApp mounts.
  await renderApp(`/settings/members/${tab}`, undefined, {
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

const deleteAlice = async (mode: 'soft-delete' | 'hard-delete') => {
  await userEvent.click(page.getByTestId(`delete-user-btn-${ALICE.name}`));

  await expect.element(page.getByTestId('delete-modal')).toBeVisible();

  await userEvent.click(page.getByTestId(mode));
  await userEvent.click(page.getByTestId('confirm-button'));

  await expect
    .element(page.getByText(`"${ALICE.displayName}" deleted successfully!`))
    .toBeVisible();
};

describe(
  'Settings › Users › list refresh after an action',
  suiteTimeout(150_000),
  () => {
    afterEach(() => {
      toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
    });

    test('an admin can page through matching users and cancel without granting access', async () => {
      const candidates = Array.from({ length: 11 }, (_, i) =>
        person(i + 10, { displayName: `Candidate ${i}` })
      );
      const server = await mountList(
        [{ ...BOB, isAdmin: true }, ...candidates],
        'admins'
      );
      await userEvent.click(page.getByTestId('add-user'));

      await expect.element(page.getByText('Create New Admin')).toBeVisible();

      await userEvent.click(page.getByText('Add Existing User'));
      const search = page.getByLabelText(/search users/i);
      await userEvent.fill(search, 'no-such-person');

      await expect.element(page.getByText('No results found')).toBeVisible();

      await userEvent.fill(search, 'Candidate');

      await expect
        .element(page.getByText(candidates[0].email, { exact: true }))
        .toBeVisible();

      await userEvent.click(page.getByRole('dialog').getByTestId('next'));
      await userEvent.click(
        page.getByText(candidates[10].email, { exact: true })
      );
      const params = server.searchCalls.at(-1)?.searchParams;

      expect(params?.get('q')).toContain('Candidate');
      expect(params?.get('from')).toBe('10');

      const grant = page.getByRole('button', { name: 'Grant Admin Access' });

      await expect.element(grant).toBeEnabled();

      await userEvent.click(page.getByRole('button', { name: 'Cancel' }));

      await expect.element(grant).not.toBeInTheDocument();

      await networkIdle();

      expect(server.patches).toHaveLength(0);
      expect(server.creates).toHaveLength(0);
      expect(page.getByTestId(candidates[10].name).query()).toBeNull();
      await expect.element(page.getByTestId(BOB.name)).toBeVisible();
    });

    test('a user who disappears before confirmation cannot be promoted', async () => {
      const server = await mountList(
        [{ ...BOB, isAdmin: true }, ALICE],
        'admins'
      );
      await userEvent.click(page.getByTestId('add-user'));
      await userEvent.click(page.getByText('Add Existing User'));
      await userEvent.click(page.getByText(ALICE.email, { exact: true }));
      const grant = page.getByRole('button', { name: 'Grant Admin Access' });

      await expect.element(grant).toBeEnabled();

      // A second administrator deletes the account while confirmation is open.
      await fetch(`/api/v1/users/${ALICE.id}?hardDelete=true`, {
        method: 'DELETE',
      });
      await userEvent.click(grant);

      await expect.element(page.getByText('No results found')).toBeVisible();
      await expect
        .element(page.getByText('Error while updating User'))
        .toBeVisible();
      await expect.element(grant).toBeDisabled();
      expect(server.patches).toHaveLength(0);
    });

    test('granting access clears the Admins search and shows the promoted user', async () => {
      const server = await mountList(
        [{ ...BOB, isAdmin: true }, ALICE],
        'admins'
      );
      await userEvent.fill(page.getByTestId('searchbar'), BOB.name);

      await expect.poll(() => server.searchCalls.length).toBeGreaterThan(0);
      await expect.element(page.getByTestId(BOB.name)).toBeVisible();

      await userEvent.click(page.getByTestId('add-user'));
      await userEvent.click(page.getByText('Add Existing User'));
      await userEvent.click(page.getByText(ALICE.email, { exact: true }));
      await userEvent.click(
        page.getByRole('button', { name: 'Grant Admin Access' })
      );

      await expect
        .element(page.getByText(`Granted admin access to ${ALICE.name}.`))
        .toBeVisible();
      await expect.element(page.getByTestId('searchbar')).toHaveValue('');
      await expect.element(page.getByTestId(ALICE.name)).toBeVisible();
      expect(server.current(ALICE.name)?.isAdmin).toBe(true);
    });

    test('soft deleting a user from the unsearched list removes the row', async () => {
      const server = await mountList([ALICE, BOB]);
      const listed = server.listCalls.length;
      await deleteAlice('soft-delete');

      await expect.poll(() => server.listCalls.length).toBeGreaterThan(listed);

      await expect
        .element(page.getByTestId(ALICE.name))
        .not.toBeInTheDocument();
      await expect.element(page.getByTestId(BOB.name)).toBeVisible();

      expect(server.deletes).toEqual([
        { name: ALICE.name, query: '?hardDelete=false&recursive=false' },
      ]);
      expect(server.listCalls.at(-1)?.searchParams.get('include')).toBe(
        'non-deleted'
      );
    });

    test('hard deleting a user from the unsearched list removes the row', async () => {
      const server = await mountList([ALICE, BOB]);
      const listed = server.listCalls.length;
      await deleteAlice('hard-delete');

      await expect.poll(() => server.listCalls.length).toBeGreaterThan(listed);

      await expect
        .element(page.getByTestId(ALICE.name))
        .not.toBeInTheDocument();
      await expect.element(page.getByTestId(BOB.name)).toBeVisible();

      expect(server.deletes).toEqual([
        { name: ALICE.name, query: '?hardDelete=true&recursive=false' },
      ]);
    });

    test('restoring a user removes it from the Deleted list', async () => {
      const server = await mountList([BOB, { ...ALICE, deleted: true }]);
      await userEvent.click(page.getByTestId('show-deleted'));

      await expect.element(page.getByTestId(ALICE.name)).toBeVisible();

      const listed = server.listCalls.length;
      await userEvent.click(page.getByTestId(`restore-user-btn-${ALICE.name}`));
      const modal = page.getByTestId('restore-user-modal');
      await userEvent.click(modal.getByRole('button', { name: 'Restore' }));

      await expect
        .element(page.getByText('User restored successfully'))
        .toBeVisible();
      await expect.poll(() => server.listCalls.length).toBeGreaterThan(listed);
      await expect
        .element(page.getByTestId(ALICE.name))
        .not.toBeInTheDocument();

      expect(server.restores).toEqual([ALICE.name]);
      expect(server.listCalls.at(-1)?.searchParams.get('include')).toBe(
        'deleted'
      );
    });

    // The Playwright helpers (permanentDeleteUser, softDeleteUser) wait on
    // this list refetch after acting on a searched user:
    // ADR:2026-12-03-users-list-refresh-after-delete-clears-search-or-refetches-page.
    test('deleting a searched user clears the search and refetches the list', async () => {
      const other = person(3, {
        name: 'other',
        fullyQualifiedName: 'other',
        displayName: 'Other',
        email: 'other@example.com',
      });
      const server = await mountList([ALICE, BOB, other]);
      await userEvent.fill(page.getByTestId('searchbar'), 'pw_user');

      await expect.poll(() => server.searchCalls.length).toBeGreaterThan(0);
      await expect
        .element(page.getByTestId(other.name))
        .not.toBeInTheDocument();

      const listed = server.listCalls.length;
      await deleteAlice('soft-delete');

      await expect.poll(() => server.listCalls.length).toBeGreaterThan(listed);
      await expect.element(page.getByTestId('searchbar')).toHaveValue('');
      await expect.element(page.getByTestId(other.name)).toBeVisible();
      await expect
        .element(page.getByTestId(ALICE.name))
        .not.toBeInTheDocument();
      expect(server.listCalls.at(-1)?.searchParams.get('after')).toBeNull();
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

      await userEvent.click(page.getByTestId(`delete-user-btn-${last.name}`));

      await expect.element(page.getByTestId('delete-modal')).toBeVisible();

      await userEvent.click(page.getByTestId('soft-delete'));
      await userEvent.click(page.getByTestId('confirm-button'));

      // The page on screen is refetched first (same cursor), comes back empty,
      // and only then does the list go back to the first page.
      await expect.element(page.getByTestId(users[0].name)).toBeVisible();

      expect(
        server.listCalls
          .slice(listed)
          .map((url) => url.searchParams.get('after'))
      ).toEqual([pageTwo, null]);
      expect(page.getByTestId(last.name).query()).toBeNull();
    });
  }
);
