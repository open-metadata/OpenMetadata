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
import { TeamType } from '../../../generated/entity/teams/team';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { HierarchyNode, serveTeamHierarchy } from '../fixtures/teams';
import { DATA_CONSUMER_ROLE, person, serveUsers } from '../fixtures/users';
import { worker } from '../msw';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const PASSWORD = 'User@Pw-123456';

const team = (
  n: number,
  name: string,
  teamType: TeamType,
  children: HierarchyNode[] = []
): HierarchyNode => ({
  id: `0a8f0c1e-0000-4000-8000-0000000004${String(n).padStart(2, '0')}`,
  name,
  fullyQualifiedName: name,
  displayName: name,
  teamType,
  children,
});
const GROUP = team(1, 'pw_group', TeamType.Group);
const DEPARTMENT = team(2, 'pw_department', TeamType.Department, [GROUP]);
const DIVISION = team(3, 'pw_division', TeamType.Division, [DEPARTMENT]);
const BUSINESS_UNIT = team(4, 'pw_bu', TeamType.BusinessUnit, [DIVISION]);
const LONE_DIVISION = team(5, 'pw_lone_division', TeamType.Division);
const HIERARCHY = [BUSINESS_UNIT, LONE_DIVISION];

const PERSONA = {
  id: '0a8f0c1e-0000-4000-8000-000000000501',
  name: 'pw_persona',
  fullyQualifiedName: 'pw_persona',
  displayName: 'PW Persona',
};

const openCreateUser = async () => {
  const server = serveUsers([person(1)], {
    personas: [{ ...PERSONA, type: 'persona' }],
  });
  const hierarchyRequests = serveTeamHierarchy(HIERARCHY);
  worker.use(
    http.get('/api/v1/roles/search', () =>
      HttpResponse.json({ data: [DATA_CONSUMER_ROLE], paging: { total: 1 } })
    ),
    http.get('/api/v1/personas', () =>
      HttpResponse.json({ data: [PERSONA], paging: { total: 1 } })
    ),
    http.get('/api/v1/users/generateRandomPwd', () =>
      HttpResponse.json(PASSWORD)
    )
  );
  // The password fields show only for basic (or LDAP) sign-in.
  useApplicationStore.setState({
    authConfig: {
      provider: AuthProvider.Basic,
      providerName: 'basic',
      scope: '',
    },
  });
  // Opened from the Users list, as a user would: after a save the page goes
  // back in history, which must land on the list rather than leave the app.
  await renderApp('/settings/members/users');

  await expect
    .element(page.getByTestId('add-user'), { timeout: scaled(60_000) })
    .toBeVisible();

  await userEvent.click(page.getByTestId('add-user'));

  await expect
    .element(page.getByTestId('create-user-form'), { timeout: scaled(60_000) })
    .toBeVisible();

  return { ...server, hierarchyRequests };
};

const fillUser = async (email: string, name: string) => {
  await userEvent.fill(page.getByTestId('email'), email);
  await userEvent.fill(page.getByTestId('displayName'), name);
  await userEvent.click(
    page
      .getByTestId('create-user-form')
      .getByCSS('.om-block-editor[contenteditable="true"]')
  );
  await userEvent.keyboard('Adding new user');
  await userEvent.click(page.getByTestId('password-create'));
  await userEvent.fill(page.getByTestId('password'), PASSWORD);
  await userEvent.fill(page.getByTestId('confirmPassword'), PASSWORD);
};

describe('Create user', suiteTimeout(150_000), () => {
  test('creates a user with the role picked, then returns to the list', async () => {
    const server = await openCreateUser();
    await fillUser('pw_new@example.com', 'pw_new');
    const roles = page.getByTestId('roles-dropdown').getByRole('combobox');
    await userEvent.click(roles);
    await userEvent.fill(roles, 'Data');
    await userEvent.click(
      page.getByRole('option', { name: 'Data Consumer', exact: true })
    );
    await userEvent.keyboard('{Escape}');
    await userEvent.click(page.getByTestId('save-user'));

    await expect.poll(() => server.creates.length).toBe(1);

    expect(server.creates[0]).toMatchObject({
      email: 'pw_new@example.com',
      displayName: 'pw_new',
      password: PASSWORD,
      confirmPassword: PASSWORD,
      roles: [DATA_CONSUMER_ROLE.id],
    });
    await expect.poll(currentUrl).toBe('/settings/members/users');
  });

  test('creates a user with the persona picked', async () => {
    const server = await openCreateUser();
    await fillUser('pw_persona_user@example.com', 'pw_persona_user');
    const personas = page
      .getByTestId('personas-dropdown')
      .getByRole('combobox');
    await userEvent.click(personas);
    await userEvent.click(
      page.getByRole('option', { name: PERSONA.displayName, exact: true })
    );
    await userEvent.keyboard('{Escape}');
    await userEvent.click(page.getByTestId('save-user'));

    await expect.poll(() => server.creates.length).toBe(1);

    expect(server.creates[0].personas).toEqual([
      expect.objectContaining({ id: PERSONA.id, type: 'persona' }),
    ]);

    await expect.poll(currentUrl).toBe('/settings/members/users');

    await userEvent.click(page.getByTestId('pw_persona_user'));

    await expect
      .element(
        page
          .getByTestId('persona-details-card')
          .getByRole('link', { name: PERSONA.displayName })
      )
      .toBeVisible();
  });

  test('shows the conflict when the email is already taken, and stays on the form', async () => {
    const server = await openCreateUser();
    await fillUser(person(1).email, person(1).name);
    await userEvent.click(page.getByTestId('save-user'));

    await expect
      .element(page.getByTestId('inline-alert-description'))
      .toHaveTextContent(
        `A user with the name "${
          person(1).name
        }" already exists. Please choose another email.`
      );

    expect(server.creates).toHaveLength(1);
    expect(currentUrl()).toBe('/create-user');
  });
});

describe('Create user › team picker', suiteTimeout(150_000), () => {
  const picker = () => page.getByTestId('team-select-popover');
  const teamSelect = () => page.getByTestId('team-select');
  const searchTeams = async (name: string) => {
    await userEvent.click(teamSelect().getByRole('combobox'));
    await userEvent.fill(teamSelect().getByRole('combobox'), name);
  };

  test('lists a team and every team under it once', async () => {
    const { hierarchyRequests } = await openCreateUser();
    await searchTeams(BUSINESS_UNIT.name);

    // Tree nodes are keyed by team id.
    for (const { id } of [BUSINESS_UNIT, DIVISION, DEPARTMENT, GROUP]) {
      await expect
        .poll(
          () =>
            [
              ...(picker()
                .element()
                .querySelectorAll('[data-testid^="tree-node-"]') ?? []),
            ].filter(
              (node) => node.getAttribute('data-testid') === `tree-node-${id}`
            ).length
        )
        .toBe(1);
    }

    // An admin's picker asks for private teams too.
    expect(hierarchyRequests).toContain('false');
  });

  test('only Group teams can be picked: a parent shows but is not selectable, a childless one is hidden', async () => {
    await openCreateUser();
    // Every team name shares the prefix, so the search lists the whole tree,
    // where a childless non-Group team would show if the rule broke.
    await searchTeams('pw_');
    const department = picker().getByText(DEPARTMENT.name, { exact: true });
    const group = picker().getByText(GROUP.name, { exact: true });

    await expect.element(department).toBeVisible();
    await expect.element(group).toBeVisible();

    expect(picker().getByText(LONE_DIVISION.name).query()).toBeNull();

    await userEvent.click(department);
    await userEvent.click(group);

    // The Group pick settles first; the parent's click was earlier.
    await expect
      .element(
        teamSelect().getByRole('button', { name: `Remove ${GROUP.name}` })
      )
      .toBeVisible();
    await expect
      .element(
        teamSelect().getByRole('button', { name: `Remove ${DEPARTMENT.name}` })
      )
      .not.toBeInTheDocument();
  });
});
