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
import { DateTime } from 'luxon';
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { LimitBanner } from '../../components/common/LimitBanner/LimitBanner';
import { useLimitStore } from '../../context/LimitsProvider/useLimitsStore';
import { CreateBot } from '../../generated/api/createBot';
import { CreateUser } from '../../generated/api/teams/createUser';
import { Bot } from '../../generated/entity/bot';
import { LimitConfig } from '../../interface/platform/limits.interface';
import { saveDescription } from '../../test/browser/entity-matrix/entityMatrix';
import {
  botRecord,
  BotServer,
  INGESTION_BOT,
  serveBots,
} from '../../test/browser/fixtures/bots';
import { many, named } from '../../test/browser/fixtures/entities';
import { worker } from '../../test/browser/msw';
import { describePaginatedList } from '../../test/browser/paginationContract';
import { renderApp } from '../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../test/browser/timeouts';

const bots: Bot[] = many(40, (i) => ({
  ...named('bot', i),
  botUser: { id: named('bot-user', i).id, type: 'user' },
}));

describePaginatedList({
  name: 'Settings › Bots',
  route: '/settings/bots',
  listPath: '/api/v1/bots',
  items: bots,
  itemLabel: (b) => b.displayName ?? b.name,
  // BotListV1 also loads up to BOT_SEARCH_PAGE_SIZE bots once for its search map.
  isPageRequest: (url) => url.searchParams.get('limit') !== '100',
});

const LIMITS_ON: LimitConfig = {
  enable: true,
  limits: {
    config: {
      version: 'test',
      plan: 'FREE',
      installationType: 'test',
      deployment: 'test',
      companyName: 'test',
      domain: 'test',
      instances: 1,
      featureLimits: [],
    },
  },
};

const botLimit = (currentCount: number) => ({
  featureLimitStatuses: [
    {
      name: 'bot',
      limitReached: false,
      currentCount,
      configuredLimit: {
        name: 'bot',
        maxVersions: 0,
        disableFields: [],
        limits: { softLimit: 8, hardLimit: 10 },
      },
    },
  ],
});

// GitHub issue 32676: the banner kept the pre-delete count until the page unmounted.
describe('Settings › Bots › plan limit banner', () => {
  afterEach(() => {
    useLimitStore.setState(useLimitStore.getInitialState(), true);
  });

  test(
    'clears the banner once deleting a bot brings usage back under the limit',
    async () => {
      let stored = bots.slice(0, 8);
      const limitCalls: string[] = [];
      worker.use(
        http.get('/api/v1/bots', () =>
          HttpResponse.json({
            data: stored,
            paging: { total: stored.length },
          })
        ),
        http.delete('/api/v1/bots/:id', ({ params }) => {
          stored = stored.filter((b) => b.id !== params.id);

          return HttpResponse.json({ version: 0.2 });
        }),
        http.get('/api/v1/limits/features/bot', () => {
          limitCalls.push('bot');

          return HttpResponse.json(botLimit(stored.length));
        })
      );
      // AppContainer loads the limits config and mounts the banner; neither is
      // part of the router renderApp mounts, so do both here.
      useLimitStore.setState({ config: LIMITS_ON });
      await renderApp('/settings/bots', undefined, {
        wrap: (app) => (
          <>
            <LimitBanner />
            {app}
          </>
        ),
      });

      const banner = page.getByText(/8\/10 \(FREE, 80%\)/);

      await expect.element(banner, { timeout: scaled(60_000) }).toBeVisible();

      await userEvent.click(page.getByTestId(`bot-delete-${stored[0].name}`));
      await userEvent.click(page.getByTestId('confirm-button'));

      await expect.poll(() => limitCalls.length).toBe(2);
      await expect.element(page.getByText('PW bot 01')).not.toBeInTheDocument();
      await expect
        .poll(() =>
          document
            .querySelector('header.pricing-banner')
            ?.hasAttribute('hidden')
        )
        .toBe(true);
      await expect.element(banner).not.toBeInTheDocument();
    },
    scaled(90_000)
  );
});

// The `%` makes the page encode the name in `/bots/<name>` and in
// `/api/v1/bots/name/{fqn}`, as for the Playwright bot it replaces.
const SETTINGS_BOT = botRecord('pw-settings%bot', 2, {
  displayName: 'PW Settings Bot',
  description: 'PW settings bot description',
});

const DAY_MS = 24 * 60 * 60 * 1000;

const openBotsSettings = async () => {
  const server = serveBots([INGESTION_BOT, SETTINGS_BOT]);
  // The app's toast host (AppContainer) is outside the router renderApp mounts.
  await renderApp('/settings/bots', undefined, {
    wrap: (app) => (
      <>
        <ToastProvider />
        {app}
      </>
    ),
  });

  await expect
    .element(page.getByTestId('bot-link-PW Settings Bot'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  return server;
};

const openBotDetails = async () => {
  const server = await openBotsSettings();
  await userEvent.click(page.getByTestId('bot-link-PW Settings Bot'));

  await expect
    .element(page.getByTestId('revoke-button'), { timeout: scaled(30_000) })
    .toBeVisible();

  return server;
};

const revokeToken = async (server: BotServer) => {
  const before = server.revokes.length;
  await userEvent.click(page.getByTestId('revoke-button'));

  await expect
    .element(page.getByTestId('body-text'))
    .toHaveTextContent('Are you sure you want to revoke access for JWT Token?');

  await userEvent.click(page.getByTestId('save-button'));

  await expect.poll(() => server.revokes.length).toBe(before + 1);
  await expect.element(page.getByTestId('save-edit')).toBeVisible();
};

const generateToken = async (expiry: string) => {
  await userEvent.click(page.getByTestId('token-expiry'));
  await userEvent.click(
    page.getByRole('option', { name: expiry, exact: true })
  );
  await userEvent.click(page.getByTestId('save-edit'));

  await expect.element(page.getByTestId('revoke-button')).toBeVisible();
};

describe('Settings › Bots', suiteTimeout(150_000), () => {
  afterEach(() => {
    toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
  });

  test('the system ingestion bot cannot be deleted', async () => {
    await openBotsSettings();

    await expect
      .element(page.getByTestId('bot-delete-ingestion-bot'))
      .toBeDisabled();
    await expect
      .element(page.getByTestId(`bot-delete-${SETTINGS_BOT.bot.name}`))
      .toBeEnabled();
  });

  test('creates a bot from the Add Bot page', async () => {
    const server = await openBotsSettings();
    const users: CreateUser[] = [];
    const bots: CreateBot[] = [];
    worker.use(
      http.get('/api/v1/users/generateRandomPwd', () =>
        HttpResponse.json('pw-random-Pwd-1')
      ),
      http.put('/api/v1/users', async ({ request }) => {
        const body = (await request.json()) as CreateUser;
        users.push(body);
        const created = botRecord(body.name, 3, {
          displayName: body.displayName,
          description: body.description,
        });

        return HttpResponse.json({ ...created.user, ...body });
      }),
      http.post('/api/v1/bots', async ({ request }) => {
        const body = (await request.json()) as CreateBot;
        bots.push(body);
        const created = botRecord(body.name, 3, {
          displayName: body.displayName,
          description: body.description,
        });
        server.records.push(created);

        return HttpResponse.json(created.bot, { status: 201 });
      })
    );

    await userEvent.click(page.getByTestId('add-bot'));
    await userEvent.fill(
      page.getByTestId('email'),
      'pw-new-bot@open-metadata.org'
    );
    await userEvent.fill(page.getByTestId('displayName'), 'PW New Bot');
    await userEvent.click(page.getByTestId('token-expiry'));
    await userEvent.click(
      page.getByRole('option', { name: '1 hour', exact: true })
    );
    await userEvent.click(
      page.getByCSS('.om-block-editor[contenteditable="true"]')
    );
    await userEvent.keyboard('PW new bot description');
    await userEvent.click(page.getByTestId('save-user'));

    await expect
      .element(page.getByTestId('bot-link-PW New Bot'), {
        timeout: scaled(30_000),
      })
      .toBeVisible();
    await expect
      .element(page.getByText('Bot created successfully.'))
      .toBeVisible();

    expect(users).toHaveLength(1);
    expect(users[0]).toMatchObject({
      email: 'pw-new-bot@open-metadata.org',
      name: 'pw-new-bot',
      botName: 'pw-new-bot',
      displayName: 'PW New Bot',
      isBot: true,
      authenticationMechanism: {
        authType: 'JWT',
        config: { JWTTokenExpiry: 'OneHour' },
      },
    });
    expect(users[0].description).toContain('PW new bot description');
    expect(bots).toEqual([
      expect.objectContaining({
        botUser: 'pw-new-bot',
        name: 'pw-new-bot',
        displayName: 'PW New Bot',
      }),
    ]);
  });

  test('edits the display name and description from the bot page', async () => {
    const server = await openBotDetails();

    await userEvent.click(page.getByTestId('edit-displayName'));
    await userEvent.fill(page.getByTestId('displayName'), 'PW Renamed Bot');
    await userEvent.click(page.getByTestId('save-displayName'));

    await expect
      .element(page.getByTestId('left-panel').getByText('PW Renamed Bot'))
      .toBeVisible();

    await saveDescription(page.getByTestId('edit-description'), 'PW new text');

    await expect.poll(() => server.patches.length).toBe(2);

    expect(server.patches[0].ops).toEqual([
      { op: 'replace', path: '/displayName', value: 'PW Renamed Bot' },
    ]);
    expect(server.patches[1].ops).toEqual([
      expect.objectContaining({ path: '/description' }),
    ]);

    await userEvent.click(page.getByTestId('breadcrumb-link').first());

    await expect
      .element(page.getByTestId('bot-link-PW Renamed Bot'))
      .toBeVisible();
    await expect.element(page.getByText('PW new text')).toBeVisible();
  });

  test('searches bots by name, display name and email', async () => {
    const server = await openBotsSettings();
    const searchbar = page.getByTestId('searchbar');
    const botLink = page.getByTestId('bot-link-PW Settings Bot');
    const ingestionLink = page.getByTestId('bot-link-ingestion-bot');

    // The email matches only through the user index; the name and display
    // name also match the page's own bot list.
    for (const term of [
      SETTINGS_BOT.bot.name ?? '',
      'PW Settings',
      SETTINGS_BOT.user.email,
    ]) {
      // The table keeps its rows while a search loads, so start each term
      // from the full list: the ingestion row leaving proves this term landed.
      await userEvent.clear(searchbar);

      await expect.element(ingestionLink).toBeVisible();

      const before = server.searchCalls.length;
      await userEvent.fill(searchbar, term);

      await expect.poll(() => server.searchCalls.length).toBe(before + 1);
      await expect.element(ingestionLink).not.toBeInTheDocument();
      await expect.element(botLink).toBeVisible();
    }

    const filter = JSON.parse(
      server.searchCalls.at(-1)?.searchParams.get('query_filter') ?? '{}'
    );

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

    await userEvent.fill(searchbar, 'pw-no-such-bot');

    await expect
      .element(page.getByTestId('search-error-placeholder'))
      .toBeVisible();

    await userEvent.clear(searchbar);

    await expect.element(botLink).toBeVisible();
    await expect.element(ingestionLink).toBeVisible();
  });

  test('regenerating a token sends only the id and expiry, and shows when it expires', async () => {
    const server = await openBotDetails();

    await expect
      .element(page.getByTestId('center-panel'))
      .toHaveTextContent(/(OpenMetadata|Collate) JWT Token/);

    await revokeToken(server);

    expect(server.revokes).toEqual([SETTINGS_BOT.user.id]);

    await generateToken('7 days');

    // PR 25052: the page used to PUT the whole bot user to get a token.
    expect(server.generates).toEqual([
      { id: SETTINGS_BOT.user.id, JWTTokenExpiry: '7' },
    ]);

    for (const days of [1, 30, 60, 90]) {
      await revokeToken(server);
      await generateToken(`${days} day${days > 1 ? 's' : ''}`);

      // Format the instant the server answered, in the browser's own zone as
      // the page does, so a DST change inside the window cannot shift the day.
      const expiresAt = Number(
        server.records.find((r) => r.user.id === SETTINGS_BOT.user.id)?.auth
          .config?.JWTTokenExpiresAt
      );

      expect(expiresAt - Date.now()).toBeGreaterThan((days - 1) * DAY_MS);
      expect(expiresAt - Date.now()).toBeLessThanOrEqual(days * DAY_MS);

      await expect
        .element(page.getByTestId('token-expiry'))
        .toHaveTextContent(
          `Expires on ${DateTime.fromMillis(expiresAt).toFormat(
            "ccc d'th' MMMM, yyyy"
          )}`
        );
    }

    await revokeToken(server);
    await generateToken('Unlimited');

    await expect
      .element(page.getByTestId('token-expiry'))
      .toHaveTextContent('This token has no expiration date.');
    expect(server.generates.at(-1)).toEqual({
      id: SETTINGS_BOT.user.id,
      JWTTokenExpiry: 'Unlimited',
    });
  });

  test('hard-deletes a bot from the list', async () => {
    const server = await openBotsSettings();

    await userEvent.click(
      page.getByTestId(`bot-delete-${SETTINGS_BOT.bot.name}`)
    );
    await userEvent.click(page.getByTestId('hard-delete'));
    await userEvent.click(page.getByTestId('confirm-button'));

    await expect.element(page.getByText(/deleted successfully!/)).toBeVisible();
    await expect
      .element(page.getByTestId('bot-link-PW Settings Bot'))
      .not.toBeInTheDocument();

    expect(server.deletes).toHaveLength(1);
    expect(server.deletes[0].pathname).toBe(
      `/api/v1/bots/${SETTINGS_BOT.bot.id}`
    );
    expect(server.deletes[0].searchParams.get('hardDelete')).toBe('true');
  });
});
