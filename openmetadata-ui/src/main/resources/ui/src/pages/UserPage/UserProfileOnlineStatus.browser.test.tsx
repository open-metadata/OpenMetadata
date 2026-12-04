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
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { User } from '../../generated/entity/teams/user';
import { person } from '../../test/browser/fixtures/users';
import { EMPTY_LIST, worker } from '../../test/browser/msw';
import { renderApp } from '../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../test/browser/timeouts';

const MINUTE = 60_000;
const ACTIVITY_FIELDS = ['lastActivityTime', 'lastLoginTime'] as const;

/**
 * `GET /v1/users/name/{name}` as UserResource answers it: the activity times
 * are only returned when `fields` asks for them.
 */
const serveProfile = (user: User) => {
  const requests: URL[] = [];
  worker.use(
    // The profile's persona picker: no personas defined.
    http.get('/api/v1/personas', () => HttpResponse.json(EMPTY_LIST)),
    http.get('/api/v1/users/name/:name', ({ params, request }) => {
      if (params.name !== user.name) {
        return HttpResponse.json(
          { code: 404, message: `user instance for ${params.name} not found` },
          { status: 404 }
        );
      }
      const url = new URL(request.url);
      requests.push(url);
      const fields = new Set((url.searchParams.get('fields') ?? '').split(','));
      const body: User = { ...user };
      for (const field of ACTIVITY_FIELDS) {
        if (!fields.has(field)) {
          delete body[field];
        }
      }

      return HttpResponse.json(body);
    })
  );

  return requests;
};

const openProfile = async (user: User) => {
  const requests = serveProfile(user);
  await renderApp(`/users/${user.name}`);

  await expect
    .element(page.getByTestId('user-email-value'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(user.email);

  return requests;
};

describe('User profile › online status', suiteTimeout(150_000), () => {
  test('a user active in the last five minutes shows "Online now" below the email', async () => {
    const user = person(1, { lastActivityTime: Date.now() - 2 * MINUTE });
    const requests = await openProfile(user);
    const status = page.getByTestId('user-online-status');

    await expect.element(status).toHaveTextContent('Online now');

    const fields = requests[0].searchParams.get('fields')?.split(',');

    expect(fields).toEqual(expect.arrayContaining([...ACTIVITY_FIELDS]));

    const email = page.getByTestId('user-email-value').element();
    const badge = status.element();

    expect(badge.getBoundingClientRect().top).toBeGreaterThanOrEqual(
      email.getBoundingClientRect().bottom
    );
  });

  test('a user active within the last hour shows "Active recently"', async () => {
    const user = person(2, { lastActivityTime: Date.now() - 30 * MINUTE });
    await openProfile(user);

    await expect
      .element(page.getByTestId('user-online-status'))
      .toHaveTextContent('Active recently');
  });

  test('a login inside the hour counts when no activity is recorded', async () => {
    const user = person(3, { lastLoginTime: Date.now() - 2 * MINUTE });
    await openProfile(user);

    await expect
      .element(page.getByTestId('user-online-status'))
      .toHaveTextContent('Online now');
  });

  test('a user inactive for over an hour shows no status', async () => {
    const user = person(4, {
      lastActivityTime: Date.now() - 2 * 60 * MINUTE,
      lastLoginTime: Date.now() - 3 * 60 * MINUTE,
    });
    await openProfile(user);

    await expect
      .element(page.getByTestId('user-display-name'))
      .toHaveTextContent(user.displayName ?? '');
    await expect
      .element(page.getByTestId('user-online-status'))
      .not.toBeInTheDocument();
  });

  test('a user who never signed in shows no status', async () => {
    const user = person(5);
    await openProfile(user);

    await expect
      .element(page.getByTestId('user-display-name'))
      .toHaveTextContent(user.displayName ?? '');
    await expect
      .element(page.getByTestId('user-online-status'))
      .not.toBeInTheDocument();
  });
});
