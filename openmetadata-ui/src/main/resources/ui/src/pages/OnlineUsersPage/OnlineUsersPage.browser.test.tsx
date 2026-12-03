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
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { User } from '../../generated/entity/teams/user';
import { queryClient } from '../../queryClient';
import { cursorPage } from '../../test/browser/fixtures/paging';
import {
  ADMIN,
  DATA_CONSUMER,
  servePersona,
} from '../../test/browser/fixtures/personas';
import { person, serveUsers } from '../../test/browser/fixtures/users';
import { worker } from '../../test/browser/msw';
import { renderApp } from '../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../test/browser/timeouts';

const MINUTE = 60_000;
const ONLINE_USERS_URL = '/settings/members/online-users';

/**
 * Serves `GET /v1/users/online` the way UserResource does: users whose last
 * activity falls inside `timeWindow` minutes (0 = all time), bots excluded,
 * cursor-paged. Records every request.
 */
const serveOnlineUsers = (users: User[]) => {
  const calls: URL[] = [];
  worker.use(
    http.get('/api/v1/users/online', ({ request }) => {
      const url = new URL(request.url);
      calls.push(url);
      const window = Number(url.searchParams.get('timeWindow') ?? 1440);
      const since = Date.now() - window * MINUTE;

      return HttpResponse.json(
        cursorPage(
          users.filter((user) => {
            const active = user.lastActivityTime ?? user.lastLoginTime;

            return (
              !user.isBot &&
              (window === 0 || (active !== undefined && active >= since))
            );
          }),
          url
        )
      );
    })
  );

  return calls;
};

const mountOnlineUsers = async (users: User[]) => {
  // The name cell's profile picture looks each user up by name.
  serveUsers(users);
  const calls = serveOnlineUsers(users);
  await renderApp(ONLINE_USERS_URL);

  await expect
    .element(page.getByTestId('online-users-page'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
  await expect.poll(() => calls.length).toBeGreaterThan(0);

  return calls;
};

const userRow = (user: User) =>
  page.getByRole('row').filter({ hasText: user.email });

describe('Settings › Members › Online Users', suiteTimeout(150_000), () => {
  afterEach(() => {
    // Permissions are cached in the shared query client across mounts.
    queryClient.clear();
  });

  test('admin sees the table columns and the default 24 hour window', async () => {
    const calls = await mountOnlineUsers([]);

    await expect
      .element(page.getByRole('heading', { name: 'Online Users' }))
      .toBeVisible();

    const table = page.getByTestId('online-users-table');
    for (const column of ['Name', 'Email', 'Last Activity', 'Teams', 'Roles']) {
      await expect
        .element(table.getByRole('columnheader', { name: column }))
        .toBeVisible();
    }

    await expect.element(page.getByText('Time window:')).toBeVisible();
    await expect
      .element(page.getByTestId('time-window-select').getByRole('button'))
      .toHaveTextContent('Last 24 hours');
    await expect.element(page.getByText('No online users found')).toBeVisible();

    const sent = calls[0].searchParams;

    expect(sent.get('timeWindow')).toBe('1440');
    expect(sent.get('fields')?.split(',')).toEqual(
      expect.arrayContaining([
        'lastActivityTime',
        'lastLoginTime',
        'teams',
        'roles',
      ])
    );
  });

  test('picking another time window refetches with it', async () => {
    const capturedAt = Date.now();
    const recent = person(1, { lastActivityTime: capturedAt - 2 * MINUTE });
    const earlier = person(2, {
      lastActivityTime: capturedAt - 3 * 60 * MINUTE,
    });
    const calls = await mountOnlineUsers([recent, earlier]);

    await expect.element(page.getByText(earlier.email ?? '')).toBeVisible();

    const select = page.getByTestId('time-window-select');
    await userEvent.click(select.getByRole('button'));

    await expect
      .element(page.getByRole('option', { name: 'Last 5 minutes' }))
      .toBeVisible();
    await expect
      .element(page.getByRole('option', { name: 'Last 24 hours' }))
      .toBeVisible();

    const fetched = calls.length;
    await userEvent.click(page.getByRole('option', { name: 'Last hour' }));

    await expect.poll(() => calls.length).toBeGreaterThan(fetched);
    expect(calls.at(-1)?.searchParams.get('timeWindow')).toBe('60');
    await expect
      .element(select.getByRole('button'))
      .toHaveTextContent('Last hour');
    await expect.element(page.getByText(recent.email ?? '')).toBeVisible();
    await expect
      .element(page.getByText(earlier.email ?? ''))
      .not.toBeInTheDocument();
  });

  test('last activity reads from the stored activity time', async () => {
    // Offsets sit well inside their unit, so a slow render cannot tip them
    // into the next minute, hour or day (or across a DST change).
    const capturedAt = Date.now();
    const users = [
      person(1, { lastActivityTime: capturedAt - 2 * MINUTE }),
      person(2, { lastActivityTime: capturedAt - (30 * MINUTE + 10_000) }),
      person(3, { lastActivityTime: capturedAt - (3 * 60 + 10) * MINUTE }),
      person(4, {
        // No activity recorded: the column falls back to the last login.
        lastLoginTime: capturedAt - (2 * 24 * 60 + 120) * MINUTE,
      }),
    ];
    const expected = users.map((user) => {
      const minutes = Math.floor(
        (capturedAt - (user.lastActivityTime ?? user.lastLoginTime ?? 0)) /
          MINUTE
      );
      if (minutes < 5) {
        return 'Online now';
      }
      if (minutes < 60) {
        return `${minutes} minutes ago`;
      }

      return minutes < 24 * 60
        ? `${Math.floor(minutes / 60)} hours ago`
        : `${Math.floor(minutes / (24 * 60))} days ago`;
    });

    expect(expected).toEqual([
      'Online now',
      '30 minutes ago',
      '3 hours ago',
      '2 days ago',
    ]);

    serveUsers(users);
    serveOnlineUsers(users);
    await renderApp(ONLINE_USERS_URL);

    // The page fetches with the 24 hour window, so the 2 day old login only
    // shows under "All time".
    await expect
      .element(userRow(users[0]), { timeout: scaled(60_000) })
      .toHaveTextContent(expected[0]);
    await expect.element(userRow(users[1])).toHaveTextContent(expected[1]);
    await expect.element(userRow(users[2])).toHaveTextContent(expected[2]);

    await userEvent.click(
      page.getByTestId('time-window-select').getByRole('button')
    );
    await userEvent.click(page.getByRole('option', { name: 'All time' }));

    await expect.element(userRow(users[3])).toHaveTextContent(expected[3]);
  });

  test('a non-admin is not offered Online Users under Members', async () => {
    servePersona(ADMIN);
    const { unmount } = await renderApp('/settings/members');

    await expect
      .element(page.getByTestId('members.users'), { timeout: scaled(60_000) })
      .toBeVisible();
    await expect
      .element(page.getByTestId('members.online-users'))
      .toBeVisible();

    await unmount();
    queryClient.clear();
    servePersona(DATA_CONSUMER);
    await renderApp('/settings/members', DATA_CONSUMER.user);

    await expect
      .element(page.getByTestId('members.users'), { timeout: scaled(60_000) })
      .toBeVisible();
    await expect
      .element(page.getByTestId('members.online-users'))
      .not.toBeInTheDocument();
  });
});
