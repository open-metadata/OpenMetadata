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
import {
  APIRequestContext,
  Browser,
  expect,
  Page,
  test,
} from '@playwright/test';
import { SidebarItem } from '../../../constant/sidebar';
import { TableClass } from '../../../support/entity/TableClass';
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import { UserClass } from '../../../support/user/UserClass';
import { performAdminLogin } from '../../../utils/admin';
import { okJson } from '../../../utils/apiResponse';
import { getApiContext, redirectToHomePage } from '../../../utils/common';
import {
  addAssetToGlossaryTerm,
  goToAssetsTab,
  selectActiveGlossary,
} from '../../../utils/glossary';
import {
  applyGlossaryPicker,
  glossaryWidgetTrigger,
  openGlossaryPicker,
  searchGlossaryPicker,
} from '../../../utils/glossaryPicker';
import { driveInboxTask } from '../../../utils/inbox';
import { sidebarClick } from '../../../utils/sidebar';
import { performUserLogin } from '../../../utils/user';

test.use({ storageState: 'playwright/.auth/admin.json' });

// A glossary with a reviewer sends every new term to review, so the term is
// In Review and anything linked to it is held until it is approved.
const reviewer = new UserClass();

const createInReviewTerm = async (apiContext: APIRequestContext) => {
  const glossary = new Glossary();
  await glossary.create(apiContext);
  await glossary.patch(apiContext, [
    {
      op: 'add',
      path: '/reviewers/0',
      value: { id: reviewer.responseData.id, type: 'user' },
    },
  ]);
  const term = new GlossaryTerm(glossary);
  await term.create(apiContext);
  await expect
    .poll(async () => (await getTerm(apiContext, term)).entityStatus, {
      timeout: 30_000,
    })
    .toBe('In Review');

  return { glossary, term };
};

const getTerm = (apiContext: APIRequestContext, term: GlossaryTerm) =>
  apiContext
    .get(`/api/v1/glossaryTerms/${term.responseData.id}`)
    .then((response) =>
      okJson<{ entityStatus: string }>(response, 'getGlossaryTerm')
    );

const pendingAssetFqns = async (
  apiContext: APIRequestContext,
  term: GlossaryTerm
) => {
  const page = await okJson<{ data: { fullyQualifiedName: string }[] }>(
    await apiContext.get(
      `/api/v1/glossaryTerms/${term.responseData.id}/pendingAssets`
    ),
    'pendingAssets'
  );

  return page.data.map((asset) => asset.fullyQualifiedName);
};

const tableTermFqns = async (
  apiContext: APIRequestContext,
  table: TableClass
) => {
  const fetched = await okJson<{ tags?: { tagFQN: string }[] }>(
    await apiContext.get(
      `/api/v1/tables/${table.entityResponseData.id}?fields=tags`
    ),
    'getTable'
  );

  return (fetched.tags ?? []).map((tag) => tag.tagFQN);
};

// The status of a term is managed by its approval workflow, so the reviewer approves its task.
const approveAsReviewer = async (
  browser: Browser,
  apiContext: APIRequestContext,
  term: GlossaryTerm
) => {
  let taskId = '';
  await expect
    .poll(
      async () => {
        const tasks = await okJson<{ data: { id: string }[] }>(
          await apiContext.get(
            `/api/v1/tasks?aboutEntity=${encodeURIComponent(
              term.responseData.fullyQualifiedName
            )}&status=Open`
          ),
          'openTermTasks'
        );
        taskId = tasks.data[0]?.id ?? '';

        return taskId;
      },
      { timeout: 30_000 }
    )
    .not.toBe('');
  const reviewerSession = await performUserLogin(browser, reviewer);
  try {
    await driveInboxTask(reviewerSession.apiContext, taskId, ['approve']);
  } finally {
    await reviewerSession.afterAction();
  }
};

const openTermAssets = async (
  page: Page,
  glossary: Glossary,
  term: GlossaryTerm
) => {
  await redirectToHomePage(page);
  await sidebarClick(page, SidebarItem.GLOSSARY);
  await selectActiveGlossary(page, glossary.data.displayName);
  await goToAssetsTab(page, term.data.displayName);
};

test.beforeAll(async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);
  await reviewer.create(apiContext);
  await afterAction();
});

test.afterAll(async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);
  await reviewer.delete(apiContext);
  await afterAction();
});

test.describe('Assets linked to a glossary term that is not approved yet', () => {
  test('are held, listed as waiting for approval, and shown once the term is approved', async ({
    page,
    browser,
  }) => {
    await redirectToHomePage(page);
    const { apiContext, afterAction } = await getApiContext(page);
    const table = new TableClass();
    const { glossary, term } = await createInReviewTerm(apiContext);
    await table.create(apiContext);
    const tableFqn = table.entityResponseData.fullyQualifiedName ?? '';

    try {
      await openTermAssets(page, glossary, term);

      await expect(page.getByTestId('empty-placeholder')).toContainText(
        "You can link assets now, but the term won't show on them until it is approved."
      );

      await addAssetToGlossaryTerm(page, [table], false);

      await expect(
        page.getByText(/1 asset will get .* once it is approved/)
      ).toBeVisible();
      const pendingPanel = page.getByTestId('glossary-term-pending-assets');
      await expect(pendingPanel).toBeVisible();
      await expect(
        pendingPanel.getByTestId(`pending-asset-${tableFqn}`)
      ).toBeVisible();
      await expect(
        page.getByTestId('glossary-term-pending-assets-badge')
      ).toHaveText('1 asset waiting for approval');
      expect(await tableTermFqns(apiContext, table)).not.toContain(
        term.responseData.fullyQualifiedName
      );

      await approveAsReviewer(browser, apiContext, term);

      await expect
        .poll(() => pendingAssetFqns(apiContext, term), { timeout: 60_000 })
        .toEqual([]);
      expect(await tableTermFqns(apiContext, table)).toContain(
        term.responseData.fullyQualifiedName
      );

      await page.reload();
      await expect(pendingPanel).not.toBeVisible();
      await expect(
        page.getByTestId('glossary-term-pending-assets-badge')
      ).not.toBeVisible();
      await expect(
        page.getByTestId(`table-data-card_${tableFqn}`)
      ).toBeVisible();
    } finally {
      await glossary.delete(apiContext);
      await table.delete(apiContext);
      await afterAction();
    }
  });

  test('can be taken back before the term is approved', async ({ page }) => {
    await redirectToHomePage(page);
    const { apiContext, afterAction } = await getApiContext(page);
    const table = new TableClass();
    const { glossary, term } = await createInReviewTerm(apiContext);
    await table.create(apiContext);
    const tableFqn = table.entityResponseData.fullyQualifiedName ?? '';

    try {
      await apiContext.put(
        `/api/v1/glossaryTerms/${term.responseData.id}/assets/add`,
        {
          data: {
            assets: [{ id: table.entityResponseData.id, type: 'table' }],
            dryRun: false,
          },
        }
      );
      await openTermAssets(page, glossary, term);

      const removeResponse = page.waitForResponse(
        (response) =>
          response.url().includes('/assets/remove') &&
          response.request().method() === 'PUT'
      );
      await page.getByTestId(`remove-pending-asset-${tableFqn}`).click();
      expect((await removeResponse).status()).toBe(200);

      await expect(
        page.getByTestId('glossary-term-pending-assets')
      ).not.toBeVisible();
      expect(await pendingAssetFqns(apiContext, term)).toEqual([]);
    } finally {
      await glossary.delete(apiContext);
      await table.delete(apiContext);
      await afterAction();
    }
  });

  test('are marked in the asset page picker and reported as held after saving', async ({
    page,
  }) => {
    await redirectToHomePage(page);
    const { apiContext, afterAction } = await getApiContext(page);
    const table = new TableClass();
    const { glossary, term } = await createInReviewTerm(apiContext);
    await table.create(apiContext);
    const termFqn = term.responseData.fullyQualifiedName;

    try {
      await table.visitEntityPage(page);
      const trigger = glossaryWidgetTrigger(
        page.getByTestId('KnowledgePanel.GlossaryTerms')
      );
      await openGlossaryPicker(page, trigger);
      await searchGlossaryPicker(page, term.data.displayName);

      const row = page.getByTestId(`tree-node-${termFqn}`);
      await expect(row).toBeVisible();
      await expect(row.getByTestId('term-status-in-review')).toBeVisible();

      await row.click();
      await applyGlossaryPicker(page);

      await expect(
        page.getByText(/will show on this asset once approved/)
      ).toBeVisible();
      await expect(
        page
          .getByTestId('KnowledgePanel.GlossaryTerms')
          .getByTestId(`tag-${termFqn}`)
      ).not.toBeVisible();
      expect(await pendingAssetFqns(apiContext, term)).toEqual([
        table.entityResponseData.fullyQualifiedName,
      ]);
    } finally {
      await glossary.delete(apiContext);
      await table.delete(apiContext);
      await afterAction();
    }
  });
});
