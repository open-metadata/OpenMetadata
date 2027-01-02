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
import { http, HttpResponse } from 'msw';
import { Route, Routes } from 'react-router-dom';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CreateBot } from '../../../../../../generated/api/createBot';
import { CreateUser } from '../../../../../../generated/api/teams/createUser';
// Registers the getByCSS locator for the current breadcrumb.
import '../../../../../../test/browser/entity-matrix/entityMatrix';
import {
  botRecord,
  INGESTION_BOT,
  serveBots,
} from '../../../../../../test/browser/fixtures/bots';
import { ADMIN_USER } from '../../../../../../test/browser/fixtures/user';
import { worker } from '../../../../../../test/browser/msw';
import { renderApp } from '../../../../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../../../../test/browser/timeouts';
import ProfilePage from '../../ProfilePage';

// The toast queue is module state: a toast left over from one test would
// cover the next one's targets.
afterEach(() => {
  toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
});

const PW_BOT = botRecord('pw-bot', 2, { description: 'PW bot description' });
const DELETED_BOT = botRecord('pw-deleted-bot', 3, { deleted: true });

const renderBotsPanel = async (url: string, bot = PW_BOT) => {
  const server = serveBots([INGESTION_BOT, bot, DELETED_BOT]);
  // ProfilePage loads the signed-in user's own profile.
  worker.use(
    http.get('/api/v1/users/loggedInUser', () => HttpResponse.json(ADMIN_USER))
  );
  // ProfilePage is what the AI-mode user menu opens; mount it on its own
  // with the app's providers instead of booting AI mode.
  await renderApp(url, undefined, {
    router: (
      <Routes>
        <Route element={<ProfilePage />} path="*" />
      </Routes>
    ),
    wrap: (app) => (
      <>
        <ToastProvider />
        {app}
      </>
    ),
  });

  return server;
};

const mountBotsPanel = async () => {
  const server = await renderBotsPanel('/#bots');

  await expect
    .element(page.getByTestId('bot-link-pw-bot'), { timeout: scaled(60_000) })
    .toBeVisible();

  return server;
};

const openPwBot = async () => {
  const server = await mountBotsPanel();
  await userEvent.click(page.getByTestId('bot-link-pw-bot'));

  await expect
    .element(page.getByTestId('bot-detail-container'), {
      timeout: scaled(30_000),
    })
    .toBeVisible();

  return server;
};

describe('Profile › Bots panel', suiteTimeout(150_000), () => {
  test('shows the fetched bot name in the title and breadcrumb on a deep link', async () => {
    const displayName = 'PW Automation Bot';
    await renderBotsPanel(
      '/#bots/pw-bot',
      botRecord('pw-bot', 2, { displayName })
    );

    const header = page.getByTestId('profile-content-header');

    await expect
      .element(page.getByTestId('bot-detail-container'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    for (const label of [
      header.getByTestId('profile-content-header-title'),
      header.getByCSS('[aria-current="page"]'),
    ]) {
      await expect.element(label).toBeVisible();
      await expect.element(label).toHaveTextContent(/^PW Automation Bot$/);
    }
  });

  test('the system ingestion bot cannot be deleted', async () => {
    await mountBotsPanel();

    await expect
      .element(page.getByTestId('bot-delete-ingestion-bot'))
      .toBeDisabled();
    await expect.element(page.getByTestId('bot-delete-pw-bot')).toBeEnabled();
  });

  test('searches bots by name, and by email through the user index', async () => {
    const server = await mountBotsPanel();
    const searchbar = page.getByTestId('searchbar').getByRole('textbox');
    const ingestionLink = page.getByTestId('bot-link-ingestion-bot');

    // The email matches only through the user index; the name also matches
    // the panel's own bot list.
    for (const term of ['pw-bot', PW_BOT.user.email]) {
      await userEvent.clear(searchbar);

      await expect.element(ingestionLink).toBeVisible();

      const before = server.searchCalls.length;
      await userEvent.fill(searchbar, term);

      await expect.poll(() => server.searchCalls.length).toBe(before + 1);
      await expect.element(ingestionLink).not.toBeInTheDocument();
      await expect.element(page.getByTestId('bot-link-pw-bot')).toBeVisible();
    }

    const last = server.searchCalls.at(-1);
    const filter = JSON.parse(last?.searchParams.get('query_filter') ?? '{}');

    expect(last?.searchParams.get('index')).toContain('user');
    expect(filter.query.bool.must).toEqual([{ term: { isBot: true } }]);
    expect(
      filter.query.bool.should.map(
        (clause: { wildcard: object }) => Object.keys(clause.wildcard)[0]
      )
    ).toEqual([
      'name.keyword',
      'displayName.keyword',
      'fullyQualifiedName.keyword',
      'email.keyword',
    ]);
  });

  test('the Show Deleted toggle lists soft-deleted bots and restores one', async () => {
    const server = await mountBotsPanel();

    await expect
      .element(page.getByTestId('bot-link-pw-deleted-bot'))
      .not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('switch-deleted'));

    await expect
      .element(page.getByTestId('bot-link-pw-deleted-bot'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('bot-link-pw-bot'))
      .not.toBeInTheDocument();
    expect(server.listCalls.at(-1)?.searchParams.get('include')).toBe(
      'deleted'
    );

    await userEvent.click(page.getByTestId('bot-restore-pw-deleted-bot'));
    const popover = page.getByTestId('restore-bot-popover');

    await expect.element(popover).toBeVisible();

    await userEvent.click(popover.getByRole('button', { name: 'Restore' }));

    await expect.poll(() => server.restores).toEqual([DELETED_BOT.bot.id]);
    await expect
      .element(page.getByTestId('bot-link-pw-deleted-bot'))
      .not.toBeInTheDocument();
  });

  test('asks for confirmation before revoking a bot token', async () => {
    const server = await openPwBot();
    const revoke = page.getByTestId('revoke-button');
    const popover = page.getByTestId('revoke-token-popover');

    await userEvent.click(revoke);

    await expect
      .element(popover)
      .toHaveTextContent(
        'Are you sure you want to revoke access for JWT Token?'
      );

    await userEvent.click(popover.getByRole('button', { name: 'Cancel' }));

    await expect.element(popover).not.toBeInTheDocument();
    expect(server.revokes).toEqual([]);

    await userEvent.click(revoke);
    await userEvent.click(
      popover.getByRole('button', { name: 'Revoke Token' })
    );

    await expect.poll(() => server.revokes).toEqual([PW_BOT.user.id]);
    await expect.element(page.getByTestId('auth-mechanism')).toBeVisible();
  });

  test('creates a bot user and then the bot from the Add Bot form', async () => {
    const server = await mountBotsPanel();
    const users: CreateUser[] = [];
    const bots: CreateBot[] = [];
    worker.use(
      http.put('/api/v1/users', async ({ request }) => {
        const body = (await request.json()) as CreateUser;
        users.push(body);

        return HttpResponse.json(botRecord(body.name, 4).user);
      }),
      http.post('/api/v1/bots', async ({ request }) => {
        const body = (await request.json()) as CreateBot;
        bots.push(body);
        const created = botRecord(body.name, 4, {
          displayName: body.displayName,
        });
        server.records.push(created);

        return HttpResponse.json(created.bot, { status: 201 });
      })
    );

    await userEvent.click(page.getByTestId('add-bot'));

    await expect.element(page.getByTestId('bot-add-form')).toBeVisible();

    await userEvent.fill(
      page.getByTestId('email').getByRole('textbox'),
      'pw-form-bot@test.com'
    );
    await userEvent.fill(
      page.getByTestId('displayName').getByRole('textbox'),
      'PW Form Bot'
    );
    await userEvent.click(page.getByTestId('token-expiry').getByRole('button'));
    await userEvent.click(
      page.getByRole('option', { name: '1 hour', exact: true })
    );
    await userEvent.click(page.getByTestId('submit-btn'));

    await expect
      .element(page.getByTestId('bot-link-PW Form Bot'), {
        timeout: scaled(30_000),
      })
      .toBeVisible();

    expect(users).toEqual([
      expect.objectContaining({
        email: 'pw-form-bot@test.com',
        name: 'pw-form-bot',
        botName: 'pw-form-bot',
        displayName: 'PW Form Bot',
        isBot: true,
        authenticationMechanism: {
          authType: 'JWT',
          config: { JWTTokenExpiry: 'OneHour' },
        },
      }),
    ]);
    expect(bots).toEqual([
      expect.objectContaining({
        botUser: 'pw-form-bot',
        name: 'pw-form-bot',
        displayName: 'PW Form Bot',
      }),
    ]);
  });

  test('shows the bot detail with its token and an editable description', async () => {
    await openPwBot();

    await expect.element(page.getByTestId('token-section')).toBeVisible();
    await expect.element(page.getByTestId('revoke-button')).toBeVisible();

    await userEvent.click(page.getByTestId('edit-description-btn'));

    await expect
      .element(page.getByTestId('edit-description-modal'))
      .toBeVisible();
  });
});
