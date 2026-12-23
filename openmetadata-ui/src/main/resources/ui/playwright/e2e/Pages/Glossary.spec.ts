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
import test, { expect } from '@playwright/test';
import { get } from 'lodash';
import { GLOSSARY_ROUTE } from '../../constant/sidebar';
import { DashboardClass } from '../../support/entity/DashboardClass';
import { EntityTypeEndpoint } from '../../support/entity/Entity.interface';
import { TableClass } from '../../support/entity/TableClass';
import { TopicClass } from '../../support/entity/TopicClass';
import { Glossary } from '../../support/glossary/Glossary';
import { GlossaryTerm } from '../../support/glossary/GlossaryTerm';
import { TeamClass } from '../../support/team/TeamClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import {
  clickIgnoringToasts,
  clickOutside,
  getRandomLastName,
  redirectToHomePage,
  uuid,
} from '../../utils/common';
import {
  assignGlossaryTerm,
  assignGlossaryTermToChildren,
  updateDescription,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import {
  addAssetToGlossaryTerm,
  approveGlossaryTermTask,
  approveTagsTask,
  createDescriptionTaskForGlossary,
  createGlossary,
  createGlossaryTerms,
  createTagTaskForGlossary,
  goToAssetsTab,
  renameGlossaryTerm,
  selectActiveGlossary,
  selectActiveGlossaryTerm,
  validateGlossaryTerm,
  verifyGlossaryDetails,
  verifyGlossaryWorkflowReviewerCase,
  verifyTaskCreated,
  verifyWorkflowInstanceExists,
} from '../../utils/glossary';
import {
  applyGlossaryPicker,
  openGlossaryPicker,
  toggleGlossaryTermInPicker,
} from '../../utils/glossaryPicker';
import { TaskDetails, waitForTaskResolveResponse } from '../../utils/task';
import { openEntityTasksTab, openTaskDetails } from '../../utils/taskWorkflow';
import { performUserLogin } from '../../utils/user';

const user1 = new UserClass();
const user2 = new UserClass();
const team = new TeamClass();
const user3 = new UserClass();
const user4 = new UserClass();

test.describe('Glossary tests', () => {
  test.beforeAll(async ({ browser }) => {
    const { afterAction, apiContext } = await performAdminLogin(browser);
    await user2.create(apiContext);
    await user1.create(apiContext);
    await user3.create(apiContext);
    await user4.create(apiContext);
    team.data.users = [user2.responseData.id];
    await team.create(apiContext);
    await afterAction();
  });

  test('Glossary & terms creation for reviewer as user', async ({
    browser,
  }) => {
    test.slow(true);

    const { page, afterAction, apiContext } = await performAdminLogin(browser, {
      navigate: true,
    });
    const { page: page1, afterAction: afterActionUser1 } =
      await performUserLogin(browser, user3);
    const glossary1 = new Glossary();
    glossary1.data.owners = [{ name: 'admin', type: 'user' }];
    glossary1.data.mutuallyExclusive = true;
    glossary1.data.reviewers = [
      { name: `${user3.data.firstName}${user3.data.lastName}`, type: 'user' },
    ];
    glossary1.data.terms = [new GlossaryTerm(glossary1)];

    await test.step('Create Glossary', async () => {
      await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
      await createGlossary(page, glossary1.data, false);
      await verifyGlossaryDetails(page, glossary1.data);
    });

    await test.step('Create Glossary Terms', async () => {
      await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
      await createGlossaryTerms(page, glossary1.data);
    });

    await test.step('Approve Glossary Term from Glossary Listing for reviewer user', async () => {
      await redirectToHomePage(page1);
      await page1.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
      await selectActiveGlossary(page1, glossary1.data.displayName);
      await verifyTaskCreated(
        page1,
        glossary1.data.terms[0].data.fullyQualifiedName,
        glossary1.data.terms[0].data.name
      );

      // Check reviewer's notifications before approval
      await page1.getByTestId('task-notifications').click();
      await page1.getByTestId('notification-heading').waitFor();
      const firstNotification = page1
        .locator('.notification-box li.notification-dropdown-list-btn')
        .first();

      await expect(firstNotification).toContainText(
        'a new task has been assigned to you'
      );
      await expect(firstNotification).toContainText('Request Approval');

      await clickOutside(page1);

      await approveGlossaryTermTask(page1, glossary1.data.terms[0].data);
      await redirectToHomePage(page1);
      await page1.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
      await selectActiveGlossary(page1, glossary1.data.displayName);
      await validateGlossaryTerm(
        page1,
        glossary1.data.terms[0].data,
        'Approved'
      );

      await afterActionUser1();
    });

    await glossary1.delete(apiContext);
    await afterAction();
  });

  test('Glossary & terms creation for reviewer as team', async ({
    browser,
  }) => {
    test.slow(true);

    const { page, afterAction, apiContext } = await performAdminLogin(browser, {
      navigate: true,
    });
    const { page: page1, afterAction: afterActionUser1 } =
      await performUserLogin(browser, user2);

    const glossary2 = new Glossary();
    glossary2.data.owners = [{ name: 'admin', type: 'user' }];
    glossary2.data.reviewers = [{ name: team.data.displayName, type: 'team' }];
    glossary2.data.terms = [new GlossaryTerm(glossary2)];

    await test.step('Create Glossary', async () => {
      await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
      await createGlossary(page, glossary2.data, false);
      await verifyGlossaryDetails(page, glossary2.data);
    });

    await test.step('Create Glossary Terms', async () => {
      await redirectToHomePage(page);
      await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
      await createGlossaryTerms(page, glossary2.data);
    });

    await test.step('Approve Glossary Term from Glossary Listing for reviewer team', async () => {
      await redirectToHomePage(page1);
      await page1.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
      await selectActiveGlossary(page1, glossary2.data.displayName);

      await verifyTaskCreated(
        page1,
        glossary2.data.terms[0].data.fullyQualifiedName,
        glossary2.data.terms[0].data.name
      );

      await approveGlossaryTermTask(page1, glossary2.data.terms[0].data);

      await redirectToHomePage(page1);
      await page1.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
      await selectActiveGlossary(page1, glossary2.data.displayName);
      await validateGlossaryTerm(
        page1,
        glossary2.data.terms[0].data,
        'Approved'
      );

      await afterActionUser1();
    });

    await glossary2.delete(apiContext);
    await afterAction();
  });

  test('Approve and reject glossary term from Glossary Listing', async ({
    browser,
  }) => {
    test.slow(true);

    const { page, afterAction, apiContext } = await performAdminLogin(browser, {
      navigate: true,
    });
    const { page: page1, afterAction: afterActionUser1 } =
      await performUserLogin(browser, user3);
    const glossary1 = new Glossary();

    glossary1.data.owners = [{ name: 'admin', type: 'user' }];
    glossary1.data.mutuallyExclusive = true;
    glossary1.data.reviewers = [
      { name: `${user3.data.firstName}${user3.data.lastName}`, type: 'user' },
    ];
    glossary1.data.terms = [
      new GlossaryTerm(glossary1),
      new GlossaryTerm(glossary1),
    ];

    await test.step('Create Glossary and Terms', async () => {
      await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
      await createGlossary(page, glossary1.data, false);
      await verifyGlossaryDetails(page, glossary1.data);
      await createGlossaryTerms(page, glossary1.data);
    });

    await test.step('Approve and Reject Glossary Term', async () => {
      await redirectToHomePage(page1);
      await page1.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
      await selectActiveGlossary(page1, glossary1.data.displayName);
      await verifyTaskCreated(
        page1,
        glossary1.data.terms[0].data.fullyQualifiedName,
        glossary1.data.terms[0].data.name
      );
      await verifyTaskCreated(
        page1,
        glossary1.data.terms[1].data.fullyQualifiedName,
        glossary1.data.terms[1].data.name
      );
      await redirectToHomePage(page1);
      await page1.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
      await selectActiveGlossary(page1, glossary1.data.displayName);

      const taskResolve = page1.waitForResponse('/api/v1/tasks/*/resolve');
      await page1
        .getByTestId(`${glossary1.data.terms[0].data.name}-approve-btn`)
        .click();
      await taskResolve;

      await validateGlossaryTerm(
        page1,
        glossary1.data.terms[0].data,
        'Approved'
      );

      await clickOutside(page1);
      await expect(page1.getByTestId('workflow-history-popover')).toHaveCount(
        0
      );

      await page1
        .getByTestId(`${glossary1.data.terms[1].data.name}-reject-btn`)
        .click();
      await page1
        .getByTestId('glossary-term-reject-comment')
        .getByRole('textbox')
        .fill('Rejected by glossary reviewer');
      const taskResolve2 = page1.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/tasks/') &&
          response.url().endsWith('/resolve') &&
          response.request().method() === 'POST'
      );
      await page1.getByTestId('confirm-reject-glossary-term').click();
      expect((await taskResolve2).ok()).toBe(true);

      await expect(
        page1.getByTestId(`${glossary1.data.terms[1].data.name}`)
      ).not.toBeVisible();

      await afterActionUser1();
    });

    await glossary1.delete(apiContext);
    await afterAction();
  });

  test('Add and Remove Assets', async ({ browser }) => {
    test.slow(true);

    const { page, afterAction, apiContext } = await performAdminLogin(browser, {
      navigate: true,
    });
    const glossary1 = new Glossary();
    const glossaryTerm1 = new GlossaryTerm(glossary1);
    const glossaryTerm2 = new GlossaryTerm(glossary1);
    glossary1.data.mutuallyExclusive = true;
    glossary1.data.terms = [glossaryTerm1, glossaryTerm2];

    const glossary2 = new Glossary();
    const glossaryTerm3 = new GlossaryTerm(glossary2);
    const glossaryTerm4 = new GlossaryTerm(glossary2);
    glossary2.data.terms = [glossaryTerm3, glossaryTerm4];

    await glossary1.create(apiContext);
    await glossary2.create(apiContext);
    await glossaryTerm1.create(apiContext);
    await glossaryTerm2.create(apiContext);
    await glossaryTerm3.create(apiContext);
    await glossaryTerm4.create(apiContext);

    const dashboardEntity = new DashboardClass();
    await dashboardEntity.create(apiContext);

    try {
      await test.step('Add asset to glossary term using entity', async () => {
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });

        await selectActiveGlossary(page, glossary2.data.displayName);
        await goToAssetsTab(page, glossaryTerm3.data.displayName);

        await page.getByTestId('empty-placeholder').waitFor();

        await dashboardEntity.visitEntityPage(page);

        // Dashboard Entity Right Panel
        await openGlossaryPicker(
          page,
          page
            .getByTestId('KnowledgePanel.GlossaryTerms')
            .getByTestId('glossary-container')
            .getByTestId('add-tag')
        );

        await toggleGlossaryTermInPicker(page, {
          name: glossaryTerm1.data.name,
          displayName: glossaryTerm1.data.displayName,
          fullyQualifiedName: glossaryTerm1.responseData.fullyQualifiedName,
        });

        await toggleGlossaryTermInPicker(page, {
          name: glossaryTerm2.data.name,
          displayName: glossaryTerm2.data.displayName,
          fullyQualifiedName: glossaryTerm2.responseData.fullyQualifiedName,
        });

        await applyGlossaryPicker(
          page,
          (res) =>
            res.url().includes('/api/v1/dashboards/') &&
            res.request().method() === 'PATCH'
        );

        // The draft is seeded on open, so wait for the applied term first.
        await expect(
          page
            .getByTestId('KnowledgePanel.GlossaryTerms')
            .getByTestId('glossary-container')
            .getByTestId('glossary-icon')
        ).toHaveCount(1);

        // Add non mutually exclusive tags
        await openGlossaryPicker(
          page,
          page
            .getByTestId('KnowledgePanel.GlossaryTerms')
            .getByTestId('glossary-container')
            .getByTestId('edit-button')
            .or(
              page
                .getByTestId('KnowledgePanel.GlossaryTerms')
                .getByTestId('glossary-container')
                .getByTestId('add-tag')
            )
        );

        await toggleGlossaryTermInPicker(page, {
          name: glossaryTerm3.data.name,
          displayName: glossaryTerm3.data.displayName,
          fullyQualifiedName: glossaryTerm3.responseData.fullyQualifiedName,
        });

        await toggleGlossaryTermInPicker(page, {
          name: glossaryTerm4.data.name,
          displayName: glossaryTerm4.data.displayName,
          fullyQualifiedName: glossaryTerm4.responseData.fullyQualifiedName,
        });

        await applyGlossaryPicker(page, '/api/v1/dashboards/*');

        // Check if the terms are present
        await expect(
          page
            .getByTestId('KnowledgePanel.GlossaryTerms')
            .getByTestId('glossary-container')
            .getByTestId(`tag-${glossaryTerm3.responseData.fullyQualifiedName}`)
        ).toBeVisible();

        await expect(
          page
            .getByTestId('KnowledgePanel.GlossaryTerms')
            .getByTestId('glossary-container')
            .getByTestId(`tag-${glossaryTerm4.responseData.fullyQualifiedName}`)
        ).toBeVisible();

        // Check if the icons are present

        const icons = page.locator(
          '[data-testid="KnowledgePanel.GlossaryTerms"] [data-testid="glossary-container"] [data-testid="glossary-icon"]'
        );

        expect(await icons.count()).toBe(3);

        // Add Glossary to Dashboard Charts
        await openGlossaryPicker(
          page,
          page.locator(
            '[data-testid="glossary-tags-0"] > [data-testid="tags-wrapper"] > [data-testid="glossary-container"] [data-testid="add-tag"]'
          )
        );

        await toggleGlossaryTermInPicker(page, {
          name: glossaryTerm3.data.name,
          displayName: glossaryTerm3.data.displayName,
          fullyQualifiedName: glossaryTerm3.responseData.fullyQualifiedName,
        });

        await applyGlossaryPicker(page, '/api/v1/charts/*');

        // Check if the term is present
        const tagSelectorText = await page
          .locator(
            '[data-testid="glossary-tags-0"] [data-testid="glossary-container"]'
          )
          .innerText();

        expect(tagSelectorText).toContain(glossaryTerm3.data.displayName);

        // Check if the icon is visible
        const icon = page.locator(
          '[data-testid="glossary-tags-0"] > [data-testid="tags-wrapper"] > [data-testid="glossary-container"] [data-testid="glossary-icon"]'
        );

        await expect(icon).toBeVisible();

        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });

        await selectActiveGlossary(page, glossary2.data.displayName);
        await goToAssetsTab(page, glossaryTerm3.data.displayName, 2);

        // Check if the selected asset are present
        const assetContainer = page.locator(
          '[data-testid="table-container"] .assets-data-container'
        );

        const assetContainerText = await assetContainer.innerText();

        expect(assetContainerText).toContain(dashboardEntity.entity.name);
        expect(assetContainerText).toContain(
          dashboardEntity.charts.displayName
        );
      });
    } finally {
      await glossaryTerm1.delete(apiContext);
      await glossaryTerm2.delete(apiContext);
      await glossaryTerm3.delete(apiContext);
      await glossaryTerm4.delete(apiContext);
      await glossary1.delete(apiContext);
      await glossary2.delete(apiContext);
      await dashboardEntity.delete(apiContext);
      await afterAction();
    }
  });

  test('Rename Glossary Term and verify assets', async ({ browser }) => {
    test.slow(true);

    const { page, afterAction, apiContext } = await performAdminLogin(browser, {
      navigate: true,
    });
    const table = new TableClass();
    const table1 = new TableClass();
    const topic = new TopicClass();
    const dashboard = new DashboardClass();

    await table.create(apiContext);
    await topic.create(apiContext);
    await dashboard.create(apiContext);
    await table1.create(apiContext);

    const glossary1 = new Glossary();
    const glossaryTerm1 = new GlossaryTerm(glossary1);
    glossary1.data.terms = [glossaryTerm1];
    await glossary1.create(apiContext);
    await glossaryTerm1.create(apiContext);

    const assetsToBeAddedViaUI = [table, topic, dashboard];
    // Adding both table and its column as glossary term is assigned to both of them
    // and table columns are also count as assets
    const allAssets = [...assetsToBeAddedViaUI, table1, table1.children[0]];
    // A term on a table is inherited by every one of its columns, nested ones included, so each
    // column is listed as an asset too. `table` is the only one tagged at the table level, so it is
    // the only one contributing its whole column tree; `table1` carries the term on a single column,
    // already counted above. Derived from `children` rather than the hand-curated
    // `entityLinkColumnsName`, so the two cannot drift apart.
    const countFlattenedColumns = (columns: TableClass['children']): number =>
      columns.reduce(
        (total, column) =>
          total + 1 + countFlattenedColumns(column.children ?? []),
        0
      );
    const expectedAssetCount =
      allAssets.length + countFlattenedColumns(table.children);

    try {
      await test.step('Assign Glossary Term to table column', async () => {
        await redirectToHomePage(page);
        await table1.visitEntityPage(page);

        await assignGlossaryTermToChildren({
          page,
          glossaryTerm: glossaryTerm1.responseData,
          rowId: table1.childrenSelectorId ?? '',
          entityEndpoint: 'tables',
        });
      });

      await test.step('Rename Glossary Term', async () => {
        const newName = `PW.${uuid()}%${getRandomLastName()}`;
        await redirectToHomePage(page);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);
        await selectActiveGlossaryTerm(page, glossaryTerm1.data.displayName);

        const queryRes1 = page.waitForResponse(
          '/api/v1/search/query?q=*&index=all&from=0&*'
        );
        await page.getByTestId('assets').click();
        await queryRes1;
        await addAssetToGlossaryTerm(page, assetsToBeAddedViaUI, true);
        await renameGlossaryTerm(page, glossaryTerm1, newName);

        await page.click('[data-testid="overview"]');
        const queryRes = page.waitForResponse(
          '/api/v1/search/query?q=*&index=all&from=0&*'
        );
        await page.getByTestId('assets').click();
        await queryRes;
        await waitForAllLoadersToDisappear(page);
        await page
          .getByRole('tab', { name: 'Assets', selected: true })
          .waitFor();

        await expect(
          page.getByTestId('assets').getByTestId('filter-count')
        ).toContainText(`${expectedAssetCount}`);
      });

      await test.step('Verify the entity page by clicking on asset', async () => {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);

        await expect(
          page
            .getByTestId('KnowledgePanel.GlossaryTerms')
            .getByTestId('glossary-container')
            .getByTestId(`tag-${glossaryTerm1.responseData.fullyQualifiedName}`)
        ).toBeVisible();

        await redirectToHomePage(page);
        await topic.visitEntityPage(page);

        await expect(
          page
            .getByTestId('KnowledgePanel.GlossaryTerms')
            .getByTestId('glossary-container')
            .getByTestId(`tag-${glossaryTerm1.responseData.fullyQualifiedName}`)
        ).toBeVisible();

        await redirectToHomePage(page);
        await dashboard.visitEntityPage(page);

        await expect(
          page
            .getByTestId('KnowledgePanel.GlossaryTerms')
            .getByTestId('glossary-container')
            .getByTestId(`tag-${glossaryTerm1.responseData.fullyQualifiedName}`)
        ).toBeVisible();

        await redirectToHomePage(page);
        await table1.visitEntityPage(page);

        await expect(
          page
            .locator(`[data-row-key="${table1.childrenSelectorId}"]`)
            .getByTestId('glossary-container')
            .getByTestId(`tag-${glossaryTerm1.responseData.fullyQualifiedName}`)
        ).toBeVisible();
      });

      await test.step('Rename the same entity again', async () => {
        const newName = `PW Space.${uuid()}%${getRandomLastName()}`;
        await redirectToHomePage(page);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);
        await goToAssetsTab(
          page,
          glossaryTerm1.data.displayName,
          expectedAssetCount
        );
        await renameGlossaryTerm(page, glossaryTerm1, newName);
        await page.click('[data-testid="overview"]');
        const queryRes = page.waitForResponse(
          '/api/v1/search/query?q=*&index=all&from=0&*'
        );
        await page.getByTestId('assets').click();
        await queryRes;
        await page
          .getByRole('tab', { name: 'Assets', selected: true })
          .waitFor();

        await expect(
          page.getByTestId('assets').getByTestId('filter-count')
        ).toContainText(`${expectedAssetCount}`);
      });
    } finally {
      await table.delete(apiContext);
      await topic.delete(apiContext);
      await dashboard.delete(apiContext);
      await table1.delete(apiContext);
      await glossaryTerm1.delete(apiContext);
      await glossary1.delete(apiContext);
      await afterAction();
    }
  });

  test('Assign Glossary Term to entity and check assets', async ({
    browser,
  }) => {
    test.slow(true);

    const { page, afterAction, apiContext } = await performAdminLogin(browser, {
      navigate: true,
    });
    const table = new TableClass();
    const glossary1 = new Glossary();
    const glossaryTerm1 = new GlossaryTerm(glossary1);
    glossary1.data.terms = [glossaryTerm1];

    try {
      await table.create(apiContext);
      await glossary1.create(apiContext);
      await glossaryTerm1.create(apiContext);
      await table.visitEntityPage(page);
      await assignGlossaryTerm(
        page,
        glossaryTerm1.responseData,
        'Add',
        EntityTypeEndpoint.Table
      );
      await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
      await selectActiveGlossary(page, glossary1.data.displayName);
      await selectActiveGlossaryTerm(page, glossaryTerm1.data.displayName);
      await page.getByTestId('assets').click();
      await page.getByRole('tab', { name: 'Assets', selected: true }).waitFor();
      await expect
        .poll(async () =>
          Number(
            await page
              .getByTestId('assets')
              .getByTestId('filter-count')
              .textContent()
          )
        )
        .toBeGreaterThanOrEqual(1);
      const entityFqn = get(table, 'entityResponseData.fullyQualifiedName');

      await expect(
        page.getByTestId(`table-data-card_${entityFqn}`)
      ).toBeVisible();
    } finally {
      await table.delete(apiContext);
      await glossary1.delete(apiContext);
      await afterAction();
    }
  });

  test('Request description task for Glossary', async ({ browser }) => {
    test.slow(true);

    const { page, afterAction, apiContext } = await performAdminLogin(browser, {
      navigate: true,
    });
    const glossary1 = new Glossary();
    const user1 = new UserClass();

    try {
      await user1.create(apiContext);
      await glossary1.create(apiContext);
      await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
      await selectActiveGlossary(page, glossary1.data.displayName);

      const value: TaskDetails = {
        term: glossary1.data.name,
        assignee: user1.responseData.name,
      };

      const task = await createDescriptionTaskForGlossary(
        page,
        value,
        glossary1
      );
      await openEntityTasksTab(page);
      await openTaskDetails(page, task);

      const taskResolve = waitForTaskResolveResponse(page);
      await clickIgnoringToasts(page.getByTestId('approve-button').first());
      await taskResolve;

      await redirectToHomePage(page);
      await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
      await selectActiveGlossary(page, glossary1.data.displayName);

      await expect(
        page.locator('[data-testid="viewer-container"]')
      ).toContainText('Updated description');
    } finally {
      await glossary1.delete(apiContext);
      await afterAction();
    }
  });

  test('Request description task for Glossary Term', async ({ browser }) => {
    const { page, afterAction, apiContext } = await performAdminLogin(browser, {
      navigate: true,
    });
    const glossary1 = new Glossary();
    const user1 = new UserClass();
    const glossaryTerm1 = new GlossaryTerm(glossary1);
    glossary1.data.terms = [glossaryTerm1];

    try {
      await user1.create(apiContext);
      await glossary1.create(apiContext);
      await glossaryTerm1.create(apiContext);
      await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
      await selectActiveGlossary(page, glossary1.data.displayName);
      await selectActiveGlossaryTerm(page, glossaryTerm1.data.displayName);

      const value: TaskDetails = {
        term: glossaryTerm1.data.name,
        assignee: user1.responseData.name,
      };

      const task = await createDescriptionTaskForGlossary(
        page,
        value,
        glossaryTerm1,
        false
      );
      await openEntityTasksTab(page);
      await openTaskDetails(page, task);

      const taskResolve = waitForTaskResolveResponse(page);
      await clickIgnoringToasts(page.getByTestId('approve-button').first());
      await taskResolve;

      await redirectToHomePage(page);
      await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
      await selectActiveGlossary(page, glossary1.data.displayName);
      await selectActiveGlossaryTerm(page, glossaryTerm1.data.displayName);

      // The description renders after the term page finishes loading, so assert
      // on the locator rather than reading textContent once.
      await expect(
        page.locator('[data-testid="viewer-container"]')
      ).toContainText('Updated description');
    } finally {
      await glossaryTerm1.delete(apiContext);
      await glossary1.delete(apiContext);
      await afterAction();
    }
  });

  test('Request tags for Glossary', async ({ browser }) => {
    test.slow(true);

    const { page, afterAction, apiContext } = await performAdminLogin(browser, {
      navigate: true,
    });
    const { page: page1, afterAction: afterActionUser1 } =
      await performUserLogin(browser, user2);

    const glossary1 = new Glossary();
    try {
      await glossary1.create(apiContext);
      // Open by FQN so the /glossary auto-select redirect cannot replace the request-tags navigation.
      await page.goto(
        `/glossary/${encodeURIComponent(
          glossary1.responseData.fullyQualifiedName
        )}`,
        { waitUntil: 'domcontentloaded' }
      );
      await waitForAllLoadersToDisappear(page);

      const value: TaskDetails = {
        term: glossary1.data.name,
        assignee: user2.responseData.name,
        tag: 'PersonalData.Personal',
      };

      await page.getByTestId('request-entity-tags').click();
      await createTagTaskForGlossary(page, value, glossary1);
      await approveTagsTask(page1, value, glossary1);
    } finally {
      await glossary1.delete(apiContext);
      await afterAction();
      await afterActionUser1();
    }
  });

  test('Term should stay approved when changes made by reviewer', async ({
    browser,
  }) => {
    test.slow(true);

    const glossary = new Glossary();
    const glossaryTerm = new GlossaryTerm(glossary);

    const { page, afterAction, apiContext } = await performAdminLogin(browser, {
      navigate: true,
    });
    const { page: reviewerPage, afterAction: reviewerAfterAction } =
      await performUserLogin(browser, user4);

    try {
      await glossary.create(apiContext);
      await glossary.patch(apiContext, [
        {
          op: 'add',
          path: '/reviewers/0',
          value: {
            id: user4.responseData.id,
            type: 'user',
            displayName: user4.responseData.displayName,
            fullyQualifiedName: user4.responseData.fullyQualifiedName,
            name: user4.responseData.name,
          },
        },
      ]);

      await glossaryTerm.create(apiContext);

      await test.step('Navigate to glossary and verify workflow widget', async () => {
        await redirectToHomePage(page);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary.data.displayName);

        await verifyWorkflowInstanceExists(
          page,
          glossaryTerm.responseData.fullyQualifiedName
        );

        // Test workflow widget on hover
        const escapedFqn = glossaryTerm.data.fullyQualifiedName.replace(
          /"/g,
          '\\"'
        );
        const statusSelector = `[data-testid="${escapedFqn}-status"]`;
        await page.hover(statusSelector);

        await expect(
          page.locator('[data-testid="workflow-history-widget"]')
        ).toBeVisible();

        await clickOutside(page);

        // Test workflow widget on term details page
        await selectActiveGlossaryTerm(page, glossaryTerm.data.displayName);

        await expect(
          page.locator('[data-testid="workflow-history-widget"]')
        ).toBeVisible();
      });

      await test.step('Perform Changes by reviewer', async () => {
        await redirectToHomePage(reviewerPage);
        await reviewerPage.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(reviewerPage, glossary.data.displayName);
        await selectActiveGlossaryTerm(
          reviewerPage,
          glossaryTerm.data.displayName
        );

        await updateDescription(
          reviewerPage,
          'Demo description to be updated',
          true
        );

        await verifyGlossaryWorkflowReviewerCase(
          reviewerPage,
          glossaryTerm.responseData.fullyQualifiedName
        );

        const waitForInstanceRes = reviewerPage.waitForResponse(
          '/api/v1/governance/workflowInstanceStates/GlossaryTermApprovalWorkflow/*'
        );
        await reviewerPage.reload({ waitUntil: 'domcontentloaded' });
        await waitForInstanceRes;
        await reviewerPage.getByTestId('workflow-history-widget').click();

        await expect(
          reviewerPage
            .getByTestId('workflow-history-widget')
            .getByText('Auto-Approved by Reviewer')
        ).toBeVisible();
      });
    } finally {
      await glossaryTerm.delete(apiContext);
      await glossary.delete(apiContext);
      await afterAction();
      await reviewerAfterAction();
    }
  });

  test.afterAll(async ({ browser }) => {
    const { afterAction, apiContext } = await performAdminLogin(browser);
    await user1.delete(apiContext);
    await user2.delete(apiContext);
    await user3.delete(apiContext);
    await team.delete(apiContext);
    await user4.delete(apiContext);
    await afterAction();
  });
});
