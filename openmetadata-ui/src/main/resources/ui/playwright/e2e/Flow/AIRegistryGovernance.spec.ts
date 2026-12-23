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
import { Page } from '@playwright/test';
import { SearchIndex } from '../../../src/enums/search.enum';
import { DataProduct } from '../../support/domain/DataProduct';
import { Domain } from '../../support/domain/Domain';
import { expect, test } from '../../support/fixtures/isolatedUser';
import { TeamClass } from '../../support/team/TeamClass';
import {
  expectNoRegistryReview,
  followRegistryReview,
  selectedRegistryReview,
  waitForRegistryReviewTask,
} from '../../utils/aiRegistryReview';
import { deleteFixtureEntity, okJson } from '../../utils/apiResponse';
import {
  chooseSelectOption,
  getWorkerAdminAPIContext,
  uuid,
} from '../../utils/common';
import { waitForSearchIndexed } from '../../utils/polling';
import { switchToAiModeViaSidebarSwitcher } from '../Utils/appMode';

async function selectReference(page: Page, field: string, name: string) {
  const input = page.getByRole('combobox', { name: field, exact: true });
  await input.fill(name);
  await page.getByRole('option').filter({ hasText: name }).click();
  await input.press('Escape');
}

test.use({ storageState: 'playwright/.auth/admin.json' });

test(
  'A registered skill can be discovered, linked to a data product and approved by its reviewer',
  { tag: ['@Governance', '@Discovery'] },
  async ({
    page,
    isolatedUser: owner,
    isolatedUserPage: ownerPage,
    freshUserPage,
  }) => {
    test.slow();
    const api = await getWorkerAdminAPIContext();
    const skill = `registry-skill-${uuid()}`;
    const domain = new Domain();
    const product = new DataProduct([domain], `registry-product-${uuid()}`);
    const reviewer = freshUserPage.user;
    const reviewerPage = freshUserPage.page;
    const skillPath = `/ai-registry/aiSkill/${encodeURIComponent(skill)}`;
    let skillId = '';

    try {
      await domain.create(api);
      await product.create(api);
      await Promise.all([
        waitForSearchIndexed(
          api,
          domain.responseData.fullyQualifiedName,
          SearchIndex.DOMAIN
        ),
        waitForSearchIndexed(api, owner.responseData.name, SearchIndex.USER, {
          matchBy: 'nameOrDisplayName',
        }),
        waitForSearchIndexed(
          api,
          reviewer.responseData.name,
          SearchIndex.USER,
          { matchBy: 'nameOrDisplayName' }
        ),
      ]);

      await test.step('Register a draft with a named owner and reviewer', async () => {
        await page.goto('/ai-registry');
        await page
          .getByRole('button', { name: /^Register (?:an )?AI asset$/i })
          .click();
        const form = page.getByTestId('registry-asset-form');
        const assetType = form.getByRole('button', { name: /Asset type/i });
        await chooseSelectOption(
          assetType,
          page.getByRole('option', { name: 'AI Skill', exact: true }),
          assetType.filter({ hasText: 'AI Skill' })
        );
        await form
          .getByRole('textbox', { name: 'Name', exact: true })
          .fill(skill);
        await selectReference(page, 'Owners', owner.responseData.displayName);
        await selectReference(page, 'Domains', domain.responseData.displayName);
        const next = form.getByRole('button', {
          name: 'Continue',
          exact: true,
        });
        await next.click();
        await form
          .getByRole('textbox', { name: 'Instructions' })
          .fill('Describe the selected catalog asset.');
        await next.click();
        await selectReference(
          page,
          'Reviewers',
          reviewer.responseData.displayName
        );
        const created = page.waitForResponse(
          (r) =>
            new URL(r.url()).pathname === '/api/v1/aiSkills' &&
            r.request().method() === 'POST'
        );
        await form.getByRole('button', { name: 'Save as draft' }).click();
        const response = await created;
        expect(response.status()).toBe(201);
        skillId = (await response.json()).id;
        await expect(page).toHaveURL((url) => url.pathname === skillPath);
      });

      await test.step('Find the newly indexed skill in Explore and open its registry detail', async () => {
        await Promise.all([
          waitForSearchIndexed(api, skill, SearchIndex.AI_SKILL),
          waitForSearchIndexed(api, skill, SearchIndex.ALL),
          waitForSearchIndexed(api, skill, SearchIndex.DATA_ASSET),
        ]);
        await page.goto('/explore');
        const search = page
          .getByTestId('navbar-search-container')
          .getByTestId('searchBox');
        await search.fill(skill);
        await search.press('Enter');
        const result = page
          .getByTestId('search-results')
          .getByTestId(`table-data-card_${skill}`)
          .getByTestId('entity-link');
        await expect(result).toHaveText(skill);
        await result.click();
        await expect(page).toHaveURL((url) => url.pathname === skillPath);
      });

      await test.step('Add the skill to the product and follow the reverse link', async () => {
        await page.goto(
          `/dataProduct/${encodeURIComponent(
            product.responseData.fullyQualifiedName
          )}`
        );
        await page.getByTestId('assets').click();
        await page.getByTestId('data-product-details-add-button').click();
        await page.getByTestId('searchbar').fill(skill);
        await page
          .getByTestId(`table-data-card_${skill}`)
          .getByTestId('asset-checkbox')
          .click();
        const added = page.waitForResponse(
          (r) =>
            r.url().endsWith('/assets/add') && r.request().method() === 'PUT'
        );
        await page.getByTestId('save-btn').click();
        await okJson(await added, 'Add registered skill to data product');
        await expect(page.getByTestId('asset-selection-modal')).toBeHidden();
        const asset = page
          .getByTestId(`table-data-card_${skill}`)
          .getByTestId('entity-link');
        await expect(asset).toHaveText(skill);
        const [skillPage] = await Promise.all([
          page.context().waitForEvent('page'),
          asset.click({ button: 'middle' }),
        ]);
        await expect(skillPage).toHaveURL((url) => url.pathname === skillPath);
        await skillPage
          .getByRole('link', { name: product.data.displayName })
          .click();
        await expect(
          skillPage.getByTestId('entity-header-display-name')
        ).toHaveText(product.data.displayName);
        await skillPage.close();
      });

      await test.step('Submit from the catalog deep link as the non-admin owner', async () => {
        await ownerPage.goto(skillPath);
        const submitted = ownerPage.waitForResponse(
          (r) =>
            r.url().endsWith('/submitForReview') &&
            r.request().method() === 'POST'
        );
        await ownerPage
          .getByRole('button', { name: 'Submit for review' })
          .click();
        await okJson(await submitted, 'Submit registered skill for review');
        await expect(
          ownerPage.getByRole('button', { name: 'Submit for review' })
        ).toHaveCount(0);
      });

      const taskId = await waitForRegistryReviewTask(
        api,
        skillId,
        reviewer.responseData.id
      );

      await test.step('Neither the owner nor an admin who is not a reviewer is offered Review', async () => {
        for (const viewer of [ownerPage, page]) {
          await expectNoRegistryReview(viewer, skillPath);
        }
      });

      await test.step('The reviewer’s Review link opens the skill’s own tasks in classic mode', async () => {
        await followRegistryReview(reviewerPage, skillPath, taskId);
      });

      await test.step('Approve inside the skill’s tasks in AI mode and verify the published status', async () => {
        await switchToAiModeViaSidebarSwitcher(reviewerPage);
        await followRegistryReview(reviewerPage, skillPath, taskId);
        const task = await selectedRegistryReview(reviewerPage);
        await expect(task.getByTestId('task-about-link')).toHaveText(skill);
        const resolved = reviewerPage.waitForResponse(
          (r) => new URL(r.url()).pathname === `/api/v1/tasks/${taskId}/resolve`
        );
        await task.getByTestId('task-approve').click();
        await okJson(await resolved, 'Approve assigned skill review');
        await expect(reviewerPage).toHaveURL(
          (url) => url.pathname === `${skillPath}/activity_feed/tasks`
        );
        await expect
          .poll(
            async () => {
              const { entityStatus } = await okJson<{ entityStatus?: string }>(
                await api.get(`/api/v1/aiSkills/${skillId}`),
                'Read approved skill status'
              );

              return entityStatus;
            },
            { timeout: 60_000 }
          )
          .toBe('Approved');
        await expect(async () => {
          await ownerPage.reload();
          await expect(
            ownerPage.getByText('Approved', { exact: true })
          ).toBeVisible();
        }).toPass({ intervals: [1_000, 2_000, 5_000], timeout: 30_000 });
      });
    } finally {
      if (skillId) {
        await deleteFixtureEntity(
          api,
          `/api/v1/aiSkills/${skillId}?hardDelete=true`
        );
      }
      if (product.responseData.id) {
        await product.delete(api);
      }
      if (domain.responseData.id) {
        await domain.delete(api);
      }
    }
  }
);

test(
  'A member of the assigned reviewer team reads the intake note in the asset’s tasks',
  { tag: ['@Governance'] },
  async ({ page, freshUserPage }) => {
    test.slow();
    const api = await getWorkerAdminAPIContext();
    const member = freshUserPage.user.responseData;
    const reviewerPage = freshUserPage.page;
    const team = new TeamClass();
    const name = `registry-intake-note-${uuid()}`;
    const promptPath = `/ai-registry/promptTemplate/${name}`;
    const note = 'Keep the pilot internal until the support team signs off.';
    let promptId = '';

    try {
      await team.create(api);
      await team.addUser(api, member.id);
      await waitForSearchIndexed(
        api,
        team.responseData.displayName,
        SearchIndex.TEAM,
        { matchBy: 'nameOrDisplayName' }
      );
      await page.goto('/ai-registry');
      await page
        .getByRole('button', { name: /^Register (?:an )?AI asset$/i })
        .click();
      const form = page.getByTestId('registry-asset-form');
      await form.getByRole('textbox', { name: 'Name', exact: true }).fill(name);
      const assetType = form.getByRole('button', { name: /Asset type/i });
      await chooseSelectOption(
        assetType,
        page.getByRole('option', { name: 'Prompt Template', exact: true }),
        assetType.filter({ hasText: 'Prompt Template' })
      );
      const next = form.getByRole('button', { name: 'Continue', exact: true });
      await next.click();
      await form
        .getByRole('textbox', { name: 'Template content' })
        .fill('Summarize {{ticket}}.');
      await next.click();
      await selectReference(page, 'Reviewers', team.responseData.displayName);
      await form
        .getByRole('textbox', { name: 'Notes for the reviewer' })
        .fill(note);
      const created = page.waitForResponse(
        (r) =>
          new URL(r.url()).pathname === '/api/v1/promptTemplates' &&
          r.request().method() === 'POST'
      );
      const submitted = page.waitForResponse(
        (r) =>
          r.url().endsWith('/submitForReview') &&
          r.request().method() === 'POST'
      );
      await form.getByRole('button', { name: 'Submit for review' }).click();
      promptId = (
        await okJson<{ id: string }>(await created, 'Create the intake draft')
      ).id;
      await okJson(await submitted, 'Submit intake note with registration');
      const taskId = await waitForRegistryReviewTask(api, promptId, member.id);
      await expectNoRegistryReview(page, promptPath);
      await reviewerPage.goto('/my-data');
      await switchToAiModeViaSidebarSwitcher(reviewerPage);
      await followRegistryReview(reviewerPage, promptPath, taskId);
      const panel = await selectedRegistryReview(reviewerPage);
      await expect(panel.getByTestId('task-about-link')).toHaveText(name);
      await expect(panel.getByText(note, { exact: true })).toBeVisible();
      await reviewerPage.reload();
      const reloaded = await selectedRegistryReview(reviewerPage);
      await expect(reloaded.getByText(note, { exact: true })).toHaveCount(1);
    } finally {
      if (promptId) {
        await deleteFixtureEntity(
          api,
          `/api/v1/promptTemplates/${promptId}?hardDelete=true`
        );
      }
      if (team.responseData.id) {
        await team.delete(api);
      }
    }
  }
);
