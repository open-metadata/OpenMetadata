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
import { TeamType } from '../../../generated/entity/teams/team';
import { User } from '../../../generated/entity/teams/user';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { DOMAINS, serveDomains } from '../fixtures/domains';
import { serveSearch } from '../fixtures/paging';
import {
  ADMIN,
  DATA_CONSUMER,
  Persona,
  servePersona,
} from '../fixtures/personas';
import { HierarchyNode, serveTeamHierarchy } from '../fixtures/teams';
import { person, serveUsers } from '../fixtures/users';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

afterEach(() => {
  toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
});

const teamNode = (
  n: number,
  name: string,
  teamType: TeamType,
  children: HierarchyNode[] = [],
  isJoinable = true
): HierarchyNode => ({
  id: `0a8f0c1e-0000-4000-8000-0000000004${String(n).padStart(2, '0')}`,
  name,
  fullyQualifiedName: name,
  displayName: name,
  teamType,
  isJoinable,
  children,
});

const GROUP = teamNode(1, 'pw_group', TeamType.Group, [], false);
const DEPARTMENT = teamNode(2, 'pw_department', TeamType.Department, [GROUP]);
const LONE_DIVISION = teamNode(3, 'pw_lone_division', TeamType.Division);
const HIERARCHY = [DEPARTMENT, LONE_DIVISION];

const ROLES = [
  {
    id: '0a8f0c1e-0000-4000-8000-0000000000e2',
    type: 'role',
    name: 'DataConsumer',
    fullyQualifiedName: 'DataConsumer',
    displayName: 'Data Consumer',
  },
  {
    id: '0a8f0c1e-0000-4000-8000-0000000000e9',
    type: 'role',
    name: 'ApplicationBotRole',
    fullyQualifiedName: 'ApplicationBotRole',
    displayName: 'Application bot role',
  },
];

/** The profile page of `user`, opened by `persona`, with its pickers served. */
const mountProfile = async (user: User, persona: Persona = ADMIN) => {
  servePersona(persona);
  const server = serveUsers([user, persona.user], {
    refs: [
      ...ROLES,
      ...[GROUP, DEPARTMENT, LONE_DIVISION].map(
        ({ children: _children, ...team }) => ({
          ...team,
          type: 'team',
        })
      ),
      ...DOMAINS.map((d) => ({ ...d, type: 'domain' })),
    ],
  });
  serveDomains();
  const hierarchyRequests = serveTeamHierarchy(HIERARCHY);
  worker.use(
    http.get('/api/v1/roles/search', ({ request }) => {
      const q = (new URL(request.url).searchParams.get('q') ?? '')
        .replaceAll('*', '')
        .toLowerCase();
      const data = ROLES.filter((r) => r.displayName.toLowerCase().includes(q));

      return HttpResponse.json({ data, paging: { total: data.length } });
    })
  );
  await renderApp(`/users/${user.name}`, persona.user, {
    wrap: (app) => (
      <>
        <ToastProvider />
        {app}
      </>
    ),
  });

  await expect
    .element(page.getByTestId('user-display-name'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  return { ...server, hierarchyRequests };
};

const teamPicker = () => page.getByTestId('team-select-popover');
// Tree nodes are keyed by team id.
const treeNode = (team: { id: string }) =>
  teamPicker().getByCSS(`[data-testid="tree-node-${team.id}"]`);

const searchTeams = async (name: string) => {
  await userEvent.fill(
    page.getByTestId('team-select').getByRole('combobox'),
    name
  );
};

describe('User profile › teams', suiteTimeout(150_000), () => {
  test('an admin adds a private team, which links to its page', async () => {
    const user = person(1);
    const server = await mountProfile(user);
    await userEvent.click(page.getByTestId('edit-teams-button'));

    await expect.element(teamPicker()).toBeVisible();

    await searchTeams(GROUP.name);
    await userEvent.click(teamPicker().getByText(GROUP.name, { exact: true }));
    await userEvent.keyboard('{Escape}');

    await expect.element(teamPicker()).not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('teams-edit-save-btn'));

    const chip = page
      .getByTestId('user-profile-teams')
      .getByTestId(`${GROUP.name}-link`);

    await expect.element(chip).toBeVisible();
    await expect
      .element(chip.getByRole('link').or(chip))
      .toHaveAttribute('href', `/settings/members/teams/${GROUP.name}`);
    expect(server.current(user.name)?.teams?.map((t) => t.id)).toEqual([
      GROUP.id,
    ]);
    // The server leaves private teams out of an isJoinable=true hierarchy.
    expect(server.hierarchyRequests).toEqual(['false']);
  });

  test('only Group teams can be picked: a parent team shows but is not selectable, a childless one is hidden', async () => {
    await mountProfile(person(1));
    await userEvent.click(page.getByTestId('edit-teams-button'));

    // Every team name shares the prefix, so the search lists the whole tree,
    // where a childless non-Group team would show if the rule broke.
    await searchTeams('pw_');

    await expect.element(treeNode(DEPARTMENT)).toBeVisible();
    await expect.element(treeNode(GROUP)).toBeVisible();

    expect(teamPicker().getByText(LONE_DIVISION.name).query()).toBeNull();

    await userEvent.click(treeNode(DEPARTMENT));
    await userEvent.click(treeNode(GROUP));

    // The Group pick settles first; the parent's click was earlier.
    await expect
      .element(treeNode(GROUP))
      .toHaveAttribute('data-selected', 'true');
    await expect
      .element(treeNode(DEPARTMENT))
      .not.toHaveAttribute('data-selected', 'true');
  });
});

describe('User profile › domains', suiteTimeout(150_000), () => {
  const domainPicker = () => page.getByTestId('domain-selectable-tree-popover');
  const header = () => page.getByTestId('header-domain-container');

  test('the domain picker finds a domain by name', async () => {
    await mountProfile(person(1));
    await userEvent.click(page.getByTestId('add-domain'));
    await userEvent.fill(
      page.getByTestId('domain-selectable-tree-search'),
      DOMAINS[1].displayName ?? ''
    );

    await expect
      .element(domainPicker().getByText(DOMAINS[1].displayName ?? ''))
      .toBeVisible();
    await expect
      .element(domainPicker().getByText(DOMAINS[0].displayName ?? ''))
      .not.toBeInTheDocument();
  });

  test('an admin assigns a domain to a user, then removes it', async () => {
    const user = person(1);
    const server = await mountProfile(user);
    const pick = async () => {
      await userEvent.click(page.getByTestId('add-domain'));
      await userEvent.click(
        domainPicker().getByText(DOMAINS[0].displayName ?? '')
      );
      await userEvent.click(domainPicker().getByTestId('update-btn'));
    };

    await pick();

    await expect
      .element(header().getByRole('link', { name: DOMAINS[0].displayName }))
      .toBeVisible();
    expect(server.current(user.name)?.domains?.map((d) => d.id)).toEqual([
      DOMAINS[0].id,
    ]);

    await pick();

    await expect
      .element(header().getByRole('link', { name: DOMAINS[0].displayName }))
      .not.toBeInTheDocument();
    expect(server.current(user.name)?.domains ?? []).toEqual([]);
  });
});

describe('User profile › subdomains', suiteTimeout(150_000), () => {
  test('expanding a domain loads its subdomains, and search finds one', async () => {
    const parent = { ...DOMAINS[0], childrenCount: 1 };
    const subdomain = {
      id: '8e3f4a5b-0000-4000-8000-000000000201',
      name: 'PW_Subdomain',
      displayName: 'PW Subdomain',
      fullyQualifiedName: `${parent.fullyQualifiedName}.PW_Subdomain`,
      description: 'Subdomain',
      domainType: parent.domainType,
      childrenCount: 0,
      parent: {
        id: parent.id,
        type: 'domain',
        name: parent.name,
        fullyQualifiedName: parent.fullyQualifiedName,
      },
    };
    const childRequests: string[] = [];
    await mountProfile(person(1));
    worker.use(
      http.get('/api/v1/domains/hierarchy', ({ request }) => {
        const parentFqn = new URL(request.url).searchParams.get(
          'directChildrenOf'
        );
        if (parentFqn) {
          childRequests.push(parentFqn);
        }
        const data = parentFqn
          ? [subdomain].filter((d) => d.parent.fullyQualifiedName === parentFqn)
          : [parent, DOMAINS[1]];

        return HttpResponse.json({ data, paging: { total: data.length } });
      }),
      http.get('/api/v1/search/query', ({ request }) => {
        const params = new URL(request.url).searchParams;
        if (params.get('index') !== 'domain') {
          return undefined;
        }
        const term = (params.get('q') ?? '').replaceAll('*', '').toLowerCase();

        return HttpResponse.json(
          [parent, DOMAINS[1], subdomain].filter((d) =>
            (d.displayName ?? '').toLowerCase().includes(term)
          )
        );
      })
    );
    await userEvent.click(page.getByTestId('add-domain'));
    const popover = page.getByTestId('domain-selectable-tree-popover');
    const parentNode = page.getByTestId(
      `tree-node-${parent.fullyQualifiedName}`
    );
    const childNode = page.getByTestId(
      `tree-node-${subdomain.fullyQualifiedName}`
    );

    await expect.element(parentNode).toBeVisible();
    expect(childNode.query()).toBeNull();

    const expand = parentNode
      .element()
      .parentElement?.querySelector('[data-testid="tree-expand-btn"]');
    await userEvent.click(page.elementLocator(expand as Element));

    await expect.element(childNode).toHaveTextContent(subdomain.displayName);
    expect(childRequests).toEqual([parent.fullyQualifiedName]);

    await userEvent.fill(
      page.getByTestId('domain-selectable-tree-search'),
      subdomain.displayName
    );

    await expect
      .element(popover.getByText(subdomain.displayName))
      .toBeVisible();
  });
});

describe('User profile › roles', suiteTimeout(150_000), () => {
  test('an admin picks a role from the role search and saves it', async () => {
    const user = person(1);
    const server = await mountProfile(user);
    await userEvent.click(page.getByTestId('edit-roles-button'));
    const select = page.getByTestId('profile-edit-roles-select');

    await expect.element(select).toBeVisible();

    await userEvent.fill(select.getByRole('combobox'), 'Application');
    await userEvent.click(
      page.getByRole('option', { name: 'Application bot role', exact: true })
    );
    await userEvent.keyboard('{Escape}');
    await userEvent.click(
      page.getByTestId('user-profile-edit-roles-save-button')
    );

    await expect
      .element(page.getByTestId('user-profile-roles'))
      .toHaveTextContent('Application bot role');
    expect(server.current(user.name)?.roles?.map((r) => r.id)).toEqual([
      ROLES[1].id,
    ]);
  });

  test('a non-admin on their own profile cannot edit their personas or roles', async () => {
    await mountProfile(DATA_CONSUMER.user, DATA_CONSUMER);

    await expect
      .element(page.getByTestId('persona-details-card'))
      .toBeVisible();
    await expect.element(page.getByTestId('user-profile-roles')).toBeVisible();

    // The persona list is admin-only; a user still sets their own default.
    await expect
      .element(page.getByTestId('default-edit-user-persona'))
      .toBeVisible();

    expect(page.getByTestId('edit-user-persona').query()).toBeNull();
    expect(page.getByTestId('edit-roles-button').query()).toBeNull();
  });
});

describe('User profile › My Data', suiteTimeout(150_000), () => {
  test('searches the assets the user owns, and shows the empty state for no match', async () => {
    const user = person(1);
    const owned = {
      id: '0a8f0c1e-0000-4000-8000-000000000c01',
      name: 'pw_orders',
      displayName: 'pw_orders',
      fullyQualifiedName: 'pw_mysql.shop.public.pw_orders',
      entityType: 'table',
      owners: [{ id: user.id, type: 'user', name: user.name }],
      service: { id: 's1', type: 'databaseService', name: 'pw_mysql' },
    };
    serveSearch('all', [owned]);
    await mountProfile(user);
    // The summary panel the tab opens on its first asset.
    worker.use(
      http.get('/api/v1/tables/name/:fqn', () => HttpResponse.json(owned)),
      http.get('/api/v1/lineage/getPaginationInfo', () =>
        HttpResponse.json({ upstreamDepthInfo: [], downstreamDepthInfo: [] })
      ),
      http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
        HttpResponse.json(EMPTY_LIST)
      )
    );
    await userEvent.click(page.getByTestId('mydata'));
    const search = page.getByCSS('#asset-tab').getByTestId('searchbar');
    await userEvent.fill(search, owned.name);

    await expect
      .element(page.getByTestId(`table-data-card_${owned.fullyQualifiedName}`))
      .toBeVisible();

    await userEvent.fill(search, 'nonexistent-asset-name-xyz-123');

    await expect.element(page.getByText('No records found')).toBeVisible();
    // Regression #25041: an empty result used to hide the search bar.
    await expect.element(search).toBeVisible();
    await expect
      .element(page.getByTestId(`table-data-card_${owned.fullyQualifiedName}`))
      .not.toBeInTheDocument();
    // The summary panel closes a render after the empty state appears, so wait
    // for it rather than reading the DOM once.
    await expect
      .element(page.getByTestId('entity-summary-panel-container'))
      .not.toBeInTheDocument();
  });
});
