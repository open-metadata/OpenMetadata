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
import { AI_APP_MODE } from '../../../constants/appMode.constants';
import { Operation } from '../../../generated/entity/policies/policy';
import { useAppModeStore } from '../../../hooks/useAppMode';
import { PermissionDebugInfo } from '../../../rest/permissionAPI';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { ADMIN, Persona, servePersona } from '../fixtures/personas';
import { ORGANIZATION, serveTeamTree } from '../fixtures/teams';
import { ADMIN_USER } from '../fixtures/user';
import { person } from '../fixtures/users';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { signInWithPassword } from '../session';
import {
  renderSettings,
  resetSettingsModalAfterEach,
} from '../settings/settingsModal';
import { scaled, suiteTimeout } from '../timeouts';

resetSettingsModalAfterEach();

const DOMAIN = {
  id: '0a8f0c1e-0000-4000-8000-000000000701',
  type: 'domain',
  name: 'pw_domain',
  fullyQualifiedName: 'pw_domain',
  displayName: 'PW Domain',
};
const ORG_REF = {
  id: ORGANIZATION.id,
  type: 'team',
  name: ORGANIZATION.name,
  fullyQualifiedName: ORGANIZATION.fullyQualifiedName,
  displayName: ORGANIZATION.displayName,
};
/** A non-admin whose role grants view on everything and edit on nothing. */
const VIEWER: Persona = {
  user: person(1, { teams: [ORG_REF] }),
  allowed: [Operation.ViewAll],
};
/** A non-admin with a deny rule on viewing users. */
const NO_USER_VIEW: Persona = {
  user: person(2),
  allowed: [Operation.ViewAll],
  deniedOn: { user: [Operation.ViewAll] },
};
const NEW_PASSWORD = 'NewUser@OMD456';

const DEBUG_INFO: PermissionDebugInfo = {
  user: { id: ADMIN_USER.id, type: 'user', name: ADMIN_USER.name },
  directRoles: [],
  teamPermissions: [
    {
      team: ORG_REF,
      teamHierarchy: [ORG_REF],
      rolePermissions: [],
      directPolicies: [],
      teamType: 'Organization',
      hierarchyLevel: 0,
    },
  ],
  inheritedPermissions: [],
  summary: {
    totalRoles: 0,
    totalPolicies: 0,
    totalRules: 0,
    directRoles: 0,
    inheritedRoles: 0,
    teamCount: 1,
    maxHierarchyDepth: 0,
    effectiveOperations: [],
    deniedOperations: [],
  },
};

const servePermissionSummary = () =>
  worker.use(
    http.get('/api/v1/permissions/debug/me', () =>
      HttpResponse.json(DEBUG_INFO)
    )
  );

/**
 * `serve` registers after the persona, whose `/permissions/:resource/:id`
 * handler would otherwise answer `/permissions/debug/me` too.
 */
const openProfile = async (
  persona: Persona = ADMIN,
  serve: () => void = () => undefined
) => {
  servePersona(persona);
  serve();
  await renderSettings('profile', persona.user);

  await expect
    .element(page.getByTestId('profile-details-panel'), {
      timeout: scaled(30_000),
    })
    .toBeVisible();
};

const openPermissions = async (persona: Persona = ADMIN) => {
  await openProfile(persona, servePermissionSummary);
  await userEvent.click(page.getByTestId('profile-nav-permissions'));

  await expect
    .element(page.getByTestId('profile-permissions'))
    .toHaveTextContent('Permission Summary');
};

const passwordInput = (testId: string) =>
  page.getByTestId(testId).getByCSS('input');

const fillPasswords = async (current: string, next: string) => {
  await userEvent.fill(passwordInput('current-password-input'), current);
  await userEvent.fill(passwordInput('new-password-input'), next);
  await userEvent.fill(passwordInput('confirm-password-input'), next);
};

/** `PUT /users/changePassword`, answering with `status`; records each body. */
const serveChangePassword = (status = 200) => {
  const bodies: Record<string, unknown>[] = [];
  worker.use(
    http.put('/api/v1/users/changePassword', async ({ request }) => {
      bodies.push((await request.json()) as Record<string, unknown>);

      return status === 200
        ? HttpResponse.json({})
        : HttpResponse.json(
            { code: 400, message: 'Old Password is not correct' },
            { status }
          );
    })
  );

  return bodies;
};

const openSecurity = async () => {
  signInWithPassword();
  await openProfile();
  await userEvent.click(page.getByTestId('change-password-button'));

  await expect
    .element(page.getByTestId('current-password-input'))
    .toBeVisible();
};

describe('Profile › own profile', suiteTimeout(240_000), () => {
  test('cancelling an edit discards the change', async () => {
    const patches: unknown[] = [];
    worker.use(
      http.patch('/api/v1/users/:id', async ({ request }) => {
        patches.push(await request.json());

        return HttpResponse.json({});
      })
    );
    await openProfile({
      ...ADMIN,
      user: { ...ADMIN_USER, domains: [DOMAIN] },
    });
    const domains = page.getByTestId('domains');

    await expect.element(domains).toHaveTextContent(DOMAIN.displayName);

    await userEvent.click(page.getByTestId('domains-edit'));
    await userEvent.click(
      page
        .getByTestId('domains-multiselect')
        .getByCSS('[data-testid^="domain-tag-"]')
        .getByRole('button')
    );

    await expect
      .element(
        page
          .getByTestId('domains-multiselect')
          .getByCSS('[data-testid^="domain-tag-"]')
      )
      .not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('domains-cancel'));

    await expect.element(domains).toHaveTextContent(DOMAIN.displayName);

    await networkIdle();

    expect(patches).toHaveLength(0);
  });

  test('every permission-source link is routable (no dead "#" links)', async () => {
    await openPermissions();
    const panel = page.getByTestId('profile-permissions');

    await expect
      .element(panel.getByRole('link', { name: 'Organization', exact: true }))
      .toBeVisible();

    const links = panel.getByRole('link').elements();

    expect(links.length).toBeGreaterThan(0);

    for (const link of links) {
      expect(link.getAttribute('href')).not.toBe('#');
    }
  });

  test('a team permission link opens the team in the settings modal', async () => {
    // Only the AI shell routes settings links into the modal.
    useAppModeStore.setState({ currentMode: AI_APP_MODE });
    serveTeamTree([]);
    await openPermissions();

    await userEvent.click(
      page
        .getByTestId('profile-permissions')
        .getByRole('link', { name: 'Organization', exact: true })
    );

    await expect.element(page.getByTestId('team-detail')).toBeVisible();
    expect(location.hash).toMatch(/^#members\/teams\//);
    await expect.element(page.getByTestId('ai-profile-page')).toBeVisible();
    await expect
      .element(page.getByTestId('profile-permissions'))
      .not.toBeInTheDocument();
  });

  test('each nav section shows its own content', async () => {
    worker.use(
      http.get('/api/v1/users/security/token', () =>
        HttpResponse.json({ data: [], paging: { total: 0 } })
      )
    );
    await openProfile(ADMIN, servePermissionSummary);

    await expect
      .element(page.getByTestId('profile-section-profile'))
      .toBeVisible();
    await expect
      .element(page.getByTestId('profile-section-identity'))
      .toHaveTextContent(/Persona/);

    await userEvent.click(page.getByTestId('profile-nav-access-token'));

    await expect.element(page.getByTestId('access-token-row')).toBeVisible();

    await userEvent.click(page.getByTestId('profile-nav-permissions'));

    await expect
      .element(page.getByTestId('profile-permissions'))
      .toHaveTextContent('Permission Summary');
  });

  test('Escape closes the settings modal', async () => {
    await openProfile();

    await userEvent.keyboard('{Escape}');

    await expect
      .element(page.getByTestId('ai-profile-page'))
      .not.toBeInTheDocument();
    expect(location.hash).toBe('');
  });
});

describe('Profile › personal space permissions', suiteTimeout(240_000), () => {
  test('a non-admin viewer can browse but cannot edit admin fields', async () => {
    await openProfile(VIEWER, servePermissionSummary);

    await expect.element(page.getByTestId('persona-locked')).toBeVisible();
    await expect
      .element(page.getByTestId('default-persona-edit'))
      .toBeVisible();
    expect(page.getByTestId('persona-edit').query()).toBeNull();
    await expect.element(page.getByTestId('domains')).toBeVisible();
    expect(page.getByTestId('domains-edit').query()).toBeNull();

    worker.use(
      http.get('/api/v1/personas/search', () =>
        HttpResponse.json({ data: [], paging: { total: 0 } })
      )
    );
    await userEvent.click(page.getByTestId('default-persona-edit'));
    const select = page.getByTestId('default-persona-select');

    await expect.element(select).toBeVisible();
    await expect.element(select).not.toHaveAttribute('data-disabled');
    await expect.element(select.getByCSS('input')).toBeEnabled();

    await userEvent.click(page.getByTestId('default-persona-cancel'));
    await userEvent.click(page.getByTestId('profile-nav-permissions'));

    await expect.element(page.getByTestId('teams-locked')).toBeVisible();
    await expect.element(page.getByTestId('roles-locked')).toBeVisible();
    expect(page.getByTestId('teams-edit').query()).toBeNull();
    expect(page.getByTestId('roles-edit').query()).toBeNull();
  });

  test('a user without USER view permission gets the permission error instead of the profile', async () => {
    const userPermissionChecks: string[] = [];
    servePersona(NO_USER_VIEW);
    // The latest handler runs first: record the check, then let the persona answer.
    worker.use(
      http.get('/api/v1/permissions/user/:id', ({ params }) => {
        userPermissionChecks.push(String(params.id));

        return undefined;
      })
    );
    await renderSettings('profile', NO_USER_VIEW.user, {
      ready: 'permission-error-placeholder',
    });

    await expect
      .element(
        page.getByRole('dialog').getByTestId('permission-error-placeholder')
      )
      .toBeVisible();
    expect(page.getByTestId('ai-profile-page').query()).toBeNull();
    expect(page.getByTestId('personal-space').query()).toBeNull();
    expect(userPermissionChecks).toContain(NO_USER_VIEW.user.id);
  });
});

describe('Profile › security', suiteTimeout(240_000), () => {
  test('the Security section offers a change-password action, collapsed by default', async () => {
    signInWithPassword();
    await openProfile();
    const section = page.getByTestId('profile-section-security');

    await expect.element(section).toHaveTextContent(/Password/);
    expect(page.getByTestId('current-password-input').query()).toBeNull();

    await userEvent.click(page.getByTestId('change-password-button'));

    await expect.element(page.getByTestId('new-password-input')).toBeVisible();
    await expect
      .element(page.getByTestId('confirm-password-input'))
      .toBeVisible();
    expect(page.getByTestId('change-password-button').query()).toBeNull();
  });

  test('submission is blocked until the new password meets every requirement', async () => {
    const bodies = serveChangePassword();
    await openSecurity();
    const submit = page.getByTestId('update-password-button');
    const strength = page.getByTestId('password-strength-label');

    await expect.element(submit).toBeDisabled();
    expect(page.getByTestId('password-strength-meter').query()).toBeNull();

    await fillPasswords('Current@OMD123', 'weakpassword');

    await expect.element(strength).toHaveTextContent('Weak');
    await expect.element(submit).toBeDisabled();

    await fillPasswords('Current@OMD123', 'Weakpass1');

    await expect.element(strength).toHaveTextContent('Medium');
    await expect.element(submit).toBeDisabled();

    await fillPasswords('Current@OMD123', NEW_PASSWORD);

    await expect.element(strength).toHaveTextContent('Strong');
    await expect.element(submit).toBeEnabled();

    await userEvent.fill(
      passwordInput('confirm-password-input'),
      `${NEW_PASSWORD}7`
    );

    await expect
      .element(page.getByText("Password Doesn't Match"))
      .toBeVisible();
    await expect.element(submit).toBeDisabled();

    await userEvent.click(page.getByTestId('cancel-change-password-button'));
    const prompt = page.getByTestId('unsaved-changes-popover');

    await expect.element(prompt).toBeVisible();

    await userEvent.click(
      prompt.getByTestId('unsaved-changes-popover-confirm')
    );
    await userEvent.click(page.getByTestId('change-password-button'));

    await expect.element(passwordInput('new-password-input')).toHaveValue('');
    expect(bodies).toHaveLength(0);
  });

  test('a wrong current password is rejected and the form stays open', async () => {
    const bodies = serveChangePassword(400);
    await openSecurity();

    await fillPasswords('Wrong@OMD123', NEW_PASSWORD);
    await userEvent.click(page.getByTestId('update-password-button'));

    await expect
      .element(page.getByText('Old Password is not correct'))
      .toBeVisible();
    expect(bodies).toEqual([
      expect.objectContaining({
        oldPassword: 'Wrong@OMD123',
        newPassword: NEW_PASSWORD,
        confirmPassword: NEW_PASSWORD,
        requestType: 'SELF',
      }),
    ]);
    await expect
      .element(page.getByTestId('current-password-input'))
      .toBeVisible();
    expect(page.getByTestId('change-password-button').query()).toBeNull();
  });
});
