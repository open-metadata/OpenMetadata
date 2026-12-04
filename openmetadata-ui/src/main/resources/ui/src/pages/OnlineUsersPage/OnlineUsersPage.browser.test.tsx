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
 * Serves `GET /v1/users/online` the way UserResource does: bots excluded, and
 * for a `timeWindow` other than 0 (default 5 minutes) only users whose last
 * activity or last login falls inside it; cursor-paged. Records every request.
 */
const serveOnlineUsers = (users: User[]) => {
  const calls: URL[] = [];
  worker.use(
    http.get('/api/v1/users/online', ({ request }) => {
      const url = new URL(request.url);
      calls.push(url);
      const window = Number(url.searchParams.get('timeWindow') ?? 5);
      const since = Date.now() - window * MINUTE;

      return HttpResponse.json(
        cursorPage(
          users.filter(
            (user) =>
              !user.isBot &&
              (window === 0 ||
                [user.lastActivityTime, user.lastLoginTime].some(
                  (time) => time !== undefined && time > since
                ))
          ),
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
    vi.useRealTimers();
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
    // The column is relative to now, so the clock stands still for the test.
    // Without vi.useFakeTimers() this mocks only Date, on purpose: timers and
    // promises keep running, so the page and the retrying assertions still work.
    const now = Date.now();
    vi.setSystemTime(now);
    const users = [
      person(1, { lastActivityTime: now - 2 * MINUTE }),
      person(2, { lastActivityTime: now - 30 * MINUTE }),
      person(3, { lastActivityTime: now - 3 * 60 * MINUTE }),
      person(4, {
        // No activity recorded: the column falls back to the last login.
        lastLoginTime: now - (2 * 24 * 60 + 120) * MINUTE,
      }),
    ];

    serveUsers(users);
    serveOnlineUsers(users);
    await renderApp(ONLINE_USERS_URL);

    // The page fetches with the 24 hour window, so the 2 day old login only
    // shows under "All time".
    await expect
      .element(userRow(users[0]), { timeout: scaled(60_000) })
      .toHaveTextContent('Online now');
    await expect.element(userRow(users[1])).toHaveTextContent('30 minutes ago');
    await expect.element(userRow(users[2])).toHaveTextContent('3 hours ago');
    await expect.element(userRow(users[3])).not.toBeInTheDocument();

    await userEvent.click(
      page.getByTestId('time-window-select').getByRole('button')
    );
    await userEvent.click(page.getByRole('option', { name: 'All time' }));

    await expect.element(userRow(users[3])).toHaveTextContent('2 days ago');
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
