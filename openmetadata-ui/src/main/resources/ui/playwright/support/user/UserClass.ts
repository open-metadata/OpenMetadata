/*
 *  Copyright 2024 Collate.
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
import { APIRequestContext, expect, Page } from '@playwright/test';
import { Operation } from 'fast-json-patch';
import {
  DATA_CONSUMER_RULES,
  DATA_STEWARD_RULES,
  SYSTEM_POLICY_NAMES,
} from '../../constant/permission';
import {
  assertFulfilled,
  deleteFixtureEntity,
  okJson,
  withNotFoundRetry,
} from '../../utils/apiResponse';
import { signInViaApi } from '../../utils/apiSignIn';
import {
  disableEtagConditionalReads,
  disableRoutePrefetch,
  generateRandomUsername,
  suppressAiModeIntroVideo,
  suppressWelcomeScreen,
  uuid,
} from '../../utils/common';
import { PolicyClass, PolicyRulesType } from '../access-control/PoliciesClass';
import { RolesClass } from '../access-control/RolesClass';
import { UserResponseDataType } from '../entity/Entity.interface';
import { TeamClass } from '../team/TeamClass';

// Mirrors REDIRECT_PATHNAME in src/constants/router.constants.ts, which specs
// may not import.
const REDIRECT_COOKIE_NAME = 'redirectUrlPath';

export type UserData = {
  email: string;
  firstName: string;
  lastName: string;
  password: string;
};

export class UserClass {
  data: UserData;

  responseData: UserResponseDataType = {} as UserResponseDataType;
  private isExistingUser = false;
  // Every policy, role and team the set*Role / setCustomRulePolicy methods have
  // created for this user, in creation order. delete() removes them.
  private accessControlEntities: (PolicyClass | RolesClass | TeamClass)[] = [];
  isAdmin: boolean;

  constructor(data?: UserData, isAdmin = false) {
    this.data = data ?? generateRandomUsername();
    this.isAdmin = isAdmin;
  }

  async create(apiContext: APIRequestContext, assignRole = true) {
    const dataConsumerRoleResponse = await apiContext.get(
      '/api/v1/roles/name/DataConsumer'
    );

    const dataConsumerRole = await okJson(
      dataConsumerRoleResponse,
      'UserClass.create'
    );

    const response = await apiContext.post('/api/v1/users/signup', {
      data: this.data,
    });

    if (response.ok()) {
      this.responseData = await response.json();
    } else {
      const body = await response.text();

      if (
        response.status() === 400 &&
        body.includes('User with Email Already Exists')
      ) {
        const userName = this.data.email.split('@')[0];
        const existing = await apiContext.get(
          `/api/v1/users/name/${userName}?fields=id,name,email,displayName,isAdmin,roles`
        );

        if (!existing.ok()) {
          throw new Error(
            `UserClass.create() fallback fetch failed with status ${existing.status()}: ${await existing.text()}`
          );
        }

        this.responseData = await existing.json();
        this.isExistingUser = true;
      } else {
        throw new Error(
          `UserClass.create() failed with status ${response.status()}: ${body}`
        );
      }
    }
    if (assignRole && !this.isExistingUser) {
      if (this.isAdmin) {
        const { entity } = await this.patch({
          apiContext,
          patchData: [
            {
              op: 'replace',
              path: '/isAdmin',
              value: true,
            },
          ],
        });

        return entity;
      } else {
        const { entity } = await this.patch({
          apiContext,
          patchData: [
            {
              op: 'add',
              path: '/roles/0',
              value: {
                id: dataConsumerRole.id,
                type: 'role',
                name: dataConsumerRole.name,
              },
            },
          ],
        });

        return entity;
      }
    }

    return this.responseData;
  }

  async patch({
    apiContext,
    patchData,
  }: {
    apiContext: APIRequestContext;
    patchData: Operation[];
  }) {
    const response = await withNotFoundRetry(() =>
      apiContext.patch(`/api/v1/users/${this.responseData.id}`, {
        data: patchData,
        headers: {
          'Content-Type': 'application/json-patch+json',
        },
      })
    );

    this.responseData = await okJson(response, 'UserClass.patch');

    return {
      entity: this.responseData,
    };
  }

  async setAdminRole(apiContext: APIRequestContext) {
    return this.patch({
      apiContext,
      patchData: [
        {
          op: 'replace',
          path: '/isAdmin',
          value: true,
        },
      ],
    });
  }

  async setCustomRulePolicy(
    apiContext: APIRequestContext,
    rules: PolicyRulesType[],
    prefix: string
  ) {
    const id = uuid();
    const policy = new PolicyClass();
    const role = new RolesClass();

    await policy.create(apiContext, rules);
    this.accessControlEntities.push(policy);
    await role.create(apiContext, [policy.responseData.name]);
    this.accessControlEntities.push(role);
    const team = new TeamClass({
      name: `${prefix}-${id}`,
      displayName: `${prefix} Team ${id}`,
      description: `${prefix} team description`,
      teamType: 'Group',
      users: [this.responseData.id],
      defaultRoles: role.responseData.id ? [role.responseData.id] : [],
      policies: policy.responseData.id ? [policy.responseData.id] : [],
    });
    await team.create(apiContext);
    this.accessControlEntities.push(team);
  }

  async setDataConsumerRole(apiContext: APIRequestContext) {
    const id = uuid();
    const dataConsumerPolicy = new PolicyClass();
    const dataConsumerRoles = new RolesClass();

    await dataConsumerPolicy.create(apiContext, DATA_CONSUMER_RULES);
    this.accessControlEntities.push(dataConsumerPolicy);
    await dataConsumerRoles.create(apiContext, [
      dataConsumerPolicy.responseData.name,
      SYSTEM_POLICY_NAMES.taskAuthorPolicy,
    ]);
    this.accessControlEntities.push(dataConsumerRoles);
    const dataConsumerTeam = new TeamClass({
      name: `PW%data_consumer_team-${id}`,
      displayName: `PW Data Consumer Team ${id}`,
      description: 'playwright data consumer team description',
      teamType: 'Group',
      users: [this.responseData.id],
      defaultRoles: dataConsumerRoles.responseData.id
        ? [dataConsumerRoles.responseData.id]
        : [],
    });
    await dataConsumerTeam.create(apiContext);
    this.accessControlEntities.push(dataConsumerTeam);
  }

  async setDataStewardRole(apiContext: APIRequestContext) {
    const id = uuid();
    const dataStewardPolicy = new PolicyClass();
    const dataStewardRoles = new RolesClass();

    await dataStewardPolicy.create(apiContext, DATA_STEWARD_RULES);
    this.accessControlEntities.push(dataStewardPolicy);
    await dataStewardRoles.create(apiContext, [
      dataStewardPolicy.responseData.name,
    ]);
    this.accessControlEntities.push(dataStewardRoles);
    const dataStewardTeam = new TeamClass({
      name: `PW%data_steward_team-${id}`,
      displayName: `PW Data Steward Team ${id}`,
      description: 'playwright data steward team description',
      teamType: 'Group',
      users: [this.responseData.id],
      defaultRoles: dataStewardRoles.responseData.id
        ? [dataStewardRoles.responseData.id]
        : [],
    });
    await dataStewardTeam.create(apiContext);
    this.accessControlEntities.push(dataStewardTeam);
  }

  async delete(apiContext: APIRequestContext, hardDelete = true) {
    // One failed delete must not strand the rest, or the user.
    const results: PromiseSettledResult<unknown>[] = [];
    for (const entity of this.accessControlEntities) {
      results.push(...(await Promise.allSettled([entity.delete(apiContext)])));
    }
    this.accessControlEntities = [];

    const response = await deleteFixtureEntity(
      apiContext,
      `/api/v1/users/${this.responseData.id}?recursive=false&hardDelete=${hardDelete}`
    );
    assertFulfilled(results);

    return response.body;
  }

  getUserName() {
    return this.responseData.name;
  }

  getUserDisplayName() {
    return this.responseData.displayName ?? this.responseData.name;
  }

  async login(
    page: Page,
    userName = this.data.email,
    password = this.data.password,
    options: { suppressWelcomeScreen?: boolean } = {}
  ) {
    const { suppressWelcomeScreen: shouldSuppressWelcomeScreen = true } =
      options;

    // Seed `loggedInUsers` before the first navigation so the landing-page
    // welcome banner never renders for this session. Prefer the authoritative
    // entity name from create(); fall back to the login email's local-part
    // (the server-assigned username) for a pure login such as admin. Tests that
    // exercise the welcome banner itself (e.g. Tour) opt out with
    // `suppressWelcomeScreen: false`.
    if (shouldSuppressWelcomeScreen) {
      await suppressWelcomeScreen(page, this.responseData?.name ?? userName);
    }
    await suppressAiModeIntroVideo(page, this.responseData?.name ?? userName);

    await page.goto('/signin', { waitUntil: 'domcontentloaded' });
    try {
      await page.waitForURL('**/signin', {
        waitUntil: 'domcontentloaded',
        timeout: 5000,
      });
    } catch {
      await page.context().clearCookies();
      await page.goto('/signin', { waitUntil: 'domcontentloaded' });
      await page.waitForURL('**/signin', { waitUntil: 'domcontentloaded' });
    }
    await page.waitForLoadState('domcontentloaded');
    const emailInput = page.locator('input[name="email"]');
    await emailInput.waitFor({ state: 'visible' });
    await emailInput.fill(userName);
    await emailInput.press('Tab');
    await page.fill('input[name="password"]', password);
    const loginRes = page.waitForResponse('/api/v1/auth/login');
    await page.getByTestId('login').click();
    await loginRes;
    await page
      .waitForURL((url) => !url.pathname.includes('/signin'), {
        waitUntil: 'domcontentloaded',
        timeout: 60000,
      })
      .catch(() => undefined);
    await page.waitForLoadState('domcontentloaded').catch(() => undefined);

    await this.completeSignIn(page);
  }

  /**
   * Everything a signed-in page owes its caller once the session exists.
   *
   * Shared by {@link login} and {@link signIn} so the two differ only in how
   * the session is established. Call sites depend on all three: conditional
   * reads off (so a test sees fresh entity state rather than a 304), the
   * getting-started dialog dismissed, and the sidebar collapsed — the last one
   * changes page geometry, so a sign-in path that skipped it would move every
   * locator in the spec.
   */
  protected async completeSignIn(page: Page) {
    // After sign-in the app navigates to the stored path and leaves that cookie
    // alive for one more second; a page opened inside that second is sent to
    // the stored path instead of its own URL.
    await expect
      .poll(
        async () =>
          (
            await page.context().cookies()
          ).some(({ name }) => name === REDIRECT_COOKIE_NAME),
        { message: 'the post-login redirect cookie should expire' }
      )
      .toBe(false);

    await disableEtagConditionalReads(page);
    await disableRoutePrefetch(page);

    const modal = await page
      .getByRole('dialog')
      .locator('div')
      .filter({ hasText: 'Getting Started' })
      .nth(1)
      .isVisible();

    if (modal) {
      await page.getByRole('dialog').getByRole('img').first().click();
    }

    // Collapse the left side bar after logging in if it's open
    const leftNavBar = page.getByTestId('left-sidebar');

    const hasOpenClass = await leftNavBar
      .evaluate((el) => el.classList.contains('sidebar-open'), null, {
        timeout: 10000,
      })
      .catch(() => false);

    if (hasOpenClass) {
      await page.getByTestId('sidebar-toggle').dispatchEvent('click');
    }
  }

  /**
   * The same signed-in page as {@link login}, established through the API
   * instead of the sign-in form.
   *
   * Prefer this everywhere except a spec that is testing the form itself.
   * `login()` performs nine UI interactions before the test has done anything;
   * this performs one POST. Everything after the session exists is identical —
   * both funnel through {@link completeSignIn} — so swapping a call site over
   * changes how the page got signed in and nothing else.
   *
   * Returns the access token, so callers that also need an API context can
   * build one without a second round trip.
   */
  async signIn(
    page: Page,
    userName = this.data.email,
    password = this.data.password,
    options: { suppressWelcomeScreen?: boolean; landingPath?: string } = {}
  ): Promise<string> {
    const token = await signInViaApi(page, {
      email: userName,
      password,
      userName: this.responseData?.name ?? userName,
      suppressWelcome: options.suppressWelcomeScreen ?? true,
      landingPath: options.landingPath,
    });

    await this.completeSignIn(page);

    return token;
  }

  async logout(page: Page) {
    await page.getByTestId('app-bar-item-logout').click();

    // Wait for logout confirmation modal specifically
    await page
      .getByRole('dialog')
      .filter({ hasText: 'Are you sure you want' })

      .waitFor({ state: 'visible' });

    const waitLogout = page.waitForResponse(
      (response) =>
        response.url().includes('/api/v1/users/logout') &&
        response.request().method() === 'POST'
    );
    const waitSigninNavigation = page.waitForURL('**/signin', {
      waitUntil: 'domcontentloaded',
    });

    // Block analytics collect calls to prevent 401 errors that cause
    // page context to close in fast environments (AUT)
    await page.route('**/analytics/web/events/collect', (route) => {
      route.abort();
    });

    await page.getByTestId('confirm-logout').click();

    // Wait for both logout API and navigation to complete
    await Promise.all([waitLogout, waitSigninNavigation]);

    // Ensure all network requests complete

    // Clean up the route interception
    await page.unroute('**/analytics/web/events/collect');
  }
}
