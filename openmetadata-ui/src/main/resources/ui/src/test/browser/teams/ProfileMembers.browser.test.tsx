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
import { page, userEvent } from 'vitest/browser';
import { AuthProvider } from '../../../generated/configuration/authenticationConfiguration';
import { Operation } from '../../../generated/entity/policies/policy';
import { TeamType } from '../../../generated/entity/teams/team';
import { User } from '../../../generated/entity/teams/user';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { ADMIN, DATA_CONSUMER, servePersona } from '../fixtures/personas';
import { childTeam, ORGANIZATION, serveTeamTree } from '../fixtures/teams';
import { person, serveUsers } from '../fixtures/users';
import { worker } from '../msw';
import { networkIdle } from '../network';
import {
  renderSettings,
  resetSettingsModalAfterEach,
} from '../settings/settingsModal';
import { scaled, suiteTimeout } from '../timeouts';

resetSettingsModalAfterEach();

const orgRef = {
  id: ORGANIZATION.id,
  type: 'team',
  name: ORGANIZATION.name,
  fullyQualifiedName: ORGANIZATION.fullyQualifiedName,
  displayName: ORGANIZATION.displayName,
};
const ROLE = {
  id: '0a8f0c1e-0000-4000-8000-000000000601',
  type: 'role',
  name: 'pw_role',
  fullyQualifiedName: 'pw_role',
  displayName: 'PW Role',
};
const POLICY = {
  id: '0a8f0c1e-0000-4000-8000-000000000602',
  type: 'policy',
  name: 'pw_policy',
  fullyQualifiedName: 'pw_policy',
  displayName: 'PW Policy',
};
const MEMBER = person(1, { teams: [orgRef], roles: [ROLE] });
const ADMIN_MEMBER = person(2, { isAdmin: true, teams: [orgRef] });
const NAV_TEAM = {
  ...childTeam('pw_nav_team', TeamType.Group, ORGANIZATION, 1),
  users: [
    {
      id: MEMBER.id,
      type: 'user',
      name: MEMBER.name,
      fullyQualifiedName: MEMBER.fullyQualifiedName,
    },
  ],
  userCount: 1,
  defaultRoles: [ROLE],
  policies: [POLICY],
};

const header = () => page.getByTestId('profile-content-header');
const usersList = () => page.getByTestId('users-list-container');

const openMembers = async (hash: string, users: User[] = []) => {
  servePersona(ADMIN);
  await renderSettings(hash, ADMIN.user, { users });
};

/** The role and policy pages the team and user tables link to. */
const serveAccessControl = () =>
  worker.use(
    http.get('/api/v1/roles/name/:fqn', () =>
      HttpResponse.json({ ...ROLE, policies: [POLICY], teams: [], users: [] })
    ),
    http.get('/api/v1/policies/name/:fqn', () =>
      HttpResponse.json({ ...POLICY, rules: [], teams: [], roles: [] })
    )
  );

/** What the create-user form loads on open. */
const serveCreateUserForm = () => {
  worker.use(
    http.get('/api/v1/users/generateRandomPwd', () =>
      HttpResponse.json('User@Pw-123456')
    ),
    http.get('/api/v1/teams/hierarchy', () =>
      HttpResponse.json({ data: [], paging: { total: 0 } })
    ),
    http.get('/api/v1/roles/search', () =>
      HttpResponse.json({ data: [], paging: { total: 0 } })
    )
  );
  useApplicationStore.setState({
    authConfig: {
      provider: AuthProvider.Basic,
      providerName: 'basic',
      scope: '',
    },
  });
};

/** `GET /users/online`, recording the time window of every request. */
const serveOnlineUsers = (users: User[]) => {
  const windows: string[] = [];
  worker.use(
    http.get('/api/v1/users/online', ({ request }) => {
      windows.push(
        new URL(request.url).searchParams.get('timeWindow') ?? 'none'
      );

      return HttpResponse.json({
        data: users,
        paging: { total: users.length },
      });
    })
  );

  return windows;
};

const openFromLanding = async (card: string) => {
  await userEvent.click(page.getByTestId(`members-card-${card}`));
};

const backToLanding = async () => {
  await userEvent.click(header().getByRole('link', { name: 'Members' }));

  await expect.element(page.getByTestId('members-landing')).toBeVisible();
};

describe('Profile › Members', suiteTimeout(240_000), () => {
  test('the landing shows the Teams, Users, Admins and Online users cards', async () => {
    serveUsers([MEMBER]);
    serveTeamTree([]);
    await openMembers('members');

    for (const card of ['teams', 'users', 'admins', 'online-users']) {
      await expect
        .element(page.getByTestId(`members-card-${card}`), {
          timeout: scaled(30_000),
        })
        .toBeVisible();
    }
  });

  test('each card opens its view, and the Members breadcrumb leads back', async () => {
    // Registered last, so its user list answers rather than the team tree's.
    serveTeamTree([]);
    const server = serveUsers([MEMBER, ADMIN_MEMBER]);
    serveOnlineUsers([]);
    await openMembers('members');

    await expect
      .element(page.getByTestId('members-card-teams'), {
        timeout: scaled(30_000),
      })
      .toBeVisible();

    await openFromLanding('teams');

    await expect.element(page.getByTestId('team-info-widgets')).toBeVisible();
    expect(location.hash).toBe('#members/teams');

    await backToLanding();
    await openFromLanding('users');

    await expect.element(usersList()).toBeVisible();
    expect(location.hash).toBe('#members/users');

    await backToLanding();
    await openFromLanding('admins');

    await expect.element(usersList()).toBeVisible();
    await expect
      .poll(() => server.listCalls.at(-1)?.searchParams.get('isAdmin'))
      .toBe('true');

    await backToLanding();
    await openFromLanding('online-users');

    await expect.element(page.getByTestId('online-users-panel')).toBeVisible();
  });

  test('the create-user and create-admin forms open and cancel back to their list', async () => {
    const server = serveUsers([MEMBER]);
    serveCreateUserForm();
    await openMembers('members/users');

    await userEvent.click(page.getByTestId('add-user'));

    await expect
      .element(page.getByTestId('create-user-container'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('cancel-user'));

    await expect.element(usersList()).toBeVisible();
    expect(location.hash).toBe('#members/users');

    await backToLanding();
    await openFromLanding('admins');
    await userEvent.click(page.getByTestId('add-user'));

    await expect.element(page.getByText('Add Existing User')).toBeVisible();

    await userEvent.click(page.getByText('Create New Admin'));

    await expect
      .element(page.getByTestId('create-user-container').getByTestId('admin'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('cancel-user'));

    await expect.element(usersList()).toBeVisible();
    expect(location.hash).toBe('#members/admins');
    expect(server.creates).toHaveLength(0);
  });

  test('granting admin access only patches the selected account and refreshes Admins', async () => {
    const account = { ...MEMBER, email: 'member+admin@example.com' };
    const server = serveUsers([account, ADMIN_MEMBER]);
    await openMembers('members/admins', [account, ADMIN_MEMBER]);
    const candidate = usersList().getByTestId(account.name);

    await expect
      .element(usersList().getByTestId(ADMIN_MEMBER.name))
      .toBeVisible();
    expect(candidate.query()).toBeNull();

    await userEvent.click(page.getByTestId('add-user'));
    await userEvent.click(page.getByText('Add Existing User'));
    const grant = page.getByRole('button', { name: 'Grant Admin Access' });

    await expect.element(grant).toBeDisabled();

    await userEvent.fill(page.getByLabelText(/search users/i), account.email);

    await expect
      .poll(() => server.searchCalls.at(-1)?.searchParams.get('q'))
      .toContain(account.email);

    await userEvent.click(page.getByText(account.email, { exact: true }));

    await expect.element(grant).toBeEnabled();

    await expect
      .element(
        page.getByText(
          `Grant ${account.email} full administrator access to OpenMetadata?`
        )
      )
      .toBeVisible();

    const params = server.searchCalls.at(-1)?.searchParams;

    expect(params?.get('deleted')).toBe('false');

    const filter = JSON.parse(params?.get('query_filter') ?? '{}');

    expect(filter.query.bool.must_not).toEqual(
      expect.arrayContaining([
        { term: { isAdmin: true } },
        { term: { isBot: true } },
        { term: { 'id.keyword': ADMIN.user.id } },
      ])
    );
    expect(server.patches).toHaveLength(0);

    await userEvent.click(grant);

    await expect.element(candidate).toBeVisible();
    expect(location.hash).toBe('#members/admins');
    expect(server.patches).toEqual([
      {
        name: account.name,
        ops: [{ op: 'replace', path: '/isAdmin', value: true }],
      },
    ]);
    expect(server.creates).toHaveLength(0);
    expect(server.current(account.name)).toEqual({ ...account, isAdmin: true });
    expect(server.listCalls.at(-1)?.searchParams.get('isAdmin')).toBe('true');
  });

  test('a user creator can add users but cannot add admins', async () => {
    servePersona({
      user: DATA_CONSUMER.user,
      allowed: [Operation.ViewAll],
      allowedOn: { user: [Operation.Create] },
    });
    serveUsers([ADMIN_MEMBER]);
    await renderSettings('members/users', DATA_CONSUMER.user);

    await expect.element(page.getByTestId('add-user')).toBeVisible();

    await backToLanding();
    await openFromLanding('admins');

    await expect
      .element(usersList().getByTestId(ADMIN_MEMBER.name))
      .toBeVisible();

    await networkIdle();

    expect(page.getByTestId('add-user').query()).toBeNull();
  });

  test('a duplicate email is refused and the create-user form stays open', async () => {
    const server = serveUsers([MEMBER]);
    serveCreateUserForm();
    await openMembers('members/users');

    await userEvent.click(page.getByTestId('add-user'));
    await userEvent.fill(
      page.getByTestId('email').getByRole('textbox'),
      MEMBER.email
    );
    await userEvent.click(page.getByTestId('save-user'));

    await expect
      .element(page.getByText(/already exists\. Please choose another email/))
      .toBeVisible();

    expect(server.creates).toHaveLength(1);
    expect(server.creates[0].email).toBe(MEMBER.email);
    await expect
      .element(page.getByTestId('create-user-container'))
      .toBeVisible();
  });

  test('the add-team form opens and cancels back to the team', async () => {
    serveTeamTree([]);
    await openMembers('members/teams');

    await userEvent.click(page.getByTestId('add-team'));

    await expect.element(page.getByTestId('add-team-container')).toBeVisible();

    await userEvent.click(page.getByTestId('cancel-btn'));

    await expect.element(page.getByTestId('team-detail')).toBeVisible();
  });

  test('a typed team name asks before the breadcrumb or Cancel drops it', async () => {
    const posts: unknown[] = [];
    serveTeamTree([]);
    worker.use(
      http.post('/api/v1/teams', async ({ request }) => {
        posts.push(await request.json());

        return HttpResponse.json({}, { status: 201 });
      })
    );
    await openMembers('members/teams');

    await userEvent.click(page.getByTestId('add-team'));
    const name = page.getByTestId('name').getByRole('textbox');
    await userEvent.fill(name, 'pw_unsaved_team');
    const prompt = page.getByTestId('unsaved-changes-popover');

    await userEvent.click(header().getByRole('link', { name: 'Members' }));

    await expect.element(prompt).toBeVisible();

    await userEvent.click(prompt.getByTestId('unsaved-changes-popover-cancel'));

    await expect.element(prompt).not.toBeInTheDocument();
    await expect.element(name).toHaveValue('pw_unsaved_team');

    await userEvent.click(page.getByTestId('cancel-btn'));

    await expect.element(prompt).toBeVisible();

    await userEvent.click(
      prompt.getByTestId('unsaved-changes-popover-confirm')
    );

    await expect.element(page.getByTestId('team-detail')).toBeVisible();
    expect(posts).toHaveLength(0);
  });
});

describe(
  'Profile › Members › cross-surface navigation',
  suiteTimeout(240_000),
  () => {
    test('a team member opens the user detail', async () => {
      serveTeamTree([NAV_TEAM], { members: [MEMBER] });
      await openMembers(`members/teams/${NAV_TEAM.name}`, [MEMBER]);

      await userEvent.click(
        page.getByTestId('team-users-table').getByTestId(MEMBER.name)
      );

      await expect.element(header()).toHaveTextContent(MEMBER.email);
      expect(location.hash).toBe(`#members/user/${MEMBER.name}`);
    });

    test('a team role opens the role detail', async () => {
      serveTeamTree([NAV_TEAM], { members: [MEMBER] });
      serveAccessControl();
      await openMembers(`members/teams/${NAV_TEAM.name}`);

      await userEvent.click(page.getByRole('tab', { name: /Roles/ }));
      await userEvent.click(
        page
          .getByTestId('team-roles-table')
          .getByRole('button', { name: ROLE.displayName })
      );

      await expect
        .element(page.getByTestId('role-detail-container'))
        .toBeVisible();
      expect(location.hash).toBe(`#access-control/roles/${ROLE.name}`);
    });

    test('a team policy opens the policy detail', async () => {
      serveTeamTree([NAV_TEAM], { members: [MEMBER] });
      serveAccessControl();
      await openMembers(`members/teams/${NAV_TEAM.name}`);

      await userEvent.click(page.getByRole('tab', { name: /Policies/ }));
      await userEvent.click(
        page
          .getByTestId('team-policies-table')
          .getByRole('button', { name: POLICY.displayName })
      );

      await expect
        .element(page.getByTestId('policy-detail-container'))
        .toBeVisible();
      expect(location.hash).toBe(`#access-control/policies/${POLICY.name}`);
    });

    test('the Assets tab of a Group team shows its asset count', async () => {
      const assetQueries: URL[] = [];
      serveTeamTree([NAV_TEAM], { members: [MEMBER] });
      worker.use(
        http.get('/api/v1/search/query', ({ request }) => {
          const url = new URL(request.url);
          if (url.searchParams.get('index') !== 'all') {
            return undefined;
          }
          assetQueries.push(url);

          return HttpResponse.json({
            hits: { total: { value: 7, relation: 'eq' }, hits: [] },
            aggregations: {},
          });
        })
      );
      await openMembers(`members/teams/${NAV_TEAM.name}`);

      await expect
        .element(page.getByRole('tab', { name: 'Assets (7)' }))
        .toBeVisible();
      expect(assetQueries.at(-1)?.searchParams.get('query_filter')).toContain(
        NAV_TEAM.id
      );
    });

    test('a user row links to its team and to its role', async () => {
      serveTeamTree([], { members: [MEMBER] });
      serveUsers([MEMBER]);
      serveAccessControl();
      await openMembers('members/users');

      const row = usersList().getByRole('row', {
        name: new RegExp(MEMBER.name),
      });
      await userEvent.click(row.getByRole('link', { name: 'Organization' }));

      await expect.element(page.getByTestId('team-detail')).toBeVisible();
      expect(location.hash).toBe('#members/teams/Organization');

      await backToLanding();
      await openFromLanding('users');
      await userEvent.click(
        usersList().getByTestId('role-link').getByRole('link')
      );

      await expect
        .element(page.getByTestId('role-detail-container'))
        .toBeVisible();
      expect(location.hash).toBe(`#access-control/roles/${ROLE.name}`);
    });

    test('an admin row links to its team', async () => {
      serveTeamTree([], { members: [ADMIN_MEMBER] });
      serveUsers([ADMIN_MEMBER]);
      await openMembers('members/admins');

      await userEvent.click(
        usersList()
          .getByRole('row', { name: new RegExp(ADMIN_MEMBER.name) })
          .getByRole('link', { name: 'Organization' })
      );

      await expect.element(page.getByTestId('team-detail')).toBeVisible();
      expect(location.hash).toBe('#members/teams/Organization');
    });
  }
);

describe('Profile › Members › Online users', suiteTimeout(240_000), () => {
  const ONLINE = person(3, {
    name: 'pwonline_abc_search',
    displayName: 'pwonline abc search',
    lastActivityTime: Date.now(),
    lastLoginTime: Date.now(),
  });

  test('the table shows its columns and asks for the last 24 hours', async () => {
    const windows = serveOnlineUsers([ONLINE]);
    await openMembers('members/online-users');

    await expect
      .element(page.getByTestId('online-users-table').getByTestId(ONLINE.name))
      .toBeVisible();

    for (const column of ['Name', 'Email', 'Last Activity']) {
      await expect
        .element(page.getByRole('columnheader', { name: column }))
        .toBeVisible();
    }

    await expect
      .element(page.getByTestId('time-window-select'))
      .toHaveTextContent('Last 24 hours');
    await expect.poll(() => windows).toEqual(['1440']);
  });

  test('picking a time window asks for that window', async () => {
    const windows = serveOnlineUsers([ONLINE]);
    await openMembers('members/online-users');

    await userEvent.click(
      page.getByTestId('time-window-select').getByRole('button')
    );
    await userEvent.click(page.getByRole('option', { name: 'Last hour' }));

    await expect.poll(() => windows.at(-1)).toBe('60');
    await expect.element(page.getByTestId('online-users-table')).toBeVisible();
  });

  test('a partial name finds an online user', async () => {
    const windows = serveOnlineUsers([]);
    const server = serveUsers([ONLINE]);
    await openMembers('members/online-users');

    await userEvent.click(
      page.getByTestId('time-window-select').getByRole('button')
    );
    await userEvent.click(page.getByRole('option', { name: 'All time' }));

    await expect.poll(() => windows.at(-1)).toBe('0');

    await userEvent.fill(
      page.getByTestId('online-users-panel').getByTestId('searchbar'),
      'online_abc'
    );

    await expect
      .element(page.getByTestId('online-users-table').getByTestId(ONLINE.name))
      .toBeVisible();

    const search = server.searchCalls.at(-1);

    expect(search?.searchParams.get('index')).toBe('user');
    expect(search?.searchParams.get('q')).toBe('*online_abc*');
  });
});

describe('Profile › Members › paging', suiteTimeout(240_000), () => {
  const PAGE_SIZE = 15;
  const pager = () => usersList().getByText(/^Page \d+ of \d+$/);
  const row = (user: User) =>
    usersList().getByRole('row', { name: new RegExp(`\\b${user.name}\\b`) });
  const pageLoads = (calls: URL[]) =>
    calls.filter((url) => url.searchParams.has('fields'));

  /**
   * Cursors keyed by row, as EntityRepository builds them: `after` from the
   * last row shown, `before` from the first. They never coincide, so a pager
   * that sends the wrong one lands on the wrong page.
   */
  const serveRowCursors = (users: User[]) => {
    const responses: {
      url: URL;
      paging: { before?: string; after?: string };
    }[] = [];
    const at = (cursor: string | null, kind: string) =>
      cursor && atob(cursor).startsWith(`${kind}:`)
        ? users.findIndex((u) => `${kind}:${u.name}` === atob(cursor))
        : -1;
    worker.use(
      http.get('/api/v1/users', ({ request }) => {
        const url = new URL(request.url);
        const limit = Number(url.searchParams.get('limit') ?? 10);
        const afterRow = at(url.searchParams.get('after'), 'after');
        const beforeRow = at(url.searchParams.get('before'), 'before');
        const start =
          afterRow >= 0 ? afterRow + 1 : Math.max(0, beforeRow - limit);
        const data = users.slice(start, start + limit);
        const paging = {
          ...(start > 0 ? { before: btoa(`before:${data[0].name}`) } : {}),
          ...(start + limit < users.length
            ? { after: btoa(`after:${data[data.length - 1].name}`) }
            : {}),
        };
        responses.push({ url, paging });

        return HttpResponse.json({
          data,
          paging: { total: users.length, ...paging },
        });
      })
    );

    return responses;
  };

  test('Users go forward by the after cursor and back by the before cursor of the page shown', async () => {
    const users = Array.from({ length: 40 }, (_, i) => person(i + 10));
    serveUsers(users);
    const responses = serveRowCursors(users);
    const loadsOf = () =>
      responses.filter(({ url }) => url.searchParams.has('fields'));
    await openMembers('members/users');

    await expect.element(pager()).toHaveTextContent('Page 1 of 3');

    await userEvent.click(usersList().getByTestId('next'));

    await expect.element(pager()).toHaveTextContent('Page 2 of 3');
    await expect.element(row(users[PAGE_SIZE])).toBeVisible();

    await userEvent.click(usersList().getByTestId('next'));

    await expect.element(pager()).toHaveTextContent('Page 3 of 3');
    await expect.element(row(users[2 * PAGE_SIZE])).toBeVisible();

    await networkIdle();
    const loadsBeforeBack = loadsOf().length;
    const pageThreeBefore = loadsOf().at(-1)?.paging.before;

    await userEvent.click(usersList().getByTestId('previous'));

    await expect.element(pager()).toHaveTextContent('Page 2 of 3');
    await expect.element(row(users[PAGE_SIZE])).toBeVisible();

    await networkIdle();

    const loads = loadsOf();
    const back = loads.at(-1)?.url;

    expect(loads.length - loadsBeforeBack, 'requests per page change').toBe(1);
    expect(pageThreeBefore).toBe(btoa(`before:${users[2 * PAGE_SIZE].name}`));
    expect(back?.searchParams.get('before')).toBe(pageThreeBefore);
    expect(back?.searchParams.has('after')).toBe(false);
    expect(back?.searchParams.get('limit')).toBe(String(PAGE_SIZE));
  });

  test('Admins page with Next and Previous and keep asking for admins only', async () => {
    const admins = Array.from({ length: 30 }, (_, i) =>
      person(i + 10, { isAdmin: true })
    );
    const server = serveUsers(admins);
    await openMembers('members/admins');

    await expect.element(pager()).toHaveTextContent('Page 1 of 2');
    await expect.element(row(admins[0])).toBeVisible();

    await userEvent.click(usersList().getByTestId('next'));

    await expect.element(pager()).toHaveTextContent('Page 2 of 2');
    await expect.element(row(admins[PAGE_SIZE])).toBeVisible();

    await userEvent.click(usersList().getByTestId('previous'));

    await expect.element(pager()).toHaveTextContent('Page 1 of 2');
    await expect.element(row(admins[0])).toBeVisible();

    await networkIdle();

    const loads = pageLoads(server.listCalls);

    expect(
      loads.every((url) => url.searchParams.get('isAdmin') === 'true')
    ).toBe(true);
    // Page 1 needs no cursor: it reloads the list from the start.
    expect(loads.at(-1)?.searchParams.has('after')).toBe(false);
    expect(loads.at(-1)?.searchParams.has('before')).toBe(false);
  });
});
