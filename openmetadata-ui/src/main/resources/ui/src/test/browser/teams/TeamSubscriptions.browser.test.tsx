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
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { MASKED_PASSWORD_VALUE } from '../../../constants/Secrets.constants';
import { Team } from '../../../generated/entity/teams/team';
import { User } from '../../../generated/entity/teams/user';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import {
  ADMIN,
  DATA_CONSUMER,
  DATA_STEWARD,
  Persona,
  servePersona,
} from '../fixtures/personas';
import { serveTeam, team } from '../fixtures/teams';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const section = () => page.getByTestId('teams-subscription');
const editButton = () => page.getByTestId('edit-team-subscription');
const modal = () => page.getByTestId('subscription-modal');
const endpoint = () => modal().getByCSS('#endpoint');
const confirm = () => page.getByRole('button', { name: 'Confirm' });

const mountTeam = async (stored: Team = team(), persona: Persona = ADMIN) => {
  servePersona(persona, () => stored);
  const server = serveTeam(stored);
  await renderApp('/settings/members/teams/pw_team', persona.user);

  await expect.element(section(), { timeout: scaled(60_000) }).toBeVisible();

  return server;
};

const openModal = async () => {
  await userEvent.click(editButton());

  await expect.element(modal()).toBeVisible();
};

const selectWebhook = async (label: string) => {
  await userEvent.click(modal().getByRole('button', { name: /Webhook/ }));
  await userEvent.click(page.getByRole('option', { name: label, exact: true }));

  await expect
    .element(modal().getByRole('button', { name: /Webhook/ }))
    .toHaveTextContent(label);
};

const subscriptionOf = (stored: Team) => stored.profile?.subscription;

describe('Team details › subscription', suiteTimeout(150_000), () => {
  test('shows None until a subscription is configured', async () => {
    await mountTeam();

    await expect
      .element(page.getByTestId('subscription-no-data'))
      .toHaveTextContent('None');
  });

  test('cancelling the modal sends nothing', async () => {
    const server = await mountTeam();
    await openModal();
    await userEvent.click(page.getByRole('button', { name: 'Cancel' }));

    await expect.element(modal()).not.toBeInTheDocument();

    await networkIdle();

    expect(server.patches).toEqual([]);
  });

  test.each([
    ['MS Teams', 'msTeams', 'https://outlook.office.com/webhook/pw'],
    ['Slack', 'slack', 'https://hooks.slack.com/services/pw'],
    ['G Chat', 'gChat', 'https://chat.googleapis.com/v1/spaces/pw'],
    ['Webhook', 'generic', 'https://example.com/webhook/pw'],
  ])(
    'saves a %s webhook and shows its icon, not the endpoint',
    async (label, key, url) => {
      const server = await mountTeam();
      await openModal();
      await selectWebhook(label);
      await userEvent.fill(endpoint(), url);
      await userEvent.click(confirm());

      await expect.element(page.getByTestId(`${key}-icon`)).toBeVisible();
      await expect.element(modal()).not.toBeInTheDocument();

      expect(subscriptionOf(server.current())).toEqual({
        [key]: { endpoint: url },
      });
      // The endpoint is a secret the server masks, so the page never links it.
      expect(document.querySelector(`a[href="${url}"]`)).toBeNull();
    }
  );

  test.each([
    ['an invalid URL', 'invalid-url', 'Endpoint should be valid URL.'],
    ['no endpoint', '', 'Endpoint are required'],
  ])('rejects %s without saving', async (_, value, error) => {
    const server = await mountTeam();
    await openModal();
    await selectWebhook('Slack');
    if (value) {
      await userEvent.fill(endpoint(), value);
    }
    await userEvent.click(confirm());

    await expect.element(modal().getByText(error)).toBeVisible();

    await networkIdle();

    expect(server.patches).toEqual([]);
  });

  test('disables the endpoint while the webhook is None', async () => {
    await mountTeam();
    await openModal();

    await expect.element(endpoint()).toBeDisabled();

    await selectWebhook('Slack');

    await expect.element(endpoint()).toBeEnabled();

    await selectWebhook('None');

    await expect.element(endpoint()).toBeDisabled();
  });

  test('switching the webhook type clears the masked endpoint and saves the new one', async () => {
    const url = 'https://example.com/webhook/updated';
    const server = await mountTeam(
      team({
        profile: {
          subscription: { msTeams: { endpoint: MASKED_PASSWORD_VALUE } },
        },
      })
    );

    await expect.element(page.getByTestId('msTeams-icon')).toBeVisible();

    await openModal();

    await expect.element(endpoint()).toHaveValue(MASKED_PASSWORD_VALUE);

    await selectWebhook('Webhook');

    await expect.element(endpoint()).toHaveValue('');

    await userEvent.fill(endpoint(), url);
    await userEvent.click(confirm());

    await expect.element(page.getByTestId('generic-icon')).toBeVisible();
    await expect
      .element(page.getByTestId('msTeams-icon'))
      .not.toBeInTheDocument();

    expect(subscriptionOf(server.current())).toEqual({
      generic: { endpoint: url },
    });
  });

  test('selecting None removes the subscription', async () => {
    const server = await mountTeam(
      team({
        profile: {
          subscription: { slack: { endpoint: MASKED_PASSWORD_VALUE } },
        },
      })
    );
    await openModal();
    await selectWebhook('None');
    await userEvent.click(confirm());

    await expect
      .element(page.getByTestId('subscription-no-data'))
      .toHaveTextContent('None');
    await expect
      .element(page.getByTestId('slack-icon'))
      .not.toBeInTheDocument();

    expect(subscriptionOf(server.current())).toBeUndefined();
  });
});

const ownedBy = (user: User) =>
  team({
    owners: [
      {
        id: user.id,
        type: 'user',
        name: user.name,
        fullyQualifiedName: user.fullyQualifiedName,
      },
    ],
  });

const withMember = (user: User) =>
  team({
    users: [
      {
        id: user.id,
        type: 'user',
        name: user.name,
        fullyQualifiedName: user.fullyQualifiedName,
      },
    ],
    userCount: 1,
  });

describe(
  'Team details › subscription permissions',
  suiteTimeout(150_000),
  () => {
    test.each([
      ['an admin', ADMIN, team()],
      ['the team owner', DATA_CONSUMER, ownedBy(DATA_CONSUMER.user)],
    ])('%s can edit the subscription', async (_, persona, stored) => {
      await mountTeam(stored, persona);

      await expect.element(editButton()).toBeVisible();
    });

    test.each([
      [
        'a member who does not own the team',
        DATA_CONSUMER,
        withMember(DATA_CONSUMER.user),
      ],
      ['a data consumer', DATA_CONSUMER, team()],
      ['a data steward', DATA_STEWARD, team()],
    ])('%s sees the subscription read-only', async (_, persona, stored) => {
      await mountTeam(stored, persona);

      await expect.element(section()).toBeVisible();
      await expect.element(editButton()).not.toBeInTheDocument();
    });
  }
);
