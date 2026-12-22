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
import { ReactNode } from 'react';
import { Socket } from 'socket.io-client';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { WebSocketContext } from '../../../context/WebSocketProvider/WebSocketProvider';
import { Team, TeamType } from '../../../generated/entity/teams/team';
import {
  csvOf,
  ENTITY_CREATED,
  FakePushSocket,
  pushSocket,
  serveCsvExport,
  serveCsvImport,
} from '../fixtures/csvImport';
import { ADMIN, servePersona } from '../fixtures/personas';
import { childTeam, ORGANIZATION, serveTeamTree } from '../fixtures/teams';
import { person } from '../fixtures/users';
import { worker } from '../msw';
import {
  renderSettings,
  resetSettingsModalAfterEach,
} from '../settings/settingsModal';
import { scaled, suiteTimeout } from '../timeouts';

resetSettingsModalAfterEach();

const SALES = childTeam('pw_sales', TeamType.Department, ORGANIZATION, 1);
const MARKETING = childTeam(
  'pw_marketing',
  TeamType.Department,
  ORGANIZATION,
  2
);
const EMEA = childTeam('pw_emea', TeamType.Group, SALES, 3);
const TEAM_HEADER = [
  'name*',
  'displayName',
  'description',
  'teamType*',
  'parents*',
  'Owner',
  'isJoinable',
  'defaultRoles',
  'policies',
];

const header = () => page.getByTestId('profile-content-header');
const subTeams = () => page.getByTestId('sub-teams-table');

/** The app's push socket, which carries the CSV job frames. */
const withSocket = (socket: FakePushSocket) => (app: ReactNode) =>
  (
    <WebSocketContext.Provider value={{ socket: socket as unknown as Socket }}>
      {app}
    </WebSocketContext.Provider>
  );

const openTeam = async (fqn = 'Organization', socket = pushSocket()) => {
  servePersona(ADMIN);
  await renderSettings(`members/teams/${fqn}`, ADMIN.user, {
    wrap: withSocket(socket),
  });

  await expect
    .element(page.getByTestId('team-detail'), { timeout: scaled(30_000) })
    .toBeVisible();
};

/** The team search index, recording every query. */
const serveTeamSearch = (teams: Team[]) => {
  const queries: URL[] = [];
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      if (url.searchParams.get('index') !== 'team') {
        return undefined;
      }
      queries.push(url);
      const term = (url.searchParams.get('q') ?? '').replaceAll('*', '');
      const hits = teams.filter((t) => t.name.includes(term));

      return HttpResponse.json({
        hits: {
          total: { value: hits.length, relation: 'eq' },
          hits: hits.map((t, i) => ({
            _index: 'team',
            _id: String(i),
            _source: t,
          })),
        },
        aggregations: {},
      });
    })
  );

  return queries;
};

const openMenu = async () => {
  await userEvent.click(header().getByRole('button', { name: 'Open menu' }));
};

describe('Profile › Members › team detail', suiteTimeout(240_000), () => {
  test('the Organization shows its info widgets, user count and sub-teams', async () => {
    serveTeamTree([SALES]);
    await openTeam();

    await expect.element(page.getByTestId('team-info-widgets')).toBeVisible();
    await expect.element(page.getByTestId('team-user-count')).toBeVisible();
    await expect.element(subTeams()).toBeVisible();
    await expect
      .element(page.getByTestId(`team-link-${SALES.name}`))
      .toBeVisible();
  });

  test('searching the sub-teams asks the team index for children of this team only', async () => {
    serveTeamTree([SALES, MARKETING]);
    const queries = serveTeamSearch([SALES, MARKETING]);
    await openTeam();
    const search = page.getByTestId('team-detail').getByTestId('searchbar');

    await expect
      .element(page.getByTestId(`team-link-${MARKETING.name}`))
      .toBeVisible();

    await userEvent.fill(search, SALES.name);

    await expect
      .element(page.getByTestId(`team-link-${MARKETING.name}`))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId(`team-link-${SALES.name}`))
      .toBeVisible();

    const sent = queries.at(-1);

    expect(sent?.searchParams.get('q')).toBe(`*${SALES.name}*`);
    expect(sent?.searchParams.get('query_filter')).toContain(ORGANIZATION.id);

    await userEvent.fill(search, 'non-existent-team-xyz');

    await expect
      .element(page.getByTestId(`team-link-${SALES.name}`))
      .not.toBeInTheDocument();

    await userEvent.clear(search);

    await expect
      .element(page.getByTestId(`team-link-${MARKETING.name}`))
      .toBeVisible();
    await expect
      .element(page.getByTestId(`team-link-${SALES.name}`))
      .toBeVisible();
  });

  test('the user count shows how many users the team has', async () => {
    const member = person(1);
    const group = {
      ...childTeam('pw_group', TeamType.Group, ORGANIZATION, 4),
      users: [{ id: member.id, type: 'user', name: member.name }],
      userCount: 1,
    };
    serveTeamTree([group], { members: [member] });
    await openTeam(group.name);

    await expect
      .element(page.getByTestId('team-user-count'))
      .toHaveTextContent('1');
  });

  test('a sub-team shows the asset count the team asset counts report', async () => {
    serveTeamTree([SALES, EMEA], {
      assetCounts: { [EMEA.fullyQualifiedName ?? '']: 1 },
    });
    await openTeam(SALES.name);

    await expect
      .element(page.getByTestId(`team-asset-count-${EMEA.name}`))
      .toHaveTextContent('1');
  });

  test('a child team opens, and the breadcrumb leads back to the Organization', async () => {
    serveTeamTree([SALES]);
    await openTeam();

    await userEvent.click(page.getByTestId(`team-link-${SALES.name}`));

    await expect
      .element(header().getByRole('link', { name: 'Organization' }))
      .toBeVisible();
    expect(location.hash).toBe(`#members/teams/${SALES.name}`);

    await userEvent.click(header().getByRole('link', { name: 'Organization' }));

    await expect
      .element(page.getByTestId(`team-link-${SALES.name}`))
      .toBeVisible();
    // The Organization is the Teams card's own view.
    expect(location.hash).toBe('#members/teams');
  });

  test('exporting the Organization starts a CSV export job for it', async () => {
    const socket = pushSocket();
    serveTeamTree([SALES]);
    const exports = serveCsvExport(socket, () => csvOf(TEAM_HEADER));
    worker.use(http.get('/api/v1/csvAsyncJobs', () => HttpResponse.json([])));
    await openTeam('Organization', socket);

    await openMenu();
    await userEvent.click(page.getByTestId('export-team'));

    await expect.poll(() => exports.length).toBe(1);
    expect(exports[0].pathname).toBe(
      '/api/v1/teams/name/Organization/exportAsync'
    );
  });

  test('importing teams previews the uploaded CSV as a dry run', async () => {
    const socket = pushSocket();
    serveTeamTree([SALES]);
    const imports = serveCsvImport(TEAM_HEADER, () => ENTITY_CREATED, socket);
    await openTeam(SALES.name, socket);

    await openMenu();
    await userEvent.click(page.getByTestId('import-team'));

    await expect
      .element(page.getByTestId('members-import-container'))
      .toBeVisible();

    const csv = csvOf(TEAM_HEADER, [
      [
        'pw_imported',
        'Imported Team',
        'desc',
        'Group',
        SALES.name,
        '',
        'true',
        '',
        '',
      ],
    ]);
    await userEvent.upload(
      page.getByTestId('members-import-input'),
      new File([csv], 'teams.csv', { type: 'text/csv' })
    );
    await userEvent.click(page.getByTestId('next-preview'));

    await expect.element(page.getByTestId('confirm-import')).toBeVisible();
    expect(imports.requests).toHaveLength(1);
    expect(imports.requests[0]).toMatchObject({
      path: `/api/v1/teams/name/${SALES.name}/importAsync`,
      dryRun: true,
    });
    expect(imports.requests[0].rows[1][0]).toBe('pw_imported');
  });
});
