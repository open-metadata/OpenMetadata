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
import { http, HttpResponse, JsonBodyType } from 'msw';
import { describe, expect, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EntityType } from '../../../enums/entity.enum';
import { OwnerType } from '../../../enums/user.enum';
import { worker } from '../../../test/browser/msw';
import { renderWithApp } from '../../../test/browser/renderWithApp';
import { scaled } from '../../../test/browser/timeouts';
import EntityPopOverCard from './EntityPopOverCard';
import UserPopOverCard from './UserPopOverCard';

const ref = (
  suffix: string,
  type: string,
  name: string,
  displayName = name
) => ({
  id: `7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0${suffix}`,
  type,
  name,
  displayName,
  fullyQualifiedName: name,
});
const SALES = ref('201', 'team', 'Sales');
const MARKETING = ref('202', 'team', 'Marketing');
const STEWARD = ref('203', 'role', 'DataSteward', 'Data Steward');
const CONSUMER = ref('204', 'role', 'DataConsumer', 'Data Consumer');
const ENGINEER = ref('205', 'persona', 'DataEngineer', 'Data Engineer');
const SALES_DOMAIN = ref('206', 'domain', 'Sales');
const ENGINEERING = ref('207', 'domain', 'DataEngineering', 'Data Engineering');
const ORGANIZATION = ref('208', 'team', 'Organization');
const BOT_USER = ref('209', 'user', 'ingestion-bot');
const INGESTION_ROLE = ref(
  '210',
  'role',
  'IngestionBotRole',
  'Ingestion Bot Role'
);

const AARON = {
  id: '7b2f0c2e-4b0e-4c55-9a51-1f0a8c2f0300',
  name: 'aaron_johnson0',
  displayName: 'Aaron Johnson',
  email: 'aaron.j@example.com',
  isAdmin: true,
  teams: [SALES, MARKETING],
  roles: [STEWARD],
  personas: [ENGINEER],
  domains: [SALES_DOMAIN],
};

/** Records each request's query string; one route can answer per name. */
const serve = (
  route: string,
  answer: (name: string) => { body: JsonBodyType; status?: number }
) => {
  const requests: URLSearchParams[] = [];

  worker.use(
    http.get(route, ({ request, params }) => {
      requests.push(new URL(request.url).searchParams);
      const { body, status = 200 } = answer(String(params.name));

      return HttpResponse.json(body, { status });
    })
  );

  return requests;
};

/** Answers each search with the count for its index and filter. */
const serveCounts = (count: (params: URLSearchParams) => number) => {
  const requests: URLSearchParams[] = [];

  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      requests.push(params);

      return HttpResponse.json({
        hits: { total: { value: count(params) }, hits: [] },
      });
    })
  );

  return requests;
};

const openCard = async (trigger: () => ReturnType<typeof page.getByTestId>) => {
  await userEvent.hover(trigger());

  await expect
    .element(page.getByTestId('context-card'), { timeout: scaled(5_000) })
    .toBeVisible();
};

const openUserCard = async (
  userName: string,
  type: OwnerType = OwnerType.USER,
  onTitleClick?: () => void
) => {
  renderWithApp(
    <UserPopOverCard
      showUserName
      displayName={userName}
      type={type}
      userName={userName}
      onTitleClick={onTitleClick}
    />,
    { url: '/', path: '/' }
  );
  await openCard(() => page.getByTestId(userName));
};

const openEntityCard = async (type: string, fqn: string) => {
  renderWithApp(
    <EntityPopOverCard entityFQN={fqn} entityType={type}>
      <a href="#entity">{fqn}</a>
    </EntityPopOverCard>,
    { url: '/', path: '/' }
  );
  await openCard(() => page.getByRole('link', { name: fqn }));
};

const expectPills = async (texts: string[]) => {
  for (const text of texts) {
    await expect
      .element(page.getByTestId('context-card-pills'))
      .toHaveTextContent(text);
  }
};

const expectTitle = (title: string) =>
  expect
    .element(page.getByTestId('context-card-title'))
    .toHaveTextContent(title);

/** The card's own user request, apart from the avatar's profile reads. */
const cardRequests = (requests: URLSearchParams[], fields: string) =>
  requests.filter((params) => params.get('fields') === fields);

const USER_FIELDS = 'teams,roles,personas,defaultPersona,domains,profile';

describe('people hover cards', () => {
  test('a user shows their avatar, Admin, handle and email, counts and the first two rows', async () => {
    const requested = serve('/api/v1/users/name/:name', () => ({
      body: AARON,
    }));
    const searched = serveCounts((params) =>
      params.get('query_filter')?.includes('followers') ? 128 : 42
    );
    await openUserCard('aaron_johnson0');

    const title = page
      .getByTestId('user-popover-card')
      .getByTestId('user-name');

    await expect.element(title).toHaveTextContent('Aaron Johnson');
    await expect
      .element(title)
      .toHaveAttribute('href', expect.stringContaining('aaron_johnson0'));
    await expect
      .element(page.getByTestId('context-card-title-badge'))
      .toHaveTextContent('Admin');
    await expect
      .element(page.getByTestId('context-card-path'))
      .toHaveTextContent('@aaron_johnson0');
    await expect
      .element(page.getByTestId('context-card-path'))
      .toHaveTextContent('aaron.j@example.com');

    await expectPills(['Owns:42', 'Teams:2', 'Follows:128']);

    await expect
      .element(page.getByTestId('context-card-row-teams'))
      .toHaveTextContent('Sales');
    await expect
      .element(page.getByTestId('context-card-row-roles'))
      .toHaveTextContent('Data Steward');
    await expect
      .element(page.getByRole('link', { name: 'Sales' }))
      .toHaveAttribute('href', '/settings/members/teams/Sales');
    await expect
      .element(page.getByRole('link', { name: 'Data Steward' }))
      .toHaveAttribute('href', '/settings/access/roles/DataSteward');

    // A person's avatar, not the family tile; two rows at most.
    expect(page.getByTestId('context-card-icon-tile').query()).toBeNull();
    expect(page.getByTestId('context-card-row-personas').query()).toBeNull();
    expect(
      cardRequests(requested, USER_FIELDS).map((params) =>
        params.get('include')
      )
    ).toEqual(['all']);
    expect(
      searched.map((params) => [params.get('index'), params.get('size')])
    ).toEqual([
      ['all', '0'],
      ['all', '0'],
    ]);
  });

  test('a user with only a login: the login as title and handle, no badge, no rows', async () => {
    serve('/api/v1/users/name/:name', () => ({
      body: { id: AARON.id, name: 'laura', email: '' },
    }));
    serveCounts(() => 0);
    await openUserCard('laura');

    await expect
      .element(page.getByTestId('user-popover-card').getByTestId('user-name'))
      .toHaveTextContent('laura');
    await expect
      .element(page.getByTestId('context-card-path'))
      .toHaveTextContent('@laura');

    await expectPills(['Owns:0', 'Follows:0']);

    expect(page.getByTestId('context-card-title-badge').query()).toBeNull();
    expect(page.getByTestId('context-card-rows').query()).toBeNull();
  });

  test('the user title stays empty until the user loads, never the login', async () => {
    let release: () => void = () => undefined;
    const held = new Promise<void>((resolve) => {
      release = resolve;
    });
    worker.use(
      http.get('/api/v1/users/name/:name', async ({ request }) => {
        if (new URL(request.url).searchParams.get('fields') === USER_FIELDS) {
          await held;
        }

        return HttpResponse.json(AARON);
      })
    );
    serveCounts(() => 0);
    await openUserCard('aaron_johnson0');
    const title = page
      .getByTestId('user-popover-card')
      .getByTestId('user-name');

    await expect.element(title).toBeInTheDocument();

    expect(title.element()).toHaveTextContent(/^$/);

    release();

    await expect.element(title).toHaveTextContent('Aaron Johnson');
  });

  test('a user that cannot be read is named by its login', async () => {
    serve('/api/v1/users/name/:name', () => ({
      body: { code: 404, message: 'not found' },
      status: 404,
    }));
    await openUserCard('gone.user');

    await expect
      .element(page.getByTestId('user-popover-card').getByTestId('user-name'))
      .toHaveTextContent('gone.user');
    await expect
      .element(page.getByTestId('context-card-description'))
      .toBeVisible();
    // A login is a name, never a path: no "gone" breadcrumb.
    expect(page.getByTestId('context-card-path').query()).toBeNull();
  });

  test('clicking the title does not reach a clickable row around the trigger', async () => {
    serve('/api/v1/users/name/:name', () => ({ body: AARON }));
    serveCounts(() => 0);
    const onRowClick = vi.fn();
    renderWithApp(
      <div onClick={onRowClick}>
        <UserPopOverCard showUserName userName="aaron_johnson0" />
      </div>,
      { url: '/', path: '/' }
    );
    await openCard(() => page.getByTestId('aaron_johnson0'));
    const title = page
      .getByTestId('user-popover-card')
      .getByTestId('user-name');

    await expect.element(title).toHaveTextContent('Aaron Johnson');

    await title.click();

    await expect
      .poll(() => window.location.pathname)
      .toContain('aaron_johnson0');
    expect(onRowClick).not.toHaveBeenCalled();
  });

  test('inside the Settings modal the title runs the caller, not the link', async () => {
    serve('/api/v1/users/name/:name', () => ({ body: AARON }));
    serveCounts(() => 0);
    const onTitleClick = vi.fn();
    await openUserCard('aaron_johnson0', OwnerType.USER, onTitleClick);
    const title = page
      .getByTestId('user-popover-card')
      .getByTestId('user-name');

    await expect.element(title).toHaveTextContent('Aaron Johnson');

    await title.click();

    expect(onTitleClick).toHaveBeenCalledTimes(1);
    expect(window.location.pathname).toBe('/');
  });

  test('a team shows its type, Joinable, users, sub-teams, parents and default roles', async () => {
    const requested = serve('/api/v1/teams/name/:name', () => ({
      body: {
        id: SALES.id,
        name: 'Sales',
        teamType: 'Department',
        isJoinable: true,
        userCount: 48,
        childrenCount: 3,
        parents: [ORGANIZATION],
        defaultRoles: [CONSUMER],
      },
    }));
    await openUserCard('Sales', OwnerType.TEAM);

    await expect
      .element(page.getByTestId('user-popover-card').getByTestId('team-name'))
      .toHaveTextContent('Sales');
    await expect
      .element(page.getByTestId('context-card-visual'))
      .toHaveTextContent('Department');
    await expect
      .element(page.getByTestId('context-card-visual'))
      .toHaveTextContent('Joinable');

    await expectPills(['Users:48', 'Sub Teams:3']);

    await expect
      .element(page.getByTestId('context-card-path'))
      .toHaveTextContent('Organization');
    await expect
      .element(page.getByTestId('context-card-row-default-roles'))
      .toHaveTextContent('Data Consumer');

    expect(
      cardRequests(
        requested,
        'userCount,childrenCount,defaultRoles,parents'
      ).map((params) => params.get('include'))
    ).toEqual(['all']);
  });

  test('a team with only a name: no badges, no path, no rows', async () => {
    serve('/api/v1/teams/name/:name', () => ({
      body: { id: SALES.id, name: 'Ops' },
    }));
    await openUserCard('Ops', OwnerType.TEAM);

    await expect
      .element(page.getByTestId('user-popover-card').getByTestId('team-name'))
      .toHaveTextContent('Ops');

    expect(page.getByTestId('context-card-visual').query()).toBeNull();
    expect(page.getByTestId('context-card-path').query()).toBeNull();
    expect(page.getByTestId('context-card-rows').query()).toBeNull();
  });

  test('a role shows its policies and teams, and its users counted by search', async () => {
    const requested = serve('/api/v1/roles/name/:name', () => ({
      body: {
        id: STEWARD.id,
        name: 'DataSteward',
        displayName: 'Data Steward',
        policies: [1, 2, 3, 4].map((i) => ref(`30${i}`, 'policy', `p${i}`)),
        teams: [SALES, MARKETING, ref('305', 'team', 'Finance')],
      },
    }));
    const searched = serveCounts(() => 22);
    await openEntityCard(EntityType.ROLE, 'DataSteward');

    await expectTitle('Data Steward');
    await expectPills(['Policies:4', 'Users:22', 'Teams:3']);

    expect(requested.map((params) => params.get('fields'))).toEqual([
      'policies,teams',
    ]);
    expect(
      searched.map((params) => [params.get('index'), params.get('size')])
    ).toEqual([['user', '0']]);
  });

  test('a role with only a name shows its user count and nothing else', async () => {
    serve('/api/v1/roles/name/:name', () => ({
      body: { id: STEWARD.id, name: 'Empty' },
    }));
    serveCounts(() => 0);
    await openEntityCard(EntityType.ROLE, 'Empty');

    await expectTitle('Empty');
    await expectPills(['Users:0']);

    expect(
      page.getByTestId('context-card-pills').element()
    ).not.toHaveTextContent('Policies');
  });

  test('a persona shows its user count and domains, without listing its users', async () => {
    const requested = serve('/api/v1/personas/name/:name', () => ({
      body: {
        id: ENGINEER.id,
        name: 'DataEngineer',
        displayName: 'Data Engineer',
        userCount: 64,
        domains: [ENGINEERING, SALES_DOMAIN],
      },
    }));
    await openEntityCard(EntityType.PERSONA, 'DataEngineer');

    await expectTitle('Data Engineer');
    await expectPills(['Users:64']);

    await expect
      .element(page.getByTestId('context-card-row-domains'))
      .toHaveTextContent('Data Engineering');

    expect(requested.map((params) => params.get('fields'))).toEqual([
      'userCount,domains',
    ]);
  });

  test('a persona with only a name has no pills and no rows', async () => {
    serve('/api/v1/personas/name/:name', () => ({
      body: { id: ENGINEER.id, name: 'Analyst' },
    }));
    await openEntityCard(EntityType.PERSONA, 'Analyst');

    await expectTitle('Analyst');

    await expect
      .element(page.getByTestId('context-card-pills'))
      .not.toBeInTheDocument();

    expect(page.getByTestId('context-card-rows').query()).toBeNull();
  });

  test('a bot shows its bot user and the roles read from that user', async () => {
    const bots = serve('/api/v1/bots/name/:name', () => ({
      body: { id: BOT_USER.id, name: 'ingestion-bot', botUser: BOT_USER },
    }));
    const users = serve('/api/v1/users/name/:name', () => ({
      body: { ...BOT_USER, roles: [INGESTION_ROLE] },
    }));
    await openEntityCard(EntityType.BOT, 'ingestion-bot');

    await expectTitle('ingestion-bot');
    await expectPills(['Roles:Ingestion Bot Role']);

    await expect
      .element(page.getByTestId('context-card-row-bot-user'))
      .toHaveTextContent('ingestion-bot');

    expect(
      bots.map((params) => [params.get('fields'), params.get('include')])
    ).toEqual([['botUser', 'all']]);
    expect(cardRequests(users, 'roles')).toHaveLength(1);
  });

  test('a bot with no bot user has no roles to read and no rows', async () => {
    serve('/api/v1/bots/name/:name', () => ({
      body: { id: BOT_USER.id, name: 'orphan-bot' },
    }));
    await openEntityCard(EntityType.BOT, 'orphan-bot');

    await expectTitle('orphan-bot');

    await expect
      .element(page.getByTestId('context-card-pills'))
      .not.toBeInTheDocument();

    expect(page.getByTestId('context-card-rows').query()).toBeNull();
  });
});
