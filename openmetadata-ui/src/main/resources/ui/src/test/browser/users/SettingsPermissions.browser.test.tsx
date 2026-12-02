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
import { TeamType } from '../../../generated/entity/teams/team';
import {
  ADMIN,
  DATA_CONSUMER,
  DATA_STEWARD,
  Persona,
  servePersona,
} from '../fixtures/personas';
import { serveUsers } from '../fixtures/users';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const ORGANIZATION = {
  id: '0a8f0c1e-0000-4000-8000-0000000003ff',
  name: 'Organization',
  fullyQualifiedName: 'Organization',
  displayName: 'Organization',
  teamType: TeamType.Organization,
};

const CHILD_TEAM = {
  id: '0a8f0c1e-0000-4000-8000-000000000401',
  name: 'pw_department',
  fullyQualifiedName: 'pw_department',
  displayName: 'PW Department',
  teamType: TeamType.Department,
  parents: [{ id: ORGANIZATION.id, type: 'team', name: 'Organization' }],
};

const SERVICES = [
  ['databases', 'databaseServices'],
  ['messaging', 'messagingServices'],
  ['dashboards', 'dashboardServices'],
  ['pipelines', 'pipelineServices'],
  ['mlmodels', 'mlmodelServices'],
  ['storages', 'storageServices'],
] as const;

/** A settings page, what marks it loaded, and the create control it gates. */
const PAGES: { name: string; url: string; loaded: string; create: string }[] = [
  {
    name: 'Teams',
    url: '/settings/members/teams/Organization',
    loaded: 'team-hierarchy-table',
    create: 'add-team',
  },
  {
    name: 'Users',
    url: '/settings/members/users',
    loaded: 'searchbar',
    create: 'add-user',
  },
  {
    name: 'Admins',
    url: '/settings/members/admins',
    loaded: 'searchbar',
    create: 'add-user',
  },
  ...SERVICES.map(([tab]) => ({
    name: `${tab} services`,
    url: `/settings/services/${tab}`,
    loaded: 'services-container',
    create: 'add-service-button',
  })),
];

const serveSettingsPages = (persona: Persona) => {
  servePersona(persona);
  serveUsers([persona.user]);
  worker.use(
    http.get('/api/v1/teams/name/Organization', () =>
      HttpResponse.json(ORGANIZATION)
    ),
    // One child team, so the page shows its table rather than the empty state.
    http.get('/api/v1/teams', () =>
      HttpResponse.json({ data: [CHILD_TEAM], paging: { total: 1 } })
    ),
    http.get('/api/v1/teams/assets/counts', () => HttpResponse.json({})),
    ...SERVICES.map(([, endpoint]) =>
      http.get(`/api/v1/services/${endpoint}`, () =>
        HttpResponse.json(EMPTY_LIST)
      )
    )
  );
};

describe('Settings › create controls by role', suiteTimeout(150_000), () => {
  for (const settingsPage of PAGES) {
    test(`${settingsPage.name}: an admin can create`, async () => {
      serveSettingsPages(ADMIN);
      await renderApp(settingsPage.url);

      await expect
        .element(page.getByTestId(settingsPage.create), {
          timeout: scaled(60_000),
        })
        .toBeVisible();
    });

    test.each([
      ['a data consumer', DATA_CONSUMER],
      ['a data steward', DATA_STEWARD],
    ])(`${settingsPage.name}: %s cannot create`, async (_, persona) => {
      serveSettingsPages(persona);
      await renderApp(settingsPage.url, persona.user);

      await expect
        .element(page.getByTestId(settingsPage.loaded), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      await networkIdle();

      expect(page.getByTestId(settingsPage.create).query()).toBeNull();
    });
  }
});

describe('Settings › menu by role', suiteTimeout(150_000), () => {
  test.each([
    ['an admin', ADMIN, true],
    ['a data consumer', DATA_CONSUMER, false],
    ['a data steward', DATA_STEWARD, false],
  ])(
    '%s sees Custom Properties and Bots only with the rights to manage them',
    async (_, persona, visible) => {
      serveSettingsPages(persona);
      await renderApp('/settings', persona.user);

      await expect
        .element(page.getByTestId('members'), { timeout: scaled(60_000) })
        .toBeVisible();

      await networkIdle();

      for (const category of ['customProperties', 'bots']) {
        expect(Boolean(page.getByTestId(category).query())).toBe(visible);
      }
    }
  );
});
