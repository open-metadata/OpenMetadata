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
 * Custom properties of teams and users, which live under Settings rather
 * than Explore, from playwright/e2e/Features/TeamUserCustomProperties.spec.ts:
 * both are listed as custom-property entities, and a string value set on a
 * team's or a user's Custom Properties tab is sent as its `extension` and
 * shown back. Defining and deleting a property is the same settings page for
 * every entity (customPropertySettings.contract.tsx). Real pages; only the
 * network is mocked.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { TeamType } from '../../../generated/entity/teams/team';
import { customProperty, serveEntityType } from '../fixtures/customProperties';
import { ADMIN, servePersona } from '../fixtures/personas';
import { childTeam, serveTeamTree } from '../fixtures/teams';
import { person, serveUsers } from '../fixtures/users';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { expectCardShows, setValue } from './customPropertyEditors';

const VALUE = 'cost-centre-42';
const card = (name: string) => page.getByTestId(`custom-property-${name}-card`);

/** Opens the page's Custom Properties tab and sets `VALUE` on `name`'s card. */
const setOnTab = async (name: string) => {
  const property = customProperty('string', name);
  await userEvent.click(page.getByTestId('custom_properties'));
  await setValue(card(name), property, VALUE);
};

describe('Team and user custom properties', suiteTimeout(120_000), () => {
  test.each([
    ['teams', 'team'],
    ['users', 'user'],
  ])(
    'Settings lists %s as a custom-property entity',
    async (path, entityType) => {
      serveEntityType(entityType, [customProperty('string', 'cpListed')]);
      await renderApp(`/settings/customProperties/${path}`);

      await expect
        .element(page.getByTestId('add-field-button'), {
          timeout: scaled(90_000),
        })
        .toBeVisible();
      await expect
        .element(page.getByCSS('[data-row-key="cpListed"]'))
        .toBeVisible();
    }
  );

  test('sets and reads a string custom property on a team', async () => {
    const team = childTeam('pw_cp_team', TeamType.Group, undefined, 7);
    serveEntityType('team', [customProperty('string', 'cpTeam')]);
    servePersona(ADMIN);
    const teams = serveTeamTree([team]);
    await renderApp(`/settings/members/teams/${team.name}`, ADMIN.user);

    await expect
      .element(page.getByTestId('custom_properties'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    await setOnTab('cpTeam');

    await expect.poll(() => teams.patches.length).toBe(1);
    expect(teams.current(team.name)?.extension).toEqual({ cpTeam: VALUE });

    await expectCardShows(card('cpTeam'), 'string', VALUE);
  });

  test('sets and reads a string custom property on a user', async () => {
    const user = person(7);
    serveEntityType('user', [customProperty('string', 'cpUser')]);
    servePersona(ADMIN);
    const users = serveUsers([user, ADMIN.user]);
    await renderApp(`/users/${user.name}`, ADMIN.user);

    await expect
      .element(page.getByTestId('user-display-name'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    await setOnTab('cpUser');

    await expect.poll(() => users.patches.length).toBe(1);
    expect(users.current(user.name)?.extension).toEqual({ cpUser: VALUE });

    await expectCardShows(card('cpUser'), 'string', VALUE);
  });
});
