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
 * The shipped Marketplace persona, end to end: an admin customizes its sidebar,
 * Home and Domain page in the visual mode and assigns it to a team, and a
 * member of that team gets all of it.
 */

import { APIRequestContext, expect, Page } from '@playwright/test';
import { DOMAIN_TAGS } from '../../../constant/config';
import { Domain } from '../../../support/domain/Domain';
import { test as isolatedUserTest } from '../../../support/fixtures/isolatedUser';
import { TeamClass } from '../../../support/team/TeamClass';
import { okJson } from '../../../utils/apiResponse';
import { getWorkerAdminAPIContext, uuid } from '../../../utils/common';
import { waitForResponseWithStatus } from '../../../utils/waitHelpers';
import { enableAiAppMode } from '../../Utils/appMode';

const PERSONA = 'MarketplaceConsumer';
const PREVIEW_HASH = `#personas/${PERSONA}`;

const getLayout = async (apiContext: APIRequestContext, fqn: string) =>
  okJson<{ id: string; data: Record<string, unknown> }>(
    await apiContext.get(`/api/v1/docStore/name/${fqn}`),
    `layout ${fqn}`
  );

/** The persona is shared by the server, so the shipped layout is put back. */
const resetLayout = async (apiContext: APIRequestContext) => {
  const [current, shipped] = await Promise.all([
    getLayout(apiContext, `persona.${PERSONA}`),
    getLayout(apiContext, `personaDefault.${PERSONA}`),
  ]);
  const response = await apiContext.patch(`/api/v1/docStore/${current.id}`, {
    data: [{ op: 'replace', path: '/data', value: shipped.data }],
    headers: { 'Content-Type': 'application/json-patch+json' },
  });

  expect(response.status()).toBe(200);
};

const test = isolatedUserTest.extend<{
  assets: { domain: Domain; team: TeamClass };
}>({
  assets: async ({ isolatedUser }, use) => {
    const apiContext = await getWorkerAdminAPIContext();
    const id = uuid();
    const domain = new Domain();
    const team = new TeamClass({
      name: `pw-marketplace-${id}`,
      displayName: `PW Marketplace ${id}`,
      description: 'playwright prebuilt persona',
      teamType: 'Group',
    });
    await Promise.all([
      domain.create(apiContext),
      team.create(apiContext),
      resetLayout(apiContext),
    ]);
    // Joining a team, unlike creating it with members, refreshes the search
    // document the members table reads.
    await okJson(
      await apiContext.put(`/api/v1/teams/${team.responseData.id}/users`, {
        data: [{ id: isolatedUser.responseData.id, type: 'user' }],
      }),
      'add the user to the team'
    );

    await use({ domain, team });

    await resetLayout(apiContext);
    await team.delete(apiContext);
    await domain.delete(apiContext);
  },
});

test.use({ storageState: 'playwright/.auth/admin.json' });

const assignTeam = async (page: Page, team: TeamClass) => {
  await page.getByTestId('add-persona-users').click();
  // The picker opens on Users when someone already has the persona.
  await page
    .getByTestId('select-owner-tabs')
    .getByRole('tab', { name: /^Teams/ })
    .click();
  const teamsPanel = page.getByTestId('owner-select-teams-panel');
  await teamsPanel
    .getByTestId('owner-select-teams-search-bar')
    .fill(team.data.displayName);
  await teamsPanel
    .getByTestId('owner-option')
    .filter({ hasText: team.data.displayName })
    .click();

  const teamPatch = waitForResponseWithStatus(
    page,
    (response) =>
      response.url().includes(`/api/v1/teams/${team.responseData.id}`) &&
      response.request().method() === 'PATCH',
    200
  );
  await teamsPanel.getByTestId('selectable-list-update-btn').click();
  await teamPatch;
};

test(
  'a team gets the sidebar, Home and Domain page customized for the Marketplace persona',
  { tag: [DOMAIN_TAGS.PLATFORM] },
  async ({ page, isolatedUser, isolatedUserPage, assets }) => {
    test.slow();
    const { domain, team } = assets;
    await enableAiAppMode(page);

    await test.step('customize the sidebar, Home and Domain page', async () => {
      await page.goto('/#personas');
      await page.getByTestId(`prebuilt-persona-card-${PERSONA}`).click();
      await page.getByTestId('customize-template').click();

      await expect(page.getByTestId('persona-customize-app')).toBeVisible();
      await expect(page.getByTestId('persona-customize-save')).toBeDisabled();

      await page
        .getByTestId('sidebar-remove-marketplace.data-products')
        .click();
      await page
        .getByTestId('remove-widget-KnowledgePanel.DataProducts')
        .click();

      await page
        .getByTestId('sidebar-draft-tree')
        .getByText('Domains', { exact: true })
        .click();
      await page.getByTestId('card-view-toggle').click();
      await page
        .getByTestId('entity-card')
        .filter({ hasText: 'Engineering' })
        .click();

      await expect(page.getByTestId('persona-customize-title')).toHaveText(
        'Domain page'
      );

      await page.getByTestId('tab-assets').click();
      await page.getByRole('menuitem', { name: 'Hide' }).click();
    });

    await test.step('save everything in one write', async () => {
      const layoutWrites: string[] = [];
      page.on('request', (request) => {
        if (
          request.url().includes('/api/v1/docStore') &&
          request.method() !== 'GET'
        ) {
          layoutWrites.push(request.method());
        }
      });
      const saved = waitForResponseWithStatus(
        page,
        (response) =>
          response.url().includes('/api/v1/docStore') &&
          response.request().method() === 'PATCH',
        200
      );
      await page.getByTestId('persona-customize-save').click();
      await saved;

      await expect(page.getByTestId('persona-customize-save')).toBeDisabled();
      expect(layoutWrites).toEqual(['PATCH']);
    });

    await test.step('assign the team', async () => {
      await page.getByTestId('persona-customize-close').click();
      await expect(page).toHaveURL(new RegExp(`${PREVIEW_HASH}$`));
      await assignTeam(page, team);

      await expect(
        page.getByTestId(`added-via-${isolatedUser.responseData.name}`)
      ).toHaveText(`Team: ${team.data.displayName}`);
    });

    await test.step('a member of the team gets it all', async () => {
      await enableAiAppMode(isolatedUserPage);
      await isolatedUserPage.goto('/');

      await expect(
        isolatedUserPage.getByTestId('ask-nav-item-marketplace.domains')
      ).toBeVisible();
      await expect(
        isolatedUserPage.getByTestId('ask-nav-item-marketplace.data-products')
      ).toHaveCount(0);
      await expect(
        isolatedUserPage.getByTestId('KnowledgePanel.Domains')
      ).toBeVisible();
      await expect(
        isolatedUserPage.getByTestId('KnowledgePanel.DataProducts')
      ).toHaveCount(0);

      await isolatedUserPage
        .getByTestId('ask-nav-item-marketplace.domains')
        .click();

      await expect(
        isolatedUserPage.getByTestId('card-view-container')
      ).toBeVisible();

      await isolatedUserPage.goto(
        `/domain/${encodeURIComponent(domain.responseData.fullyQualifiedName)}`
      );

      await expect(
        isolatedUserPage.getByRole('tab', { name: 'Documentation' })
      ).toBeVisible();
      await expect(
        isolatedUserPage.getByRole('tab', { name: 'Assets' })
      ).toHaveCount(0);
    });
  }
);
