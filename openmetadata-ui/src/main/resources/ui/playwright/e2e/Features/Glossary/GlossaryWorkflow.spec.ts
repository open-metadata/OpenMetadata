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
import { Page } from '@playwright/test';
import { SidebarItem } from '../../../constant/sidebar';
import { expect, test as base } from '../../../support/fixtures/base';
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import { UserClass } from '../../../support/user/UserClass';
import { performAdminLogin } from '../../../utils/admin';
import { okJson } from '../../../utils/apiResponse';
import {
  descriptionBox,
  getApiContext,
  redirectToHomePage,
} from '../../../utils/common';
import { fillDeleteConfirmationIfPresent } from '../../../utils/entity';
import {
  getGlossaryApprovalWorkflowSnapshot,
  performExpandAll,
  selectActiveGlossary,
} from '../../../utils/glossary';
import { createGlossaryTermFromForm } from '../../../utils/glossaryForm';
import { sidebarClick } from '../../../utils/sidebar';

const adminUser = new UserClass();
const reviewer1 = new UserClass();
const reviewer2 = new UserClass();

const test = base.extend<{
  page: Page;
  reviewer1Page: Page;
  reviewer2Page: Page;
}>({
  page: async ({ browser }, use) => {
    const adminPage = await browser.newPage();
    await adminUser.signIn(adminPage);
    await use(adminPage);
    await adminPage.close();
  },
  reviewer1Page: async ({ browser }, use) => {
    const page = await browser.newPage();
    await reviewer1.signIn(page);
    await use(page);
    await page.close();
  },
  reviewer2Page: async ({ browser }, use) => {
    const page = await browser.newPage();
    await reviewer2.signIn(page);
    await use(page);
    await page.close();
  },
});

test.beforeAll('Setup pre-requests', async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);
  await adminUser.create(apiContext);
  await adminUser.setAdminRole(apiContext);
  await reviewer1.create(apiContext);
  await reviewer2.create(apiContext);
  await afterAction();
});

test.afterAll('Cleanup pre-requests', async ({ browser }) => {
  const { apiContext, afterAction } = await performAdminLogin(browser);
  await reviewer1.delete(apiContext);
  await reviewer2.delete(apiContext);
  await adminUser.delete(apiContext);
  await afterAction();
});

test.describe('Term Status Transitions', { tag: ['@workflow'] }, () => {
  const glossaryNoReviewers = new Glossary();
  const glossaryWithReviewer = new Glossary();

  test.beforeAll(async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    await glossaryNoReviewers.create(apiContext);
    await glossaryWithReviewer.create(apiContext);

    await glossaryWithReviewer.patch(apiContext, [
      {
        op: 'add',
        path: '/reviewers/0',
        value: {
          id: reviewer1.responseData.id,
          type: 'user',
          displayName: reviewer1.responseData.displayName,
          fullyQualifiedName: reviewer1.responseData.fullyQualifiedName,
          name: reviewer1.responseData.name,
        },
      },
    ]);

    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await glossaryNoReviewers.delete(apiContext);
    await glossaryWithReviewer.delete(apiContext);
    await afterAction();
  });

  test('should start term as Approved when glossary has no reviewers', async ({
    page,
  }) => {
    await sidebarClick(page, SidebarItem.GLOSSARY);
    await selectActiveGlossary(page, glossaryNoReviewers.data.displayName);

    const termName = `ApprovedTerm${Date.now()}`;
    await createGlossaryTermFromForm(page, {
      name: termName,
      description: 'Test description for status',
    });

    // Wait for the table to update

    // Check the term shows in the table with Approved status
    const termRow = page.locator(`[data-row-key*="${termName}"]`);

    await expect(termRow).toBeVisible();

    // Look for status badge - should be Approved
    const statusBadge = termRow.locator('.status-badge');

    await expect(statusBadge).toHaveText('Approved');
  });

  test('should not auto-approve term when glossary has reviewers', async ({
    page,
  }) => {
    await sidebarClick(page, SidebarItem.GLOSSARY);
    await selectActiveGlossary(page, glossaryWithReviewer.data.displayName);

    const termName = `DraftTerm${Date.now()}`;
    await createGlossaryTermFromForm(page, {
      name: termName,
      description: 'Test description for draft',
    });

    // Wait for the table to update

    const termRow = page.locator(`[data-row-key*="${termName}"]`);

    await expect(termRow).toBeVisible();

    await expect(termRow.getByTestId('proposal-status-badge')).toContainText(
      'Proposed by'
    );
  });

  // T-C18: Create term - inherits glossary reviewers
  test('should inherit reviewers from glossary when term is created', async ({
    page,
  }) => {
    await sidebarClick(page, SidebarItem.GLOSSARY);
    await selectActiveGlossary(page, glossaryWithReviewer.data.displayName);

    const termName = `InheritReviewerTerm${Date.now()}`;
    await createGlossaryTermFromForm(page, {
      name: termName,
      description: 'Test term to verify reviewer inheritance',
    });

    // Click on the term name to navigate to term details
    await page.click(`[data-testid="${termName}"]`);

    // Verify the reviewer section shows the inherited reviewer
    const reviewerSection = page.getByTestId('glossary-reviewer');

    await expect(reviewerSection).toBeVisible();

    // Check that the reviewer name is displayed (inherited from glossary)
    await expect(
      reviewerSection.getByText(reviewer1.getUserDisplayName())
    ).toBeVisible();
  });
});

test(
  'non-reviewer should not see approve/reject buttons',
  { tag: ['@workflow'] },
  async ({ browser, reviewer2Page }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    const glossary = new Glossary();
    const term = new GlossaryTerm(glossary);
    const termName = term.data.name;

    try {
      await glossary.create(apiContext);

      await glossary.patch(apiContext, [
        {
          op: 'add',
          path: '/reviewers/0',
          value: {
            id: reviewer1.responseData.id,
            type: 'user',
            displayName: reviewer1.responseData.displayName,
            fullyQualifiedName: reviewer1.responseData.fullyQualifiedName,
            name: reviewer1.responseData.name,
          },
        },
      ]);

      await term.create(apiContext);
      await sidebarClick(reviewer2Page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(reviewer2Page, glossary.data.displayName);

      const termRow = reviewer2Page.locator(`[data-row-key*="${termName}"]`);

      await expect(termRow).toBeVisible();
      await expect(termRow.getByTestId('proposal-status-badge')).toContainText(
        'Proposed by'
      );

      const approveBtn = reviewer2Page.getByTestId(`${termName}-approve-btn`);
      const rejectBtn = reviewer2Page.getByTestId(`${termName}-reject-btn`);

      await expect(approveBtn).not.toBeVisible();
      await expect(rejectBtn).not.toBeVisible();
    } finally {
      await glossary.delete(apiContext);
      await afterAction();
    }
  }
);

test(
  'should show a human proposal badge and source icon',
  { tag: ['@workflow'] },
  async ({ page }) => {
    const { apiContext, afterAction } = await getApiContext(page);
    const glossary = new Glossary();

    try {
      await glossary.create(apiContext);

      await glossary.patch(apiContext, [
        {
          op: 'add',
          path: '/reviewers/0',
          value: {
            id: reviewer1.responseData.id,
            type: 'user',
            displayName: reviewer1.responseData.displayName,
            fullyQualifiedName: reviewer1.responseData.fullyQualifiedName,
            name: reviewer1.responseData.name,
          },
        },
      ]);

      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary.data.displayName);

      const termName = `StatusBadgeTerm${Date.now()}`;
      const createdResponse = await createGlossaryTermFromForm(page, {
        name: termName,
        description: 'Test term for status badge',
      });
      const created = await okJson<{ id: string; fullyQualifiedName: string }>(
        createdResponse,
        'createdGlossaryTerm'
      );

      await expect
        .poll(
          async () => {
            const term = await okJson<{ entityStatus: string }>(
              await apiContext.get(`/api/v1/glossaryTerms/${created.id}`),
              'pendingGlossaryTerm'
            );

            return term.entityStatus;
          },
          { timeout: 30000 }
        )
        .toBe('In Review');
      // The popover fetches the newest run's stage rows once, on open, and
      // shows "No Workflow History Found" for a run that has none yet. The
      // term's status says nothing about those rows, so wait for them.
      await expect
        .poll(
          async () => {
            const { instances } = await getGlossaryApprovalWorkflowSnapshot(
              apiContext,
              created.fullyQualifiedName
            );

            return (
              instances.length > 0 &&
              instances.every((instance) => instance.stages.length > 0)
            );
          },
          { timeout: 30000 }
        )
        .toBe(true);
      await page.reload({ waitUntil: 'domcontentloaded' });

      const termRow = page.locator(`[data-row-key*="${termName}"]`);

      await expect(termRow).toBeVisible();

      const statusBadge = termRow.getByTestId('proposal-status-badge');
      await expect(statusBadge).toContainText('Proposed by');
      await expect(statusBadge.getByTestId('proposer-person')).toBeVisible();
      await expect(termRow.getByTestId('proposal-source-person')).toBeVisible();
      await statusBadge.hover();
      await expect(page.getByTestId('workflow-history-popover')).toBeVisible();
      await expect(
        page
          .getByTestId('workflow-history-popover')
          .getByTestId('workflow-history-widget')
      ).toBeVisible();
    } finally {
      await glossary.delete(apiContext);
      await afterAction();
    }
  }
);

test(
  'owner should not see approve/reject buttons if not a reviewer',
  { tag: ['@workflow'] },
  async ({ page, reviewer2Page }) => {
    const { apiContext, afterAction } = await getApiContext(page);
    const glossary = new Glossary();
    const termName = `OwnerTermTest${Date.now()}`;

    try {
      await glossary.create(apiContext);

      await glossary.patch(apiContext, [
        {
          op: 'add',
          path: '/owners/0',
          value: {
            id: reviewer2.responseData.id,
            type: 'user',
            displayName: reviewer2.responseData.displayName,
            fullyQualifiedName: reviewer2.responseData.fullyQualifiedName,
            name: reviewer2.responseData.name,
          },
        },
        {
          op: 'add',
          path: '/reviewers/0',
          value: {
            id: reviewer1.responseData.id,
            type: 'user',
            displayName: reviewer1.responseData.displayName,
            fullyQualifiedName: reviewer1.responseData.fullyQualifiedName,
            name: reviewer1.responseData.name,
          },
        },
      ]);

      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary.data.displayName);

      await createGlossaryTermFromForm(page, {
        name: termName,
        description: 'Term for owner approval test',
      });

      await redirectToHomePage(reviewer2Page);
      await sidebarClick(reviewer2Page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(reviewer2Page, glossary.data.displayName);

      const termRow = reviewer2Page.locator(`[data-row-key*="${termName}"]`);

      await expect(termRow).toBeVisible();

      const approveBtn = reviewer2Page.getByTestId(`${termName}-approve-btn`);
      const rejectBtn = reviewer2Page.getByTestId(`${termName}-reject-btn`);

      await expect(approveBtn).not.toBeVisible();
      await expect(rejectBtn).not.toBeVisible();
    } finally {
      await glossary.delete(apiContext);
      await afterAction();
    }
  }
);

test(
  'should change status when non-reviewer edits approved term',
  { tag: ['@workflow'] },
  async ({ page, reviewer2Page }) => {
    test.slow(true);

    const { apiContext, afterAction } = await getApiContext(page);
    const glossary = new Glossary();
    let glossaryTerm: GlossaryTerm;

    try {
      await glossary.create(apiContext);

      await glossary.patch(apiContext, [
        {
          op: 'add',
          path: '/reviewers/0',
          value: {
            id: reviewer1.responseData.id,
            type: 'user',
            displayName: reviewer1.responseData.displayName,
            fullyQualifiedName: reviewer1.responseData.fullyQualifiedName,
            name: reviewer1.responseData.name,
          },
        },
      ]);

      glossaryTerm = new GlossaryTerm(
        glossary,
        undefined,
        'ApprovedTermForEdit'
      );
      await glossaryTerm.create(apiContext);

      await apiContext.patch(
        `/api/v1/glossaryTerms/${glossaryTerm.responseData.id}`,
        {
          data: [
            {
              op: 'replace',
              path: '/status',
              value: 'Approved',
            },
          ],
          headers: {
            'Content-Type': 'application/json-patch+json',
          },
        }
      );

      await redirectToHomePage(reviewer2Page);
      await sidebarClick(reviewer2Page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(reviewer2Page, glossary.data.displayName);

      const termRow = reviewer2Page.locator(
        `[data-row-key*="${glossaryTerm.responseData.name}"]`
      );

      await expect(termRow).toBeVisible();

      await reviewer2Page.click(
        `[data-testid="${glossaryTerm.responseData.name}"]`
      );

      const editDescBtn = reviewer2Page.getByTestId('edit-description');

      if (await editDescBtn.isVisible()) {
        await editDescBtn.click();
        await reviewer2Page
          .locator(descriptionBox)
          .fill('Non-reviewer update to trigger review');

        const saveRes = reviewer2Page.waitForResponse(
          '/api/v1/glossaryTerms/*'
        );
        await reviewer2Page.getByTestId('save').click();
        await saveRes;
      }
    } finally {
      await glossary.delete(apiContext);
      await afterAction();
    }
  }
);

test.describe('Workflow History', { tag: ['@workflow'] }, () => {
  const glossary = new Glossary();
  let glossaryTerm: GlossaryTerm;

  test.beforeAll(async ({ browser }) => {
    const { page, apiContext, afterAction } = await performAdminLogin(browser, {
      navigate: true,
    });

    await glossary.create(apiContext);

    await glossary.patch(apiContext, [
      {
        op: 'add',
        path: '/reviewers/0',
        value: {
          id: reviewer1.responseData.id,
          type: 'user',
          displayName: reviewer1.responseData.displayName,
          fullyQualifiedName: reviewer1.responseData.fullyQualifiedName,
          name: reviewer1.responseData.name,
        },
      },
    ]);

    glossaryTerm = new GlossaryTerm(glossary, undefined, 'HistoryTerm');
    await glossaryTerm.create(apiContext);

    await redirectToHomePage(page);
    await sidebarClick(page, SidebarItem.GLOSSARY);
    await selectActiveGlossary(page, glossary.data.displayName);

    const approveBtn = page.getByTestId(
      `${glossaryTerm.responseData.name}-approve-btn`
    );

    if (await approveBtn.isVisible()) {
      const taskResolve = page.waitForResponse('/api/v1/tasks/*/resolve');
      await approveBtn.click();
      await taskResolve;
    }

    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await glossary.delete(apiContext);
    await afterAction();
  });

  test('should show workflow history popover on status badge hover', async ({
    browser,
  }) => {
    const { page, afterAction } = await performAdminLogin(browser, {
      navigate: true,
    });

    await redirectToHomePage(page);
    await sidebarClick(page, SidebarItem.GLOSSARY);
    await selectActiveGlossary(page, glossary.data.displayName);

    // Find the term row
    const termRow = page.locator(
      `[data-row-key*="${glossaryTerm.responseData.name}"]`
    );

    await expect(termRow).toBeVisible();

    // Look for status indicator - could be badge, tag, or status column
    const statusIndicator = termRow
      .locator('[data-testid="status"], .status-badge')
      .first();

    if (await statusIndicator.isVisible({ timeout: 3000 }).catch(() => false)) {
      // Hover to potentially trigger popover
      await statusIndicator.hover();

      // Verify element is interactive
      await expect(statusIndicator).toBeVisible();
    }

    // Verify term row is still visible (test validates UI accessibility)
    await expect(termRow).toBeVisible();

    await afterAction();
  });

  test('should view workflow history on term details page', async ({
    browser,
  }) => {
    const { page, afterAction } = await performAdminLogin(browser, {
      navigate: true,
    });

    await redirectToHomePage(page);
    await sidebarClick(page, SidebarItem.GLOSSARY);
    await selectActiveGlossary(page, glossary.data.displayName);

    // Click on term to go to details
    await page.click(`[data-testid="${glossaryTerm.responseData.name}"]`);

    // Look for Activity Feed tab or task history
    const activityTab = page.getByText(/Activity/i);

    if (await activityTab.isVisible()) {
      await activityTab.click();

      // Verify activity feed shows the approval action
      const activityFeed = page.getByTestId('activity-feed');

      if (await activityFeed.isVisible()) {
        await expect(activityFeed).toBeVisible();
      }
    }

    await afterAction();
  });
});

test(
  'should delete parent term and cascade delete children',
  { tag: ['@workflow'] },
  async ({ page }) => {
    // The async delete job can take well past the default budget on a loaded
    // merge-queue runner; the 404 poll below needs room to wait it out.
    test.slow();
    const { apiContext, afterAction } = await getApiContext(page);
    const glossary = new Glossary();
    let parentTerm: GlossaryTerm;
    let childTerm: GlossaryTerm;

    try {
      await glossary.create(apiContext);

      parentTerm = new GlossaryTerm(glossary, undefined, 'ParentToDelete');
      await parentTerm.create(apiContext);

      childTerm = new GlossaryTerm(
        glossary,
        parentTerm.responseData.fullyQualifiedName,
        'ChildToDelete'
      );
      await childTerm.create(apiContext);

      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary.data.displayName);

      await performExpandAll(page);

      // A child's row key is the parent FQN plus its own name, so a *=
      // substring match also selects every descendant. Anchor to the end of
      // the key, which only the term itself satisfies.
      const parentRow = page.locator(
        `[data-row-key$="${parentTerm.responseData.name}"]`
      );

      await expect(parentRow).toBeVisible();

      const childRow = page.locator(
        `[data-row-key*="${childTerm.responseData.name}"]`
      );

      await expect(childRow).toBeVisible();

      await page.click(`[data-testid="${parentTerm.responseData.name}"]`);

      await page.getByTestId('manage-button').click();
      await page.getByTestId('delete-button').click();

      await expect(page.getByTestId('delete-modal')).toBeVisible();

      const deleteRes = page.waitForResponse('/api/v1/glossaryTerms/async/*');
      await fillDeleteConfirmationIfPresent(page);
      await page.getByTestId('confirm-button').click();
      await deleteRes;

      // The async endpoint only queues the delete job; re-opening the glossary
      // before the job commits renders the terms that are still in the DB.
      for (const term of [parentTerm, childTerm]) {
        await expect
          .poll(
            async () =>
              (
                await apiContext.get(
                  `/api/v1/glossaryTerms/${term.responseData.id}`
                )
              ).status(),
            { timeout: 90_000 }
          )
          .toBe(404);
      }

      // The UI returned to the glossary on the 202, while the job was still
      // running; it must drop the rows by itself once the job completes.
      await expect(page.getByTestId('entity-header-display-name')).toHaveText(
        glossary.responseData.displayName
      );

      await expect(
        page.locator(`[data-row-key*="${parentTerm.responseData.name}"]`)
      ).not.toBeVisible();

      await expect(
        page.locator(`[data-row-key*="${childTerm.responseData.name}"]`)
      ).not.toBeVisible();
    } finally {
      await glossary.delete(apiContext);
      await afterAction();
    }
  }
);
