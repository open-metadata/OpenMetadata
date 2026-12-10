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
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CreateTeam } from '../../../generated/api/teams/createTeam';
import { Operation } from '../../../generated/entity/policies/policy';
import { Team, TeamType } from '../../../generated/entity/teams/team';
import { User } from '../../../generated/entity/teams/user';
import { getEncodedFqn } from '../../../utils/StringUtils';
import {
  servePickers,
  setUserOwners,
  USERS,
} from '../entity-matrix/entityMatrix';
import { DOMAINS } from '../fixtures/domains';
import { serveSearch } from '../fixtures/paging';
import {
  ADMIN,
  DATA_CONSUMER,
  Persona,
  servePersona,
} from '../fixtures/personas';
import { childTeam, ORGANIZATION, serveTeamTree } from '../fixtures/teams';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const DEPARTMENT = childTeam(
  'pw.department',
  TeamType.Department,
  undefined,
  1
);
const GROUP = childTeam('pw.group', TeamType.Group, DEPARTMENT, 2);

const row = (name: string) => page.getByCSS(`[data-row-key="${name}"]`);

const teamUrl = (team: Team) =>
  `/settings/members/teams/${getEncodedFqn(team.fullyQualifiedName ?? '')}`;

// Every test mounts the app's toast host, and the toast queue is module
// state: a toast left over from one test would cover the next one's targets.
afterEach(() => {
  toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
});

const member = (n: number): User => ({
  id: `0a8f0c1e-0000-4000-8000-0000000005${String(n).padStart(2, '0')}`,
  name: `pw_member_${n}`,
  fullyQualifiedName: `pw_member_${n}`,
  displayName: `PW Member ${n}`,
  email: `pw_member_${n}@open-metadata.org`,
});

const mount = async (
  url: string,
  ready: ReturnType<typeof page.getByTestId>,
  persona: Persona = ADMIN
) => {
  // The app's toast host (AppContainer) is outside the router renderApp mounts.
  await renderApp(url, persona.user, {
    wrap: (app) => (
      <>
        <ToastProvider />
        {app}
      </>
    ),
  });

  await expect.element(ready, { timeout: scaled(60_000) }).toBeVisible();
};

describe('Teams › Organization', suiteTimeout(150_000), () => {
  test('creates a public team from the Add Team form', async () => {
    serveTeamTree([DEPARTMENT]);
    const creates: CreateTeam[] = [];
    worker.use(
      http.post('/api/v1/teams', async ({ request }) => {
        const body = (await request.json()) as CreateTeam;
        creates.push(body);

        return HttpResponse.json({ ...body, id: 'new-team' });
      })
    );
    await mount(
      '/settings/members/teams/Organization',
      page.getByTestId('add-team')
    );
    await userEvent.click(page.getByTestId('add-team'));
    const modal = page.getByTestId('add-team-modal');

    await expect.element(modal).toBeVisible();

    await userEvent.fill(page.getByTestId('name'), 'pw_public_team');
    await userEvent.fill(page.getByTestId('display-name'), 'PW Public Team');
    await userEvent.fill(page.getByTestId('email'), 'pw_public@example.com');
    await userEvent.click(page.getByTestId('isJoinable-switch-button'));
    await userEvent.click(
      modal.getByCSS('.om-block-editor[contenteditable="true"]')
    );
    await userEvent.keyboard('A public team');
    await userEvent.click(modal.getByRole('button', { name: 'Save' }));

    await expect.poll(() => creates.length).toBe(1);

    expect(creates[0]).toMatchObject({
      name: 'pw_public_team',
      displayName: 'PW Public Team',
      email: 'pw_public@example.com',
      isJoinable: true,
    });
  });

  test('searches the child teams of the open team only', async () => {
    serveTeamTree([DEPARTMENT]);
    const searches = serveSearch('team', [
      { ...DEPARTMENT, name: 'pw.team.dot', displayName: 'pw.team.dot' },
    ]);
    await mount('/settings/members/teams/Organization', row(DEPARTMENT.name));
    await userEvent.fill(page.getByTestId('searchbar'), 'pw.team.dot');

    await expect
      .element(page.getByRole('link', { name: 'pw.team.dot' }))
      .toBeVisible();

    const last = searches.at(-1);

    expect(last?.searchParams.get('q')).toBe('*pw.team.dot*');

    const filter = JSON.parse(last?.searchParams.get('query_filter') ?? '{}');

    expect(filter.query.bool.must).toEqual([
      { term: { 'parents.id': ORGANIZATION.id } },
    ]);
    expect(filter.query.bool.must_not).toEqual([
      { term: { 'name.keyword': 'Organization' } },
    ]);
  });

  test('the Deleted toggle lists soft-deleted teams', async () => {
    const deleted = childTeam('pw_deleted', TeamType.Department, undefined, 3);
    serveTeamTree([DEPARTMENT, { ...deleted, deleted: true }]);
    await mount('/settings/members/teams/Organization', row(DEPARTMENT.name));

    await expect.element(row(deleted.name)).not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('show-deleted'));

    await expect.element(row(deleted.name)).toBeVisible();
    await expect.element(row(DEPARTMENT.name)).not.toBeInTheDocument();
  });

  test('shows the asset count of teams whose names need encoding', async () => {
    const names = ['pw%percent', 'pw&amp', 'pw.team.dot', 'pw team space'];
    const teams = names.map((name, i) =>
      childTeam(name, TeamType.Group, undefined, 10 + i)
    );
    serveTeamTree(teams, {
      // The server keys the counts by FQN, and the dotted name is quoted.
      assetCounts: Object.fromEntries(
        teams.map((team, i) => [team.fullyQualifiedName, i + 1])
      ),
    });
    await mount('/settings/members/teams/Organization', row(names[0]));

    for (const [i, name] of names.entries()) {
      await expect
        .element(row(name).getByTestId('team-asset-count'))
        .toHaveTextContent(String(i + 1));
    }
  });
});

describe('Teams › Add Team form', suiteTimeout(150_000), () => {
  const openAddTeam = async (parent?: Team) => {
    serveTeamTree(parent ? [parent] : [DEPARTMENT]);
    const creates: CreateTeam[] = [];
    worker.use(
      http.post('/api/v1/teams', async ({ request }) => {
        creates.push((await request.json()) as CreateTeam);

        return HttpResponse.json({ code: 400 }, { status: 400 });
      })
    );
    const trigger = parent ? 'add-placeholder-button' : 'add-team';
    await mount(
      parent ? teamUrl(parent) : '/settings/members/teams/Organization',
      page.getByTestId(trigger)
    );
    await userEvent.click(page.getByTestId(trigger));

    await expect.element(page.getByTestId('add-team-modal')).toBeVisible();

    return creates;
  };

  test.each([
    [
      'Organization',
      undefined,
      ['BusinessUnit', 'Division', 'Department', 'Group'],
    ],
    [
      'BusinessUnit',
      TeamType.BusinessUnit,
      ['Division', 'Department', 'Group'],
    ],
    ['Division', TeamType.Division, ['Division', 'Department', 'Group']],
    ['Department', TeamType.Department, ['Department', 'Group']],
  ])(
    'under a %s offers only the team types it may hold',
    async (_, parentType, types) => {
      await openAddTeam(
        parentType &&
          childTeam(`pw_parent_${parentType}`, parentType, undefined, 40)
      );
      await userEvent.click(
        page
          .getByTestId('team-selector')
          .getByCSS('button[aria-haspopup="listbox"]')
      );

      await expect
        .poll(() =>
          [...document.querySelectorAll('[role="option"]')].map((o) =>
            o.textContent?.trim()
          )
        )
        .toEqual(types);
    }
  );

  test.each([
    ['an empty name', '', 'Name is required'],
    [
      'a name over 128 characters',
      'name'.repeat(33),
      'Name size must be between 1 and 128',
    ],
  ])('rejects %s without sending it', async (_, value, error) => {
    const creates = await openAddTeam();
    await userEvent.fill(page.getByTestId('name'), 'pw');
    await userEvent.fill(page.getByTestId('name'), value);
    await userEvent.click(
      page.getByTestId('add-team-modal').getByRole('button', { name: 'Save' })
    );

    await expect.element(page.getByText(error, { exact: true })).toBeVisible();

    await networkIdle();

    expect(creates).toEqual([]);
  });
});

describe('Teams › team details', suiteTimeout(150_000), () => {
  test('shows the total user count', async () => {
    serveTeamTree([{ ...DEPARTMENT, userCount: 3 }]);
    await mount(teamUrl(DEPARTMENT), page.getByTestId('team-heading'));

    await expect
      .element(page.getByTestId('team-user-count'))
      .toHaveTextContent('3');
  });

  test('the breadcrumb leads back to a parent with a dot in its name', async () => {
    serveTeamTree([DEPARTMENT, GROUP]);
    await mount(teamUrl(GROUP), page.getByTestId('team-heading'));

    await expect
      .element(page.getByTestId('team-heading'))
      .toHaveTextContent(GROUP.name);

    await userEvent.click(page.getByRole('link', { name: DEPARTMENT.name }));

    await expect
      .element(page.getByTestId('team-heading'))
      .toHaveTextContent(DEPARTMENT.name);
    // The link goes by the parent's quoted FQN, not its bare name.
    await expect
      .poll(currentUrl)
      .toBe('/settings/members/teams/%22pw.department%22');
    await expect.element(row(GROUP.name)).toBeVisible();
  });

  test('hard deleting a team deletes its children too', async () => {
    const server = serveTeamTree([DEPARTMENT, GROUP]);
    await mount(teamUrl(DEPARTMENT), page.getByTestId('team-heading'));
    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('delete-button'));

    await expect.element(page.getByTestId('delete-modal')).toBeVisible();

    await userEvent.click(page.getByTestId('hard-delete'));
    await userEvent.click(page.getByTestId('confirm-button'));

    await expect
      .poll(() => server.deletes)
      .toEqual([
        { name: DEPARTMENT.name, query: '?hardDelete=true&recursive=true' },
      ]);
  });

  test('removes a member from the Users tab', async () => {
    const users = [member(1), member(2)];
    const server = serveTeamTree(
      [
        {
          ...childTeam('pw_members', TeamType.Group, undefined, 4),
          users: users.map((u) => ({ id: u.id, type: 'user', name: u.name })),
          userCount: 2,
        },
      ],
      { members: users }
    );
    await mount(
      '/settings/members/teams/pw_members',
      page.getByTestId('team-heading')
    );
    await userEvent.click(page.getByTestId('users'));

    await expect.element(row(users[0].name)).toBeVisible();

    await userEvent.click(row(users[0].name).getByTestId('remove-user-btn'));
    await userEvent.click(page.getByRole('button', { name: 'Confirm' }));

    await expect.element(row(users[0].name)).not.toBeInTheDocument();
    await expect.element(row(users[1].name)).toBeVisible();

    expect(server.removedMembers).toEqual([users[0].id]);

    await networkIdle();
  });
});

const ownedBy = (team: Team, user: User): Team => ({
  ...team,
  owners: [
    {
      id: user.id,
      type: 'user',
      name: user.name,
      fullyQualifiedName: user.fullyQualifiedName,
    },
  ],
});

const mountAs = async (persona: Persona, stored: Team, others: Team[] = []) => {
  servePersona(persona, () => stored);
  const server = serveTeamTree([stored, ...others], { members: [member(1)] });
  await mount(teamUrl(stored), page.getByTestId('team-heading'), persona);

  return server;
};

/**
 * Sets a domain, adds a user owner and changes the email from the header, and
 * checks each reached the stored team.
 */
const ownerEditsHeader = async (
  server: ReturnType<typeof serveTeamTree>,
  name: string
) => {
  // A team takes several domains, so its picker stages the pick until Apply.
  const node = `tree-node-${DOMAINS[0].fullyQualifiedName}`;
  await userEvent.click(page.getByTestId('add-domain'));
  await userEvent.fill(
    page.getByTestId('domain-selectable-tree-search'),
    DOMAINS[0].name
  );

  // The debounced search replaces the tree with its hits; a click before they
  // land can hit a node that is about to be replaced.
  await expect
    .poll(() =>
      [...document.querySelectorAll('[data-testid^="tree-node-"]')].map((n) =>
        n.getAttribute('data-testid')
      )
    )
    .toEqual([node]);

  await userEvent.click(page.getByTestId(node));
  await userEvent.click(
    page.getByTestId('domain-selectable-tree-popover').getByTestId('update-btn')
  );

  await expect
    .poll(() => server.current(name)?.domains?.map((d) => d.id))
    .toEqual([DOMAINS[0].id]);

  await setUserOwners([USERS[0]], false);

  await expect
    .poll(() => server.current(name)?.owners?.map((o) => o.id))
    .toEqual([DATA_CONSUMER.user.id, USERS[0].id]);

  await userEvent.click(page.getByTestId('edit-email'));
  await userEvent.fill(page.getByTestId('email-input'), 'pw_owner@example.com');
  await userEvent.click(page.getByTestId('save-edit-email'));

  await expect
    .element(page.getByTestId('email-value'))
    .toHaveTextContent('pw_owner@example.com');

  expect(server.current(name)?.email).toBe('pw_owner@example.com');
};

describe('Teams › team details permissions', suiteTimeout(150_000), () => {
  test('a data consumer gets no edit controls on a team with no data', async () => {
    await mountAs(
      DATA_CONSUMER,
      childTeam('pw_empty', TeamType.Group, undefined, 20)
    );

    for (const hidden of [
      'edit-team-name',
      'add-domain',
      'edit-email',
      'edit-team-subscription',
      'manage-button',
    ]) {
      await expect.element(page.getByTestId(hidden)).not.toBeInTheDocument();
    }

    // Only data assets can be claimed, so an unowned team offers no owner edit.
    await expect
      .element(page.getByTestId('edit-owner'))
      .not.toBeInTheDocument();
    await expect.element(page.getByTestId('join-teams')).toBeVisible();

    await expect
      .element(page.getByTestId('add-new-user'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('permission-error-placeholder'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('assets'));

    await expect.element(page.getByText('No assets linked yet')).toBeVisible();
    await expect
      .element(page.getByTestId('add-placeholder-button'))
      .not.toBeInTheDocument();

    for (const tab of ['roles', 'policies']) {
      await userEvent.click(page.getByTestId(tab));

      await expect
        .element(page.getByTestId('permission-error-placeholder'))
        .toBeVisible();
      await expect
        .element(page.getByTestId('add-placeholder-button'))
        .not.toBeInTheDocument();
    }
  });

  test('a data consumer cannot add users, roles or policies to a team with data', async () => {
    const ref = (id: string, type: string, name: string) => ({
      id,
      type,
      name,
      fullyQualifiedName: name,
    });
    await mountAs(DATA_CONSUMER, {
      ...childTeam('pw_full', TeamType.Group, undefined, 21),
      users: [ref(member(1).id, 'user', member(1).name)],
      userCount: 1,
      defaultRoles: [
        ref('0a8f0c1e-0000-4000-8000-000000000601', 'role', 'pw_role'),
      ],
      policies: [
        ref('0a8f0c1e-0000-4000-8000-000000000701', 'policy', 'pw_policy'),
      ],
    });

    await expect.element(row(member(1).name)).toBeVisible();
    await expect
      .element(page.getByTestId('add-new-user'))
      .not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('roles'));

    await expect.element(page.getByText('pw_role')).toBeVisible();
    await expect.element(page.getByTestId('add-role')).not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('policies'));

    await expect.element(page.getByText('pw_policy')).toBeVisible();
    await expect
      .element(page.getByTestId('add-policy'))
      .not.toBeInTheDocument();
  });

  test('a user who does not own the team cannot edit it or add a team', async () => {
    await mountAs(
      DATA_CONSUMER,
      childTeam('pw_not_owned', TeamType.BusinessUnit, undefined, 22)
    );

    // Only data assets can be claimed, so an unowned team offers no owner edit.
    await expect
      .element(page.getByTestId('edit-owner'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('add-placeholder-button'))
      .toBeDisabled();

    for (const hidden of ['manage-button', 'add-domain', 'edit-email']) {
      await expect.element(page.getByTestId(hidden)).not.toBeInTheDocument();
    }
  });

  test.each([TeamType.BusinessUnit, TeamType.Department, TeamType.Division])(
    'the owner of a %s edits its domain, owners and email, and adds a child team',
    async (teamType) => {
      const owned = ownedBy(
        childTeam(`pw_owned_${teamType}`, teamType, undefined, 23),
        DATA_CONSUMER.user
      );
      servePickers();
      const server = await mountAs(DATA_CONSUMER, owned);
      const creates: CreateTeam[] = [];
      worker.use(
        http.post('/api/v1/teams', async ({ request }) => {
          const body = (await request.json()) as CreateTeam;
          creates.push(body);

          return HttpResponse.json({ ...body, id: 'new-team' });
        })
      );

      for (const visible of [
        'manage-button',
        'edit-team-subscription',
        'edit-team-type-icon',
      ]) {
        await expect.element(page.getByTestId(visible)).toBeVisible();
      }

      await ownerEditsHeader(server, owned.name);

      await userEvent.click(page.getByTestId('add-placeholder-button'));
      const modal = page.getByTestId('add-team-modal');

      await expect.element(modal).toBeVisible();

      await userEvent.fill(page.getByTestId('name'), 'pw_child');
      await userEvent.fill(page.getByTestId('display-name'), 'PW Child');
      await userEvent.click(
        modal.getByCSS('.om-block-editor[contenteditable="true"]')
      );
      await userEvent.keyboard('A child team');
      await userEvent.click(modal.getByRole('button', { name: 'Save' }));

      await expect.poll(() => creates.length).toBe(1);

      expect(creates[0]).toMatchObject({
        name: 'pw_child',
        parents: [owned.id],
      });
    }
  );

  test('the owner of a Group edits it and adds a member, but cannot change its type', async () => {
    const owned = ownedBy(
      childTeam('pw_owned_group', TeamType.Group, undefined, 24),
      DATA_CONSUMER.user
    );
    servePickers();
    const server = await mountAs(DATA_CONSUMER, owned);

    await expect
      .element(
        page.getByTestId('team-details-collapse').getByTestId('manage-button')
      )
      .toBeVisible();
    await expect
      .element(page.getByTestId('edit-team-subscription'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('edit-team-type-icon'))
      .not.toBeInTheDocument();

    await ownerEditsHeader(server, owned.name);

    await userEvent.click(page.getByTestId('add-new-user'));
    const option = page
      .getByTestId('selectable-list')
      .getByCSS('.selectable-list-item')
      .filter({ hasText: member(1).displayName });
    await userEvent.click(option);

    await expect.element(option).toHaveClass('active');

    await userEvent.click(page.getByTestId('selectable-list-update-btn'));

    await expect.element(row(member(1).name)).toBeVisible();
    await expect
      .poll(() => server.current(owned.name)?.users?.map((u) => u.id))
      .toEqual([member(1).id]);
  });
});

describe('Teams › members with EditUsers only', suiteTimeout(150_000), () => {
  test('adds members from the empty state and the table, then removes one', async () => {
    const editUsers: Persona = {
      ...DATA_CONSUMER,
      allowedOn: { ...DATA_CONSUMER.allowedOn, team: [Operation.EditUsers] },
    };
    const stored = childTeam('pw_edit_users', TeamType.Group, undefined, 30);
    servePersona(editUsers, () => stored);
    serveTeamTree([stored], { members: [member(1), member(2)] });
    await mount(teamUrl(stored), page.getByTestId('team-heading'), editUsers);

    // Both the empty-state Add and the table header's add open the same list.
    const addMember = async (user: User) => {
      await userEvent.click(page.getByTestId('add-new-user'));
      const option = page
        .getByTestId('selectable-list')
        .getByCSS('.selectable-list-item')
        .filter({ hasText: user.displayName });
      await userEvent.click(option);

      await expect.element(option).toHaveClass('active');

      await userEvent.click(page.getByTestId('selectable-list-update-btn'));

      await expect.element(row(user.name)).toBeVisible();
    };

    await addMember(member(1));
    await addMember(member(2));

    await userEvent.click(row(member(1).name).getByTestId('remove-user-btn'));
    await userEvent.click(page.getByRole('button', { name: 'Confirm' }));

    await expect.element(row(member(1).name)).not.toBeInTheDocument();
    await expect.element(row(member(2).name)).toBeVisible();
  });
});

describe('Teams › assets tab', suiteTimeout(150_000), () => {
  test('opens the summary panel and applies, toggles off and clears the entity type filter', async () => {
    const stored = childTeam('pw_assets', TeamType.Group, undefined, 31);
    const owner = { id: stored.id, type: 'team', name: stored.name };
    const assets = [
      {
        id: '0a8f0c1e-0000-4000-8000-000000000801',
        name: 'pw_orders',
        displayName: 'pw_orders',
        fullyQualifiedName: 'pw_mysql.shop.public.pw_orders',
        entityType: 'table',
        owners: [owner],
        service: { id: 's1', type: 'databaseService', name: 'pw_mysql' },
      },
      {
        id: '0a8f0c1e-0000-4000-8000-000000000802',
        name: 'pw_events',
        displayName: 'pw_events',
        fullyQualifiedName: 'pw_kafka.pw_events',
        entityType: 'topic',
        owners: [owner],
        service: { id: 's2', type: 'messagingService', name: 'pw_kafka' },
      },
    ];
    serveTeamTree([stored]);
    const assetSearches: URL[] = [];
    worker.use(
      http.get('/api/v1/search/query', ({ request }) => {
        const url = new URL(request.url);
        const filter = url.searchParams.get('query_filter') ?? '';
        if (
          url.searchParams.get('index') !== 'all' ||
          !filter.includes(stored.id)
        ) {
          return undefined;
        }
        assetSearches.push(url);
        // The entity type quick filter adds its terms to `must`.
        const must = JSON.stringify(JSON.parse(filter).query.bool.must);
        const hits = assets.filter(
          (a) =>
            !must.includes('"entityType"') || must.includes(`"${a.entityType}"`)
        );

        return HttpResponse.json({
          hits: {
            total: { value: hits.length },
            hits: hits.map((a) => ({
              _index: a.entityType,
              _id: a.id,
              _source: a,
            })),
          },
          aggregations: {
            'sterms#entityType': {
              buckets: assets.map((a) => ({ key: a.entityType, doc_count: 1 })),
            },
          },
        });
      }),
      // The summary panel the tab opens on its first asset.
      http.get('/api/v1/tables/name/:fqn', () => HttpResponse.json(assets[0])),
      http.get('/api/v1/lineage/getPaginationInfo', () =>
        HttpResponse.json({ upstreamDepthInfo: [], downstreamDepthInfo: [] })
      ),
      http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
        HttpResponse.json(EMPTY_LIST)
      )
    );
    await mount(teamUrl(stored), page.getByTestId('team-heading'));
    const tableCard = page.getByTestId(
      `table-data-card_${assets[0].fullyQualifiedName}`
    );
    const topicCard = page.getByTestId(
      `table-data-card_${assets[1].fullyQualifiedName}`
    );
    const chip = page.getByRole('button', { name: 'Entity Type' });
    const toggleFilter = async () => {
      await userEvent.click(page.getByTestId('asset-filter-button'));
      await userEvent.click(
        page.getByRole('menuitemcheckbox', { name: 'Entity Type' })
      );
    };
    const pickTable = async () => {
      await userEvent.click(chip);
      await userEvent.click(
        page.getByTestId('drop-down-menu').getByTestId('table')
      );
      await userEvent.click(page.getByTestId('update-btn'));

      await expect.element(topicCard).not.toBeInTheDocument();
      await expect.element(tableCard).toBeVisible();
    };

    await userEvent.click(page.getByTestId('assets'));

    await expect.element(tableCard).toBeVisible();
    await expect.element(topicCard).toBeVisible();
    // The tab opens the explore summary panel on its first asset; the panel's
    // own behaviour is covered by explore-right-panel/exploreRightPanel.contract.
    await expect
      .element(page.getByCSS('.entity-summary-panel-container'))
      .toHaveTextContent(assets[0].displayName);

    await toggleFilter();
    await pickTable();

    await toggleFilter();

    await expect.element(chip).not.toBeInTheDocument();
    await expect.element(topicCard).toBeVisible();

    await toggleFilter();
    await pickTable();
    await userEvent.click(page.getByText('Clear'));

    await expect.element(chip).not.toBeInTheDocument();
    await expect.element(topicCard).toBeVisible();
    expect(
      JSON.parse(assetSearches.at(-1)?.searchParams.get('query_filter') ?? '{}')
        .query.bool.must
    ).toHaveLength(1);
  });
});

const TEAM_PERSONAS = [1, 2].map((n) => ({
  id: `0a8f0c1e-0000-4000-8000-0000000006${String(n).padStart(2, '0')}`,
  name: `pw_team_persona_${n}`,
  fullyQualifiedName: `pw_team_persona_${n}`,
  displayName: `PW Team Persona ${n}`,
}));

/** The persona picker's list, and its server-side search by name. */
const servePersonaOptions = () => {
  const searches: string[] = [];
  worker.use(
    http.get('/api/v1/personas', () =>
      HttpResponse.json({
        data: TEAM_PERSONAS,
        paging: { total: TEAM_PERSONAS.length },
      })
    ),
    http.get('/api/v1/personas/search', ({ request }) => {
      const q = new URL(request.url).searchParams.get('q') ?? '';
      searches.push(q);
      const found = TEAM_PERSONAS.filter((p) => p.displayName.includes(q));

      return HttpResponse.json({
        data: found,
        paging: { total: found.length },
      });
    })
  );

  return searches;
};

const personaSelection = () =>
  page
    .getByTestId('default-persona-select-list')
    .getByTestId('autocomplete-selected-item');

const saveTeamPersona = () =>
  userEvent.click(page.getByTestId('user-profile-default-persona-edit-save'));

describe('Teams › default persona', suiteTimeout(150_000), () => {
  test('an admin sets, switches and removes the default persona of a Group', async () => {
    const server = await mountAs(ADMIN, GROUP, [DEPARTMENT]);
    const searches = servePersonaOptions();
    const fqn = GROUP.fullyQualifiedName ?? '';
    await userEvent.click(page.getByTestId('default-edit-user-persona'));
    await userEvent.click(
      page.getByRole('option', { name: TEAM_PERSONAS[0].displayName })
    );

    await expect
      .element(personaSelection())
      .toHaveTextContent(TEAM_PERSONAS[0].displayName);

    await saveTeamPersona();

    await expect
      .element(page.getByTestId('team-persona'))
      .toHaveTextContent(TEAM_PERSONAS[0].displayName);

    expect(server.current(fqn)?.defaultPersona?.id).toBe(TEAM_PERSONAS[0].id);

    // Single select: the current default is removed before another is typed.
    await userEvent.click(page.getByTestId('default-edit-user-persona'));
    await userEvent.click(personaSelection().getByRole('button'));
    await userEvent.fill(
      page.getByTestId('default-persona-select-list').getByRole('combobox'),
      TEAM_PERSONAS[1].displayName
    );

    await expect.poll(() => searches.at(-1)).toBe(TEAM_PERSONAS[1].displayName);

    await userEvent.click(
      page.getByRole('option', { name: TEAM_PERSONAS[1].displayName })
    );

    await expect.poll(() => personaSelection().elements().length).toBe(1);
    await expect
      .element(personaSelection())
      .toHaveTextContent(TEAM_PERSONAS[1].displayName);

    await saveTeamPersona();

    await expect
      .element(page.getByTestId('team-persona'))
      .toHaveTextContent(TEAM_PERSONAS[1].displayName);

    expect(server.current(fqn)?.defaultPersona?.id).toBe(TEAM_PERSONAS[1].id);

    await userEvent.click(page.getByTestId('default-edit-user-persona'));
    await userEvent.click(personaSelection().getByRole('button'));
    await userEvent.keyboard('{Escape}');
    await saveTeamPersona();

    await expect
      .poll(() => server.current(fqn)?.defaultPersona)
      .toBeUndefined();
    await expect
      .element(page.getByTestId('team-persona'))
      .toHaveTextContent('No persona assigned');
    await expect
      .element(page.getByTestId('team-persona'))
      .not.toHaveTextContent(TEAM_PERSONAS[1].displayName);
  });

  test("a member with no default persona of their own does not get the team's as default", async () => {
    const teamPersona = { ...TEAM_PERSONAS[0], type: 'persona' };
    const user = {
      ...member(1),
      personas: [],
      inheritedPersonas: [teamPersona],
    };
    serveTeamTree(
      [
        {
          ...childTeam('pw_persona_members', TeamType.Group, undefined, 4),
          defaultPersona: teamPersona,
          users: [{ id: user.id, type: 'user', name: user.name }],
          userCount: 1,
        },
      ],
      { members: [user] }
    );
    await mount(
      '/settings/members/teams/pw_persona_members',
      page.getByTestId('team-heading')
    );
    await userEvent.click(page.getByTestId('users'));
    await userEvent.click(page.getByTestId(user.name));
    const chip = page.getByTestId('default-persona-chip');

    await expect.element(chip).toHaveTextContent('No default persona');
    await expect
      .element(chip)
      .not.toHaveTextContent(TEAM_PERSONAS[0].displayName);
    expect(chip.element().querySelector('.inherit-icon')).toBeNull();
  });

  test('a user without edit rights sees the team persona but cannot change it', async () => {
    const stored = {
      ...GROUP,
      defaultPersona: { ...TEAM_PERSONAS[0], type: 'persona' },
    };
    await mountAs(DATA_CONSUMER, stored, [DEPARTMENT]);

    await expect
      .element(page.getByTestId('team-persona'))
      .toHaveTextContent(TEAM_PERSONAS[0].displayName);
    await expect
      .element(page.getByTestId('default-edit-user-persona'))
      .not.toBeInTheDocument();
  });

  test('a non-Group team has no default persona setting', async () => {
    await mountAs(ADMIN, DEPARTMENT);

    await expect.element(page.getByTestId('team-heading')).toBeVisible();
    await expect
      .element(page.getByTestId('team-persona'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('default-edit-user-persona'))
      .not.toBeInTheDocument();
  });
});
