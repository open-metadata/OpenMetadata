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
import { migratedTo } from '../../constant/migration';
import { GLOSSARY_ROUTE } from '../../constant/sidebar';
import { Domain } from '../../support/domain/Domain';
import { DashboardClass } from '../../support/entity/DashboardClass';
import { EntityTypeEndpoint } from '../../support/entity/Entity.interface';
import { EntityDataClass } from '../../support/entity/EntityDataClass';
import { TableClass } from '../../support/entity/TableClass';
import { TopicClass } from '../../support/entity/TopicClass';
import { Glossary } from '../../support/glossary/Glossary';
import { GlossaryTerm } from '../../support/glossary/GlossaryTerm';
import { TeamClass } from '../../support/team/TeamClass';
import { AdminClass } from '../../support/user/AdminClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { okJson } from '../../utils/apiResponse';
import {
  clearMockedWebSocket,
  emitDeleteFailure,
  expectGlossaryNotVisible,
  expectGlossaryVisible,
  initiateDelete,
  mockDeleteApiSuccess,
  setupMockedWebSocket,
  waitForGlossaryListRefetch,
} from '../../utils/asyncDelete';
import {
  clickIgnoringToasts,
  clickOutside,
  expectNoErrorToast,
  getAuthContext,
  getRandomLastName,
  getToken,
  redirectToHomePage,
  uuid,
  visitGlossaryPage,
} from '../../utils/common';
import { switchNavbarDomain } from '../../utils/domain';
import {
  addMultiOwner,
  assignGlossaryTerm,
  assignGlossaryTermToChildren,
  assignTag,
  getEncodedFqn,
  updateDescription,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import {
  addAssetToGlossaryTerm,
  addReferences,
  addRelatedTerms,
  addSynonyms,
  approveGlossaryTermTask,
  approveTagsTask,
  assignTagToGlossaryTerm,
  changeTermHierarchyFromModal,
  checkGlossaryTermDetails,
  confirmationDragAndDropGlossary,
  createDescriptionTaskForGlossary,
  createGlossary,
  createGlossaryTerm,
  createGlossaryTerms,
  createTagTaskForGlossary,
  deleteGlossaryOrGlossaryTerm,
  deselectColumns,
  dragAndDropColumn,
  dragAndDropTerm,
  ensureColumnsVisible,
  fillGlossaryTermDetails,
  filterStatus,
  goToAssetsTab,
  openColumnDropdown,
  performExpandAll,
  renameGlossaryTerm,
  selectActiveGlossary,
  selectActiveGlossaryTerm,
  selectColumns,
  setupGlossaryDenyPermissionTest,
  toggleBulkActionColumnsSelection,
  updateGlossaryReviewer,
  updateGlossaryTermDataFromTree,
  updateGlossaryTermOwners,
  updateGlossaryTermReviewers,
  validateGlossaryTerm,
  verifyAllColumns,
  verifyAssetModalFilters,
  verifyColumnsVisibility,
  verifyGlossaryDetails,
  verifyGlossaryWorkflowReviewerCase,
  verifyTaskCreated,
  verifyWorkflowInstanceExists,
} from '../../utils/glossary';
import {
  createGlossaryFromForm,
  createGlossaryTermFromForm,
  editGlossaryTermFromForm,
  fillGlossaryForm,
  fillGlossaryTermForm,
  getGlossaryFormOptionField,
  openAddChildGlossaryTermForm,
  openAddGlossaryForm,
  saveGlossaryForm,
  saveGlossaryFormExpectingError,
  saveGlossaryTermForm,
} from '../../utils/glossaryForm';
import {
  applyGlossaryPicker,
  openGlossaryPicker,
  toggleGlossaryTermInPicker,
} from '../../utils/glossaryPicker';
import { loginAsIsolatedAdmin } from '../../utils/isolatedDomainUser';
import { TaskDetails, waitForTaskResolveResponse } from '../../utils/task';
import { performUserLogin } from '../../utils/user';

const user1 = new UserClass();
const user2 = new UserClass();
const team = new TeamClass();
const user3 = new UserClass();
const user4 = new UserClass();
const adminUser = new UserClass();

test.describe('Glossary tests', () => {
  test.beforeAll(async ({ browser }) => {
    const { afterAction, apiContext } = await performAdminLogin(browser);
    await user2.create(apiContext);
    await user1.create(apiContext);
    await user3.create(apiContext);
    await user4.create(apiContext);
    await adminUser.create(apiContext);
    await adminUser.setAdminRole(apiContext);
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

  test(
    'Update Glossary and Glossary Term',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryEdit.browser.test.tsx'
    ),
    async ({ browser }) => {
      test.slow(true);

      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary1 = new Glossary();
      const glossaryTerm1 = new GlossaryTerm(glossary1);
      glossary1.data.terms = [glossaryTerm1];

      /* We are creating another Glossary in order to avoid glossaryTerm2 to be moved to IN_REVIEW Status. */
      const glossary2 = new Glossary();
      const glossaryTerm2 = new GlossaryTerm(glossary2);
      glossary2.data.terms = [glossaryTerm2];

      const user3 = new UserClass();
      const user4 = new UserClass();

      await glossary1.create(apiContext);
      await glossary2.create(apiContext);
      await glossaryTerm1.create(apiContext);
      await glossaryTerm2.create(apiContext);
      await user3.create(apiContext);
      await user4.create(apiContext);

      try {
        await test.step('Update Glossary', async () => {
          await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
          await selectActiveGlossary(page, glossary1.data.displayName);

          // Update description
          await updateDescription(page, 'Demo description to be updated');

          // Update Owners
          await addMultiOwner({
            page,
            ownerNames: [user3.getUserDisplayName()],
            activatorBtnDataTestId: 'add-owner',
            resultTestId: 'glossary-right-panel-owner-link',
            endpoint: EntityTypeEndpoint.Glossary,
            isSelectableInsideForm: false,
            type: 'Users',
          });

          // Update Reviewer
          await addMultiOwner({
            page,
            ownerNames: [user3.getUserDisplayName()],
            activatorBtnDataTestId: 'Add',
            resultTestId: 'glossary-reviewer-name',
            endpoint: EntityTypeEndpoint.Glossary,
            type: 'Users',
          });

          await assignTag(
            page,
            'PersonalData.Personal',
            'Add',
            EntityTypeEndpoint.Glossary,
            'tabs'
          );
        });

        await test.step('Update Glossary Term', async () => {
          await redirectToHomePage(page);
          await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
          await selectActiveGlossary(page, glossary1.data.displayName);
          await selectActiveGlossaryTerm(page, glossaryTerm1.data.displayName);
          // Update description
          await updateDescription(page, 'Demo description to be updated');

          // Update Synonyms
          await addSynonyms(page, [getRandomLastName(), getRandomLastName()]);

          // Update References
          const references = [
            { name: getRandomLastName(), url: 'http://example.com' },
            { name: getRandomLastName(), url: 'http://trial.com' },
          ];
          await addReferences(page, references);

          // Update Related Terms
          await addRelatedTerms(page, [glossaryTerm2]);

          // Update Tag
          await assignTagToGlossaryTerm(
            page,
            'PersonalData.Personal',
            'Add',
            'glossary-term'
          );
        });
      } finally {
        await glossaryTerm1.delete(apiContext);
        await glossaryTerm2.delete(apiContext);
        await glossary1.delete(apiContext);
        await glossary2.delete(apiContext);
        await user3.delete(apiContext);
        await user4.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Add, Update and Verify Data Glossary Term',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermsTable.browser.test.tsx'
    ),
    async ({ browser }) => {
      test.slow(true);

      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary1 = new Glossary();
      const glossaryTerm1 = new GlossaryTerm(glossary1);
      const owner1 = new UserClass();
      const reviewer1 = new UserClass();

      try {
        await glossary1.create(apiContext);
        await glossaryTerm1.create(apiContext);
        await owner1.create(apiContext);
        await reviewer1.create(apiContext);
        await redirectToHomePage(page);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);

        await updateGlossaryTermOwners(page, glossaryTerm1.data, [
          {
            name: `${owner1.data.firstName}${owner1.data.lastName}`,
            type: 'user',
          },
        ]);

        await updateGlossaryTermReviewers(page, glossaryTerm1.data, [
          {
            name: `${reviewer1.data.firstName}${reviewer1.data.lastName}`,
            type: 'user',
          },
        ]);

        await openColumnDropdown(page);
        await selectColumns(page, ['reviewers']);
        await verifyColumnsVisibility(page, ['Reviewer'], true);

        // Verify the Reviewer
        await expect(
          page.getByTestId(reviewer1.responseData?.['displayName'])
        ).toBeVisible();

        // Verify the Owner
        await expect(
          page.getByTestId(owner1.responseData?.['displayName'])
        ).toBeVisible();

        await checkGlossaryTermDetails(
          page,
          glossaryTerm1.data,
          owner1,
          reviewer1
        );
      } finally {
        await glossaryTerm1.delete(apiContext);
        await glossary1.delete(apiContext);
        await owner1.delete(apiContext);
        await reviewer1.delete(apiContext);
        await afterAction();
      }
    }
  );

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

  test(
    'Verify asset selection modal filters are shown upfront',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermAssets.browser.test.tsx'
    ),
    async ({ browser }) => {
      test.slow(true);

      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );

      const glossary1 = new Glossary();
      const glossaryTerm1 = new GlossaryTerm(glossary1);
      glossary1.data.terms = [glossaryTerm1];
      await glossary1.create(apiContext);
      await glossaryTerm1.create(apiContext);

      try {
        await test.step('Verify filters are visible upfront and can be applied', async () => {
          await redirectToHomePage(page);
          await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
          await selectActiveGlossary(page, glossary1.data.displayName);
          await goToAssetsTab(page, glossaryTerm1.data.displayName);
          await verifyAssetModalFilters(page);
        });
      } finally {
        await glossaryTerm1.delete(apiContext);
        await glossary1.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Drag and Drop Glossary Term',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryTermsTable.browser.test.tsx',
      'GlossaryTermResourceIT#test_moveTermToSameGlossary'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary1 = new Glossary();
      const glossaryTerm1 = new GlossaryTerm(glossary1);
      const glossaryTerm2 = new GlossaryTerm(glossary1);
      glossary1.data.terms = [glossaryTerm1, glossaryTerm2];

      try {
        await glossary1.create(apiContext);
        await glossaryTerm1.create(apiContext);
        await glossaryTerm2.create(apiContext);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);

        await test.step('Drag and Drop Glossary Term', async () => {
          await dragAndDropTerm(
            page,
            glossaryTerm1.data.displayName,
            glossaryTerm2.data.displayName
          );

          await confirmationDragAndDropGlossary(
            page,
            glossaryTerm1.data.name,
            glossaryTerm2.data.name
          );

          await expect(
            page.getByRole('rowheader', {
              name: glossaryTerm1.responseData.displayName,
            })
          ).not.toBeVisible();

          await performExpandAll(page);

          await expect(
            page.getByRole('rowheader', {
              name: glossaryTerm1.responseData.displayName,
            })
          ).toBeVisible();
        });

        await test.step('Drag and Drop Glossary Term back at parent level', async () => {
          await redirectToHomePage(page);
          await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
          await selectActiveGlossary(page, glossary1.data.displayName);
          await performExpandAll(page);

          await dragAndDropTerm(
            page,
            glossaryTerm1.data.displayName,
            'Terms' // Header Cell
          );

          await confirmationDragAndDropGlossary(
            page,
            glossaryTerm1.data.name,
            glossary1.responseData.displayName,
            true
          );

          // verify the term is moved back at parent level
          await expect(
            page.getByRole('rowheader', {
              name: glossaryTerm1.responseData.displayName,
            })
          ).toBeVisible();
        });
      } finally {
        await glossary1.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Drag and Drop Glossary Term Approved Terms having reviewer',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermsTable.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary1 = new Glossary();
      const glossaryTerm1 = new GlossaryTerm(glossary1);
      const glossaryTerm2 = new GlossaryTerm(glossary1);
      const user1 = new UserClass();
      glossary1.data.terms = [glossaryTerm1, glossaryTerm2];

      try {
        await user1.create(apiContext);
        await glossary1.create(apiContext);
        await glossaryTerm1.create(apiContext);
        await glossaryTerm2.create(apiContext);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);

        await test.step('Update Glossary Term Reviewer', async () => {
          await updateGlossaryReviewer(page, [
            `${user1.data.firstName}${user1.data.lastName}`,
          ]);
        });

        await test.step('Drag and Drop Glossary Term', async () => {
          await dragAndDropTerm(
            page,
            glossaryTerm1.data.displayName,
            glossaryTerm2.data.displayName
          );

          await confirmationDragAndDropGlossary(
            page,
            glossaryTerm1.data.name,
            glossaryTerm2.data.name,
            false,
            true
          );

          await expect(
            page.getByRole('rowheader', {
              name: glossaryTerm1.responseData.displayName,
            })
          ).not.toBeVisible();

          await performExpandAll(page);

          await expect(
            page.getByRole('rowheader', {
              name: glossaryTerm1.responseData.displayName,
            })
          ).toBeVisible();
        });
      } finally {
        await user1.delete(apiContext);
        await glossary1.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Change glossary term hierarchy using menu options',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryHeaderActions.browser.test.tsx',
      'GlossaryTermResourceIT#test_moveTermToSameGlossary'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary1 = new Glossary();
      const glossaryTerm1 = new GlossaryTerm(glossary1);
      const glossaryTerm2 = new GlossaryTerm(glossary1);
      glossary1.data.terms = [glossaryTerm1, glossaryTerm2];

      try {
        await glossary1.create(apiContext);
        await glossaryTerm1.create(apiContext);
        await glossaryTerm2.create(apiContext);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);
        await selectActiveGlossaryTerm(page, glossaryTerm1.data.displayName);

        await changeTermHierarchyFromModal(
          page,
          glossaryTerm2.responseData.displayName,
          glossaryTerm2.responseData.fullyQualifiedName
        );

        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);

        await expect(
          page.getByRole('rowheader', {
            name: glossaryTerm1.responseData.displayName,
          })
        ).not.toBeVisible();

        await performExpandAll(page);

        await expect(
          page.getByRole('rowheader', {
            name: glossaryTerm1.responseData.displayName,
          })
        ).toBeVisible();
      } finally {
        await glossary1.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Change glossary term hierarchy using menu options across glossary',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryHeaderActions.browser.test.tsx',
      'GlossaryTermResourceIT#test_moveTermToAnotherGlossaryRoot'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary1 = new Glossary();
      const glossaryTerm1 = new GlossaryTerm(glossary1);
      const glossary2 = new Glossary();
      const glossaryTerm2 = new GlossaryTerm(glossary2);
      glossary1.data.terms = [glossaryTerm1];
      glossary2.data.terms = [glossaryTerm2];

      try {
        await glossary1.create(apiContext);
        await glossary2.create(apiContext);
        await glossaryTerm1.create(apiContext);
        await glossaryTerm2.create(apiContext);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);
        await selectActiveGlossaryTerm(page, glossaryTerm1.data.displayName);

        await changeTermHierarchyFromModal(
          page,
          glossaryTerm2.responseData.displayName,
          glossaryTerm2.responseData.fullyQualifiedName,
          true
        );

        // Verify the term is no longer in the source glossary (glossary1)
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);

        await expect(
          page.getByRole('rowheader', {
            name: glossaryTerm1.responseData.displayName,
          })
        ).not.toBeVisible();

        await selectActiveGlossary(page, glossary2.data.displayName);

        await performExpandAll(page);

        await expect(
          page.getByRole('rowheader', {
            name: glossaryTerm1.responseData.displayName,
          })
        ).toBeVisible();

        await test.step('Delete glossary to verify broken relation', async () => {
          await glossary1.delete(apiContext);
          await redirectToHomePage(page);
          await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
          await selectActiveGlossary(page, glossary2.data.displayName);

          // Other workers' success toasts reach this page too; only an error means a broken relation.
          await expectNoErrorToast(page);
        });
      } finally {
        await glossary2.delete(apiContext);
        await afterAction();
      }
    }
  );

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

      await page.getByTestId('request-description').click();

      await createDescriptionTaskForGlossary(page, value, glossary1);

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

      await page.getByTestId('request-description').click();

      await createDescriptionTaskForGlossary(page, value, glossaryTerm1, false);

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

  test(
    'Delete Glossary and Glossary Term using Delete Modal',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryDelete.browser.test.tsx',
      'GlossaryResourceIT#delete_async_with_recursive_hardDelete'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performUserLogin(
        browser,
        adminUser
      );
      await redirectToHomePage(page);
      const glossary1 = new Glossary();
      const glossaryTerm1 = new GlossaryTerm(glossary1);
      glossary1.data.terms = [glossaryTerm1];
      await glossary1.create(apiContext);
      await glossaryTerm1.create(apiContext);
      await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
      await selectActiveGlossary(page, glossary1.data.displayName);

      // Delete Glossary Term
      await selectActiveGlossaryTerm(page, glossaryTerm1.data.displayName);
      await deleteGlossaryOrGlossaryTerm(page, glossaryTerm1.data.name, true);

      // Delete Glossary
      await deleteGlossaryOrGlossaryTerm(page, glossary1.data.name);
      await afterAction();
    }
  );

  test(
    'Async Delete - single delete success',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryDelete.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performUserLogin(
        browser,
        adminUser
      );
      await redirectToHomePage(page);
      const glossary1 = new Glossary();

      try {
        await glossary1.create(apiContext);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);
        await expectGlossaryVisible(page, glossary1.data.displayName);

        await initiateDelete(page);

        await expect(
          page
            .getByTestId('glossary-left-panel')
            .getByRole('link', { name: glossary1.data.displayName })
        ).not.toBeVisible();
      } finally {
        await afterAction();
      }
    }
  );

  test(
    'Async Delete - WebSocket failure triggers recovery',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryDelete.browser.test.tsx'
    ),
    async ({ browser }) => {
      // Create page and set up mocked WebSocket BEFORE navigation
      const page = await browser.newPage();
      await setupMockedWebSocket(page);

      // Login on this page (WebSocket is fully mocked, no real server connection)
      const admin = new AdminClass();
      await admin.signIn(page);
      await redirectToHomePage(page);
      const token = await getToken(page);
      const apiContext = await getAuthContext(token);

      const glossary1 = new Glossary();

      try {
        await glossary1.create(apiContext);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);
        await expectGlossaryVisible(page, glossary1.data.displayName);

        // Mock API to return success with jobId (but don't actually delete)
        const jobId = await mockDeleteApiSuccess(page, 'glossaries');

        // Initiate delete - UI will optimistically remove the glossary
        await initiateDelete(page);
        await expectGlossaryNotVisible(page, glossary1.data.displayName);

        // Simulate WebSocket failure event - this should trigger recovery
        const refetch = waitForGlossaryListRefetch(page);
        emitDeleteFailure(jobId, glossary1.data.name);
        const refetchRes = await refetch;
        expect(refetchRes.status()).toBe(200);

        // Item should be restored after failure
        await expectGlossaryVisible(page, glossary1.data.displayName);
      } finally {
        clearMockedWebSocket();
        await glossary1.delete(apiContext);
        await apiContext.dispose();
        await page.close();
      }
    }
  );

  test(
    'Async Delete - multiple deletes all succeed',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryDelete.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performUserLogin(
        browser,
        adminUser
      );
      await redirectToHomePage(page);
      const glossaryA = new Glossary();
      const glossaryB = new Glossary();
      const glossaryC = new Glossary();

      try {
        await glossaryA.create(apiContext);
        await glossaryB.create(apiContext);
        await glossaryC.create(apiContext);

        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await expectGlossaryVisible(page, glossaryA.data.displayName);
        await expectGlossaryVisible(page, glossaryB.data.displayName);
        await expectGlossaryVisible(page, glossaryC.data.displayName);

        // Delete A
        await selectActiveGlossary(page, glossaryA.data.displayName);
        await initiateDelete(page);

        // Delete B
        await selectActiveGlossary(page, glossaryB.data.displayName);
        await initiateDelete(page);

        // A and B deleted, C remains
        await expect(
          page
            .getByTestId('glossary-left-panel')
            .getByRole('link', { name: glossaryA.data.displayName })
        ).not.toBeVisible();
        await expect(
          page
            .getByTestId('glossary-left-panel')
            .getByRole('link', { name: glossaryB.data.displayName })
        ).not.toBeVisible();

        await expectGlossaryVisible(page, glossaryC.data.displayName);
      } finally {
        await glossaryC.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Async Delete - multiple deletes with mixed results',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryDelete.browser.test.tsx'
    ),
    async ({ browser }) => {
      test.slow(true);

      // Create page and set up mocked WebSocket BEFORE navigation
      const page = await browser.newPage();
      await setupMockedWebSocket(page);

      // Login on this page
      const admin = new AdminClass();
      await admin.signIn(page);
      await redirectToHomePage(page);
      const token = await getToken(page);
      const apiContext = await getAuthContext(token);

      const glossaryA = new Glossary();
      const glossaryB = new Glossary();
      const glossaryC = new Glossary();

      try {
        await glossaryA.create(apiContext);
        await glossaryB.create(apiContext);
        await glossaryC.create(apiContext);

        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await expectGlossaryVisible(page, glossaryA.data.displayName);
        await expectGlossaryVisible(page, glossaryB.data.displayName);
        await expectGlossaryVisible(page, glossaryC.data.displayName);

        // Delete A via API — the WS is mocked so UI-initiated async delete cannot
        // be confirmed without emitting a WS event; the synchronous API delete
        // guarantees A is gone before we navigate and verify.
        await glossaryA.delete(apiContext);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await expectGlossaryVisible(page, glossaryB.data.displayName);
        await expectGlossaryVisible(page, glossaryC.data.displayName);
        await expectGlossaryNotVisible(page, glossaryA.data.displayName);

        // Delete B (fails via mocked WebSocket event)
        await selectActiveGlossary(page, glossaryB.data.displayName);
        const jobIdB = await mockDeleteApiSuccess(page, 'glossaries');
        await initiateDelete(page);

        const refetch = waitForGlossaryListRefetch(page);
        emitDeleteFailure(jobIdB, glossaryB.data.name);
        const refetchRes = await refetch;
        expect(refetchRes.status()).toBe(200);

        // No navigation — the client already has the correct state after the refetch.
        // A full reload would wipe the mock and fetch server state instead of testing
        // that the UI correctly handled the failure event.

        // A deleted, B restored, C untouched
        await expectGlossaryVisible(page, glossaryB.data.displayName);
        await expectGlossaryVisible(page, glossaryC.data.displayName);
        await expect(
          page
            .getByTestId('glossary-left-panel')
            .getByRole('link', { name: glossaryA.data.displayName })
        ).not.toBeVisible();
      } finally {
        clearMockedWebSocket();
        await glossaryB.delete(apiContext);
        await glossaryC.delete(apiContext);
        await apiContext.dispose();
        await page.close();
      }
    }
  );

  test(
    'Verify Expand All For Nested Glossary Terms',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermsTable.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary1 = new Glossary();
      const glossaryTerm1 = new GlossaryTerm(glossary1);
      await glossary1.create(apiContext);
      await glossaryTerm1.create(apiContext);
      const glossaryTerm2 = new GlossaryTerm(
        glossary1,
        glossaryTerm1.responseData.fullyQualifiedName
      );
      await glossaryTerm2.create(apiContext);
      const glossaryTerm3 = new GlossaryTerm(
        glossary1,
        glossaryTerm2.responseData.fullyQualifiedName
      );
      await glossaryTerm3.create(apiContext);

      try {
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);
        await selectActiveGlossaryTerm(page, glossaryTerm1.data.displayName);
        await page.getByTestId('terms').click();

        await waitForAllLoadersToDisappear(page);

        await performExpandAll(page);

        await expect(
          page.getByRole('rowheader', { name: glossaryTerm2.data.displayName })
        ).toBeVisible();
        await expect(
          page.getByRole('rowheader', { name: glossaryTerm3.data.displayName })
        ).toBeVisible();
      } finally {
        await glossaryTerm3.delete(apiContext);
        await glossaryTerm2.delete(apiContext);
        await glossaryTerm1.delete(apiContext);
        await glossary1.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Column selection and visibility for Glossary Terms table',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermsTable.browser.test.tsx'
    ),
    async ({ browser }) => {
      test.slow(true);
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary1 = new Glossary();
      const glossaryTerm1 = new GlossaryTerm(glossary1);
      const glossaryTerm2 = new GlossaryTerm(glossary1);
      glossary1.data.terms = [glossaryTerm1, glossaryTerm2];

      try {
        await glossary1.create(apiContext);
        await glossaryTerm1.create(apiContext);
        await glossaryTerm2.create(apiContext);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);

        await test.step('Open column dropdown and select columns and check if they are visible', async () => {
          await openColumnDropdown(page);
          const columnKeys = ['reviewers', 'synonyms'];
          const columnLabels = ['Reviewer', 'Synonyms'];
          await selectColumns(page, columnKeys);
          await verifyColumnsVisibility(page, columnLabels, true);

          await page.reload({ waitUntil: 'domcontentloaded' });

          await verifyColumnsVisibility(page, columnLabels, true);
        });

        await test.step('Open column dropdown and deselect columns and check if they are hidden', async () => {
          await openColumnDropdown(page);
          const columnKeys = ['reviewers', 'owners'];
          const columnLabels = ['Reviewer', 'Owners'];
          await deselectColumns(page, columnKeys);
          await verifyColumnsVisibility(page, columnLabels, false);

          await page.reload({ waitUntil: 'domcontentloaded' });

          await verifyColumnsVisibility(page, columnLabels, false);
        });

        await test.step('View All columns selection', async () => {
          await toggleBulkActionColumnsSelection(page, false);
          const tableColumns = [
            'TERMS',
            'DESCRIPTION',
            'REVIEWER',
            'SYNONYMS',
            'OWNERS',
            'STATUS',
            'ACTIONS',
          ];
          await verifyAllColumns(page, tableColumns, true);

          await page.reload({ waitUntil: 'domcontentloaded' });

          await verifyAllColumns(page, tableColumns, true);
        });

        await test.step('Hide All columns selection', async () => {
          await toggleBulkActionColumnsSelection(page, true);
          const tableColumns = [
            'DESCRIPTION',
            'REVIEWER',
            'SYNONYMS',
            'OWNERS',
            'STATUS',
          ];
          await verifyAllColumns(page, tableColumns, false);

          await page.reload({ waitUntil: 'domcontentloaded' });

          await verifyAllColumns(page, tableColumns, false);
        });
      } finally {
        await glossaryTerm1.delete(apiContext);
        await glossaryTerm2.delete(apiContext);
        await glossary1.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Glossary Terms Table Status filtering',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermsStatusFilter.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary1 = new Glossary();
      const glossaryTerm1 = new GlossaryTerm(glossary1);
      const glossaryTerm2 = new GlossaryTerm(glossary1);
      glossary1.data.terms = [glossaryTerm1, glossaryTerm2];

      try {
        await glossary1.create(apiContext);
        await glossaryTerm1.create(apiContext);
        await glossaryTerm2.create(apiContext);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);

        await test.step('Deselect status and check if the table has filtered rows', async () => {
          await filterStatus(page, ['Draft'], ['Approved']);
        });

        await test.step('Re-select the status and check if it appears again', async () => {
          await filterStatus(page, ['Draft'], ['Draft', 'Approved']);
        });
      } finally {
        await glossaryTerm1.delete(apiContext);
        await glossaryTerm2.delete(apiContext);
        await glossary1.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Column dropdown drag-and-drop functionality for Glossary Terms table',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermsTable.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary1 = new Glossary();
      const glossaryTerm1 = new GlossaryTerm(glossary1);
      glossary1.data.terms = [glossaryTerm1];
      try {
        await glossary1.create(apiContext);
        await glossaryTerm1.create(apiContext);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);
        await openColumnDropdown(page);
        await ensureColumnsVisible(page, [
          { key: 'owners', label: 'Owners' },
          { key: 'status', label: 'Status' },
        ]);
        const dragColumnKey = 'status';
        const dropColumnKey = 'owners';
        await dragAndDropColumn(page, dragColumnKey, dropColumnKey);
        await page.locator('thead th').first().waitFor({ state: 'visible' });
        const columnHeaders = page.locator('thead th');
        // eslint-disable-next-line playwright/prefer-web-first-assertions
        const columnText = await columnHeaders.allTextContents();

        expect(columnText).toEqual(
          columnText.includes('Actions')
            ? ['Terms', 'Description', 'Owners', 'Status', 'Actions']
            : ['Terms', 'Description', 'Owners', 'Status']
        );
      } finally {
        await glossaryTerm1.delete(apiContext);
        await glossary1.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Glossary Term Update in Glossary Page should persist tree',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermsTable.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary1 = new Glossary();
      const glossaryTerm1 = new GlossaryTerm(glossary1);
      await glossary1.create(apiContext);
      await glossaryTerm1.create(apiContext);
      const glossaryTerm2 = new GlossaryTerm(
        glossary1,
        glossaryTerm1.responseData.fullyQualifiedName
      );
      await glossaryTerm2.create(apiContext);
      const glossaryTerm3 = new GlossaryTerm(
        glossary1,
        glossaryTerm2.responseData.fullyQualifiedName
      );
      await glossaryTerm3.create(apiContext);

      try {
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);

        await performExpandAll(page);

        await expect(
          page.getByRole('rowheader', { name: glossaryTerm1.data.displayName })
        ).toBeVisible();

        await expect(
          page.getByRole('rowheader', { name: glossaryTerm2.data.displayName })
        ).toBeVisible();

        await expect(
          page.getByRole('rowheader', { name: glossaryTerm3.data.displayName })
        ).toBeVisible();

        await updateGlossaryTermDataFromTree(
          page,
          glossaryTerm2.responseData.fullyQualifiedName
        );
      } finally {
        await glossaryTerm3.delete(apiContext);
        await glossaryTerm2.delete(apiContext);
        await glossaryTerm1.delete(apiContext);
        await glossary1.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Add Glossary Term inside another Term',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermCreate.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary1 = new Glossary();
      const glossaryTerm1 = new GlossaryTerm(glossary1);
      const glossary2 = new Glossary();
      glossary2.data.terms = [new GlossaryTerm(glossary2)];

      try {
        await glossary1.create(apiContext);
        await glossaryTerm1.create(apiContext);
        await redirectToHomePage(page);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);
        await selectActiveGlossaryTerm(page, glossaryTerm1.data.displayName);
        await page.getByTestId('terms').click();

        await waitForAllLoadersToDisappear(page);

        await createGlossaryTerm(
          page,
          glossary2.data.terms[0].data,
          'Approved',
          false,
          true
        );
      } finally {
        await glossaryTerm1.delete(apiContext);
        await glossary1.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Check for duplicate Glossary Term',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryFormValidation.browser.test.tsx',
      'GlossaryTermResourceIT#test_createDuplicateGlossaryTerm'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary1 = new Glossary('PW_TEST_GLOSSARY');
      const glossaryTerm1 = new GlossaryTerm(
        glossary1,
        undefined,
        'PW_TEST_TERM'
      );
      const glossaryTerm2 = new GlossaryTerm(
        glossary1,
        undefined,
        'Pw_test_term'
      );
      await glossary1.create(apiContext);

      try {
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);

        await test.step('Create Glossary Term One', async () => {
          await fillGlossaryTermDetails(page, glossaryTerm1.data, false, false);
          await saveGlossaryTermForm(page, 'create');
        });

        await test.step('Create Glossary Term Two', async () => {
          await fillGlossaryTermDetails(page, glossaryTerm2.data, false, false);
          await saveGlossaryFormExpectingError(
            page,
            'glossaryTerm',
            `Glossary Term "${glossaryTerm2.data.name}" already exists. Duplicated glossary terms are not allowed.`
          );
        });
      } finally {
        await glossary1.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Check for duplicate Glossary Term with Glossary having dot in name',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryFormValidation.browser.test.tsx',
      'GlossaryTermResourceIT#test_duplicateTermInGlossaryWithDottedName'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary1 = new Glossary();
      const glossaryTerm1 = new GlossaryTerm(
        glossary1,
        undefined,
        'PW_TEST_TERM'
      );
      const glossaryTerm2 = new GlossaryTerm(
        glossary1,
        undefined,
        'Pw_test_term'
      );
      await glossary1.create(apiContext);

      try {
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary1.data.displayName);

        await test.step('Create Glossary Term One', async () => {
          await fillGlossaryTermDetails(page, glossaryTerm1.data, false, false);
          await saveGlossaryTermForm(page, 'create');
        });

        await test.step('Create Glossary Term Two', async () => {
          await fillGlossaryTermDetails(page, glossaryTerm2.data, false, false);
          await saveGlossaryFormExpectingError(
            page,
            'glossaryTerm',
            `Glossary Term "${glossaryTerm2.data.name}" already exists. Duplicated glossary terms are not allowed.`
          );
        });
      } finally {
        await glossary1.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Verify Glossary Deny Permission',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryHeaderActions.browser.test.tsx',
      'GlossaryResourceIT#getByName_aDenyRuleOnATagRefusesTheGlossary'
    ),
    async ({ browser }) => {
      const { afterAction, apiContext } = await performAdminLogin(browser);

      const { dataConsumerUser, glossary1, cleanup } =
        await setupGlossaryDenyPermissionTest(apiContext, true);

      const { page: dataConsumerPage, afterAction: consumerAfterAction } =
        await performUserLogin(browser, dataConsumerUser);

      try {
        await redirectToHomePage(dataConsumerPage);
        // Listings leave out rows a deny rule refuses (ADR:2026-11-03-a-listing-returns-only-rows-the-caller-may-read),
        // so the denied glossary is reachable only by its URL.
        const fqn = glossary1.responseData.fullyQualifiedName;
        const deniedResponse = dataConsumerPage.waitForResponse(
          (response) =>
            response.request().method() === 'GET' &&
            decodeURIComponent(new URL(response.url()).pathname) ===
              `/api/v1/glossaries/name/${fqn}`
        );
        await dataConsumerPage.goto(`${GLOSSARY_ROUTE}/${getEncodedFqn(fqn)}`, {
          waitUntil: 'commit',
        });
        expect((await deniedResponse).status()).toBe(403);
        // A refused glossary or term shows the page's empty state, not a permission screen.
        await expect(
          dataConsumerPage.getByText('No data available')
        ).toBeVisible();
        await expect(
          dataConsumerPage.getByTestId('permission-error-placeholder')
        ).toHaveCount(0);
      } finally {
        await consumerAfterAction();
        await cleanup(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Verify Glossary Term Deny Permission',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryHeaderActions.browser.test.tsx',
      'GlossaryTermResourceIT#listing_leavesOutATermADenyRuleRefuses'
    ),
    async ({ browser }) => {
      const { afterAction, apiContext } = await performAdminLogin(browser);

      const { dataConsumerUser, glossary1, glossaryTerm1, cleanup } =
        await setupGlossaryDenyPermissionTest(apiContext, false);

      const {
        page: dataConsumerPage,
        apiContext: dataConsumerApiContext,
        afterAction: consumerAfterAction,
      } = await performUserLogin(browser, dataConsumerUser);

      try {
        await redirectToHomePage(dataConsumerPage);
        // Listings leave out rows a deny rule refuses (ADR:2026-11-03-a-listing-returns-only-rows-the-caller-may-read).
        const termList = await okJson<{ data: { id: string }[] }>(
          await dataConsumerApiContext.get(
            `/api/v1/glossaryTerms?glossary=${glossary1.responseData.id}&limit=50`
          ),
          'glossaryTerms list as data consumer'
        );

        expect(termList.data.map((term) => term.id)).not.toContain(
          glossaryTerm1.responseData.id
        );
        const fqn = glossaryTerm1.responseData.fullyQualifiedName;
        const deniedResponse = dataConsumerPage.waitForResponse(
          (response) =>
            response.request().method() === 'GET' &&
            decodeURIComponent(new URL(response.url()).pathname) ===
              `/api/v1/glossaryTerms/name/${fqn}`
        );
        await dataConsumerPage.goto(`${GLOSSARY_ROUTE}/${getEncodedFqn(fqn)}`, {
          waitUntil: 'commit',
        });
        expect((await deniedResponse).status()).toBe(403);
        // A refused glossary or term shows the page's empty state, not a permission screen.
        await expect(
          dataConsumerPage.getByText('No data available')
        ).toBeVisible();
        await expect(
          dataConsumerPage.getByTestId('permission-error-placeholder')
        ).toHaveCount(0);
      } finally {
        await consumerAfterAction();
        await cleanup(apiContext);
        await afterAction();
      }
    }
  );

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

  test(
    'Glossary creation with domain selection',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryCreate.browser.test.tsx',
      'GlossaryResourceIT#test_glossaryWithDomain'
    ),
    async ({ browser }) => {
      test.slow(true);

      const { afterAction, apiContext } = await performAdminLogin(browser);
      // Picks a navbar domain, which is saved per user: use a throwaway admin so it can't leak.
      const { page: page1, afterAction: afterActionUser1 } =
        await loginAsIsolatedAdmin(browser);
      const domain = new Domain();
      const glossary = new Glossary();

      try {
        await test.step('Create domain', async () => {
          await domain.create(apiContext);
        });

        await test.step('Navigate to Glossary page', async () => {
          await redirectToHomePage(page1);
          await page1.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });

          await page1.getByTestId('domain-dropdown').click();

          const searchDomain = page1.waitForResponse(
            `/api/v1/search/query?q=*${encodeURIComponent(domain.data.name)}*`
          );
          await page1
            .getByTestId('domain-dropdown-search')
            .fill(domain.data.name);
          await searchDomain;

          // The pick saves on the user and reloads; wait for both before filling the form.
          await switchNavbarDomain(page1, () =>
            page1.getByTestId(`tree-node-"${domain.data.name}"`).click()
          );
        });

        await test.step('Open Add Glossary form', async () => {
          // Asserts the drawer title "Add Glossary" before resolving the form.
          const glossaryForm = await openAddGlossaryForm(page1);

          // The active domain pre-fills the domain field.
          await expect(
            getGlossaryFormOptionField(glossaryForm, 'domains')
          ).toContainText(domain.data.displayName);

          await fillGlossaryForm(page1, glossaryForm, {
            name: glossary.data.name,
            description: glossary.data.description,
          });
        });

        await test.step('Save glossary and verify creation with domain', async () => {
          await saveGlossaryForm(page1);

          await expect(page1).toHaveURL(/\/glossary\//);

          await expect(
            page1.locator('[data-testid="entity-header-name"]')
          ).toContainText(glossary.data.name);

          await expect(
            page1.locator('[data-testid="domain-link"]')
          ).toContainText(domain.data.displayName);
        });
      } finally {
        await afterAction();
        await afterActionUser1();
      }
    }
  );

  test(
    'Create glossary, change language to Dutch, and delete glossary',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryDelete.browser.test.tsx'
    ),
    async ({ browser }) => {
      test.slow(true);

      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary = new Glossary();

      try {
        await test.step('Create Glossary via API', async () => {
          await glossary.create(apiContext);
        });

        await test.step('Navigate to Glossary page', async () => {
          await redirectToHomePage(page);
          await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
          await waitForAllLoadersToDisappear(page);

          await selectActiveGlossary(page, glossary.data.displayName);
          await waitForAllLoadersToDisappear(page);

          await expect(
            page.getByTestId('entity-header-display-name')
          ).toHaveText(glossary.data.displayName);
        });

        await test.step('Change application language to German', async () => {
          await waitForAllLoadersToDisappear(page);

          const languageDropdown = page.getByTestId('language-selector-button');
          await expect(languageDropdown).toContainText('EN');
          await languageDropdown.click();

          const germanOption = page.getByRole('menuitem', {
            name: 'Deutsch - DE',
          });
          await expect(germanOption).toBeVisible();

          // NavBar calls navigate(0) after language change, which triggers a
          // full-page reload followed by a client-side navigation to the
          // selected glossary. Wait for both to settle before proceeding.
          const reloadPromise = page.waitForEvent('domcontentloaded');
          await germanOption.click();
          await reloadPromise;
          await waitForAllLoadersToDisappear(page);

          // After reload the app auto-navigates to the selected glossary.
          // Wait for the entity header to confirm the page has fully settled.
          await expect(
            page.getByTestId('entity-header-display-name')
          ).toHaveText(glossary.data.displayName);
        });

        await test.step('Open delete modal and verify delete confirmation', async () => {
          await page.getByTestId('manage-button').click();
          await page.getByTestId('delete-button').click();

          await page.getByTestId('delete-modal').waitFor();

          await expect(page.getByTestId('modal-header')).toContainText(
            glossary.data.name
          );

          await page.getByTestId('confirm-button').click();
        });

        await test.step('Change language back to English', async () => {
          await waitForAllLoadersToDisappear(page);

          const languageDropdown = page.getByTestId('language-selector-button');
          await expect(languageDropdown).toContainText('DE');
          await languageDropdown.click();

          const englishOption = page.getByRole('menuitem', {
            name: 'English - EN',
          });
          await expect(englishOption).toBeVisible();

          // NavBar calls navigate(0) after language change — hoist the load listener
          // before the click so the full-page reload is properly awaited.
          const reloadPromise = page.waitForEvent('domcontentloaded');
          await englishOption.click();
          await reloadPromise;
          await waitForAllLoadersToDisappear(page);
        });
      } finally {
        await afterAction();
      }
    }
  );

  /**
   * Tests that verify UI handles entities with deleted descriptions gracefully.
   * The issue occurs when:
   * 1. An entity is created with a description
   * 2. The description is later deleted/cleared via API patch
   * 3. The API returns the entity without a description field (due to @JsonInclude(NON_NULL))
   * 4. UI should handle this gracefully instead of crashing
   */
  test(
    'should handle glossary after description is deleted',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryHeaderActions.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary = new Glossary();

      try {
        await glossary.create(apiContext);

        // Delete the description via API PATCH
        await apiContext.patch(
          `/api/v1/glossaries/${glossary.responseData.id}`,
          {
            data: [
              {
                op: 'remove',
                path: '/description',
              },
            ],
            headers: {
              'Content-Type': 'application/json-patch+json',
            },
          }
        );

        // Navigate to the glossary page using displayName
        await visitGlossaryPage(page, glossary.responseData.displayName);

        // Verify the glossary page loads without error
        await expect(
          page.getByTestId('entity-header-display-name')
        ).toBeVisible();

        // Verify no error page is shown
        await expect(
          page.locator('text=Something went wrong')
        ).not.toBeVisible();
        await expect(
          page.locator('text=Cannot read properties of undefined')
        ).not.toBeVisible();
      } finally {
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should handle glossary term after description is deleted',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryHeaderActions.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);

        // Delete the description via API PATCH to simulate the scenario
        await apiContext.patch(
          `/api/v1/glossaryTerms/${glossaryTerm.responseData.id}`,
          {
            data: [
              {
                op: 'remove',
                path: '/description',
              },
            ],
            headers: {
              'Content-Type': 'application/json-patch+json',
            },
          }
        );

        // Navigate to the glossary page using displayName
        await visitGlossaryPage(page, glossary.responseData.displayName);

        // Wait for the table to load
        await page.getByTestId('glossary-terms-table').waitFor();

        // Verify the table renders without crashing
        const table = page.getByTestId('glossary-terms-table');

        await expect(table).toBeVisible();

        // Verify no error page is shown
        await expect(
          page.locator('text=Something went wrong')
        ).not.toBeVisible();
        await expect(
          page.locator('text=Cannot read properties of undefined')
        ).not.toBeVisible();

        // Click on the term to view details
        await page.getByTestId(glossaryTerm.responseData.displayName).click();

        // Verify the term details page loads without error
        await expect(
          page.getByTestId('entity-header-display-name')
        ).toBeVisible();

        // Verify no error on details page
        await expect(
          page.locator('text=Something went wrong')
        ).not.toBeVisible();
      } finally {
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Create glossary with all optional fields (tags, owners, reviewers, domain)',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryCreate.browser.test.tsx',
      'GlossaryResourceIT#test_glossaryWithTagsAndOwner'
    ),
    async ({ browser }) => {
      test.slow(true);

      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const domain = new Domain();
      const glossary = new Glossary();
      const tagFqn = 'PersonalData.Personal';

      glossary.data.tags = [tagFqn];
      glossary.data.owners = [
        { name: user1.getUserDisplayName(), type: 'user' },
      ];
      glossary.data.reviewers = [
        { name: user3.getUserDisplayName(), type: 'user' },
      ];

      try {
        await domain.create(apiContext);

        await redirectToHomePage(page);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });

        await createGlossaryFromForm(page, {
          name: glossary.data.name,
          description: glossary.data.description,
          tags: [tagFqn],
          owners: [user1.getUserDisplayName()],
          reviewers: [user3.getUserDisplayName()],
          domains: [domain.data.displayName],
        });

        await expect(page.locator('[data-testid="domain-link"]')).toContainText(
          domain.data.displayName
        );
        await expect(
          page
            .getByTestId('glossary-right-panel-owner-link')
            .getByTestId(user1.getUserDisplayName())
        ).toBeVisible();
        await expect(
          page.getByTestId('glossary-reviewer').getByTestId('owner-link')
        ).toContainText(user3.getUserDisplayName());
        await expect(page.getByTestId(`tag-${tagFqn}`)).toBeVisible();
      } finally {
        await glossary.delete(apiContext);
        await domain.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Create glossary term via row action (+) button',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermCreate.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary = new Glossary();
      const parentTerm = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await parentTerm.create(apiContext);

        await redirectToHomePage(page);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary.data.displayName);
        await performExpandAll(page);

        const termForm = await openAddChildGlossaryTermForm(
          page,
          parentTerm.responseData.fullyQualifiedName
        );

        const childTermName = `ChildTerm_${uuid()}`;
        await fillGlossaryTermForm(page, termForm, {
          name: childTermName,
          description: 'Child term created via row action',
        });
        await saveGlossaryTermForm(page, 'create');

        await performExpandAll(page);

        await expect(page.getByTestId(childTermName)).toBeVisible();
      } finally {
        await parentTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Create term with synonyms during creation',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryTermCreate.browser.test.tsx',
      'GlossaryTermResourceIT#test_glossaryTermWithMultipleSynonyms'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary = new Glossary();

      let createdTermFqn: string | undefined;

      try {
        await glossary.create(apiContext);

        await redirectToHomePage(page);
        await page.goto(
          `/glossary/${encodeURIComponent(
            glossary.responseData.fullyQualifiedName
          )}`,
          { waitUntil: 'domcontentloaded' }
        );
        await waitForAllLoadersToDisappear(page);

        const termName = `P1TermSyn_${uuid()}`;
        const synonyms = [`Syn_${uuid()}`, `Syn_${uuid()}`];

        const createdResponse = await createGlossaryTermFromForm(page, {
          name: termName,
          description: 'Term created with synonyms',
          synonyms,
        });
        const createdTerm = await createdResponse.json();
        createdTermFqn = createdTerm.fullyQualifiedName;

        const createdSynonyms = (createdTerm.synonyms ?? []).map(
          (s: string | { name?: string; value?: string }) =>
            typeof s === 'string' ? s : s?.name ?? s?.value ?? String(s)
        );

        expect(createdSynonyms).toEqual(expect.arrayContaining(synonyms));
      } finally {
        if (createdTermFqn) {
          await apiContext.delete(
            `/api/v1/glossaryTerms/name/${encodeURIComponent(
              createdTermFqn
            )}?recursive=true&hardDelete=true`
          );
        }
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Create term with references during creation',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryTermCreate.browser.test.tsx',
      'GlossaryTermResourceIT#test_createGlossaryTermWithReferences'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary = new Glossary();

      let createdTermFqn: string | undefined;

      try {
        await glossary.create(apiContext);

        await redirectToHomePage(page);
        await page.goto(
          `/glossary/${encodeURIComponent(
            glossary.responseData.fullyQualifiedName
          )}`,
          { waitUntil: 'domcontentloaded' }
        );
        await waitForAllLoadersToDisappear(page);

        const termName = `P1TermRef_${uuid()}`;
        const references = [
          { name: `Ref_${uuid()}`, endpoint: 'https://example.com/ref-1' },
          { name: `Ref_${uuid()}`, endpoint: 'https://example.com/ref-2' },
        ];

        const createdResponse = await createGlossaryTermFromForm(page, {
          name: termName,
          description: 'Term created with references',
          references,
        });
        const createdTerm = await createdResponse.json();
        createdTermFqn = createdTerm.fullyQualifiedName;

        const verifyRes = await apiContext.get(
          `/api/v1/glossaryTerms/${createdTerm.id}`
        );
        const updatedTerm = await verifyRes.json();

        for (const reference of references) {
          expect(updatedTerm.references ?? []).toEqual(
            expect.arrayContaining([expect.objectContaining(reference)])
          );
        }
      } finally {
        if (createdTermFqn) {
          await apiContext.delete(
            `/api/v1/glossaryTerms/name/${encodeURIComponent(
              createdTermFqn
            )}?recursive=true&hardDelete=true`
          );
        }
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Create term with related terms, tags and owners during creation',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryTermCreate.browser.test.tsx',
      'GlossaryTermResourceIT#test_glossaryTermWithMultipleRelatedTerms'
    ),
    async ({ browser }) => {
      test.slow(true);

      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary = new Glossary();
      const glossaryId = uuid();
      glossary.data.name = `PW_GLOSSARY_P1_${glossaryId}`;
      glossary.data.displayName = glossary.data.name;

      const relatedTerm = EntityDataClass.glossaryTerm1;
      const ownerDisplayName = user1.getUserDisplayName();
      const tagFqn = 'PersonalData.Personal';

      let createdTermFqn: string | undefined;

      try {
        const glossaryCreateRes = await apiContext.post('/api/v1/glossaries', {
          data: {
            name: glossary.data.name,
            displayName: glossary.data.displayName,
            description: glossary.data.description,
            reviewers: [{ id: user3.responseData.id, type: 'user' }],
          },
        });
        glossary.responseData = await glossaryCreateRes.json();

        await redirectToHomePage(page);
        await page.goto(
          `/glossary/${encodeURIComponent(
            glossary.responseData.fullyQualifiedName
          )}`,
          { waitUntil: 'domcontentloaded' }
        );
        await waitForAllLoadersToDisappear(page);

        const termName = `P1Term_${uuid()}`;
        const createdResponse = await createGlossaryTermFromForm(page, {
          name: termName,
          description: 'Term created with multiple optional fields',
          tags: [tagFqn],
          relatedTerms: [
            {
              name: relatedTerm.responseData.name,
              displayName: relatedTerm.responseData.displayName,
              fullyQualifiedName: relatedTerm.responseData.fullyQualifiedName,
            },
          ],
          owners: [ownerDisplayName],
        });
        const createdTerm = await createdResponse.json();
        createdTermFqn = createdTerm.fullyQualifiedName;
        await waitForAllLoadersToDisappear(page);
        expect(
          (createdTerm.tags ?? []).map((t: { tagFQN: string }) => t.tagFQN)
        ).toContain(tagFqn);
        expect(
          (createdTerm.relatedTerms ?? []).map(
            (t: {
              relationType: string;
              term: { fullyQualifiedName: string };
            }) => t.term?.fullyQualifiedName
          )
        ).toContain(relatedTerm.responseData.fullyQualifiedName);
        expect(
          (createdTerm.owners ?? []).some(
            (o: { displayName?: string; name?: string }) =>
              o.displayName === ownerDisplayName || o.name === ownerDisplayName
          )
        ).toBe(true);

        expect(
          (createdTerm.reviewers ?? []).some(
            (r: { id?: string; displayName?: string; name?: string }) =>
              r.id === user3.responseData.id ||
              r.displayName === user3.getUserDisplayName() ||
              r.name === user3.getUserName()
          )
        ).toBe(true);
      } finally {
        if (createdTermFqn) {
          await apiContext.delete(
            `/api/v1/glossaryTerms/name/${encodeURIComponent(
              createdTermFqn
            )}?recursive=true&hardDelete=true`
          );
        }
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Update glossary term display name via edit modal',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermsTable.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);

        await redirectToHomePage(page);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary.data.displayName);
        await performExpandAll(page);

        const updatedDisplayName = `${glossaryTerm.data.displayName}-updated`;
        await editGlossaryTermFromForm(
          page,
          glossaryTerm.responseData.fullyQualifiedName,
          { displayName: updatedDisplayName }
        );

        const verifyRes = await apiContext.get(
          `/api/v1/glossaryTerms/${glossaryTerm.responseData.id}`
        );
        const updatedTerm = await verifyRes.json();

        expect(updatedTerm.displayName).toBe(updatedDisplayName);
      } finally {
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // G-U02: Update glossary display name via rename modal
  test(
    'Update glossary display name via rename modal',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryHeaderActions.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary = new Glossary();

      try {
        await glossary.create(apiContext);

        await redirectToHomePage(page);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary.data.displayName);

        await page.getByTestId('manage-button').click();
        const renameItem = page
          .getByRole('menuitem')
          .filter({ has: page.getByTestId('rename-button') });
        await expect(renameItem).toBeVisible();
        await renameItem.click();

        const renameModal = page.getByRole('dialog');
        await expect(renameModal.locator('#name')).toBeVisible();

        const newName = `${glossary.data.name}-renamed`;
        await renameModal.locator('#name').fill(newName);

        const updateNameResponse = page.waitForResponse(
          (response) =>
            response.request().method() === 'PATCH' &&
            new URL(response.url()).pathname ===
              `/api/v1/glossaries/${glossary.responseData.id}`
        );
        await renameModal.getByTestId('save-button').click();
        glossary.responseData = await okJson(
          await updateNameResponse,
          'Rename glossary'
        );

        expect(glossary.responseData.name).toBe(newName);

        await waitForAllLoadersToDisappear(page);

        // Verify the name was updated in the header
        await expect(
          page.locator('[data-testid="entity-header-name"]')
        ).toHaveText(newName);
      } finally {
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // G-D04: Cancel glossary delete operation
  test(
    'Cancel glossary delete operation',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryHeaderActions.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary = new Glossary();

      try {
        await glossary.create(apiContext);

        await redirectToHomePage(page);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary.data.displayName);

        // Open delete modal
        await page.click('[data-testid="manage-button"]');
        await page.click('[data-testid="delete-button"]');

        // Verify delete modal is visible
        await expect(page.getByTestId('delete-modal')).toBeVisible();
        await expect(
          page.locator('[data-testid="modal-header"]')
        ).toContainText(glossary.data.name);

        // Click cancel/discard button
        await page.click('[data-testid="cancel-button"]');

        // Verify modal is closed
        await expect(page.getByTestId('delete-modal')).not.toBeVisible();

        // Verify glossary still exists
        await expect(
          page.locator('[data-testid="entity-header-name"]')
        ).toBeVisible();
      } finally {
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // T-D04: Cancel term delete operation
  test(
    'Cancel glossary term delete operation',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryHeaderActions.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);

        await redirectToHomePage(page);
        await page.goto(GLOSSARY_ROUTE, { waitUntil: 'commit' });
        await selectActiveGlossary(page, glossary.data.displayName);
        await selectActiveGlossaryTerm(page, glossaryTerm.data.displayName);

        // Open delete modal
        await page.click('[data-testid="manage-button"]');
        await page.click('[data-testid="delete-button"]');

        // Verify delete modal is visible
        await expect(page.getByTestId('delete-modal')).toBeVisible();
        await expect(
          page.locator('[data-testid="modal-header"]')
        ).toContainText(glossaryTerm.data.name);

        // Click cancel/discard button
        await page.click('[data-testid="cancel-button"]');

        // Verify modal is closed
        await expect(page.getByTestId('delete-modal')).not.toBeVisible();

        // Verify term still exists by checking header
        await expect(
          page.locator('[data-testid="entity-header-name"]')
        ).toBeVisible();
      } finally {
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'Expanding a matching parent term in search results renders child term once without crashing',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermsTable.browser.test.tsx'
    ),
    async ({ browser }) => {
      const { page, afterAction, apiContext } = await performAdminLogin(
        browser,
        {
          navigate: true,
        }
      );
      const runId = uuid();
      const glossary = new Glossary(`PWGlossary37909_${runId}`);
      const parentTerm = new GlossaryTerm(
        glossary,
        undefined,
        `AcmeParent_${runId}`
      );
      parentTerm.data.displayName = 'Acme Platform';

      let childTerm: GlossaryTerm | undefined;
      let siblingTerm: GlossaryTerm | undefined;

      try {
        await glossary.create(apiContext);
        await parentTerm.create(apiContext);

        childTerm = new GlossaryTerm(
          glossary,
          parentTerm.responseData.fullyQualifiedName,
          `AcmeChild_${runId}`
        );
        childTerm.data.displayName = 'ACME:Platform data';
        await childTerm.create(apiContext);

        siblingTerm = new GlossaryTerm(
          glossary,
          parentTerm.responseData.fullyQualifiedName,
          `PlatformMetrics_${runId}`
        );
        siblingTerm.data.displayName = 'Platform Metrics';
        await siblingTerm.create(apiContext);

        const parentFqn = parentTerm.responseData.fullyQualifiedName;
        const childFqn = childTerm.responseData.fullyQualifiedName;
        const siblingFqn = siblingTerm.responseData.fullyQualifiedName;

        await test.step('Open glossary Terms tab and search for acme', async () => {
          const initialTermsPromise = page.waitForResponse(
            (response) =>
              response.request().method() === 'GET' &&
              new URL(response.url()).pathname === '/api/v1/glossaryTerms' &&
              new URL(response.url()).searchParams.get('directChildrenOf') ===
                glossary.responseData.fullyQualifiedName
          );
          await page.goto(
            `/glossary/${encodeURIComponent(
              glossary.responseData.fullyQualifiedName
            )}`,
            { waitUntil: 'domcontentloaded' }
          );
          const initialTermsRes = await initialTermsPromise;

          expect(initialTermsRes.status()).toBe(200);

          await waitForAllLoadersToDisappear(page);

          const searchInput = page.getByTestId('search-glossary-terms-input');

          await expect(searchInput).toBeVisible();

          const searchResponsePromise = page.waitForResponse(
            (response) =>
              response.request().method() === 'GET' &&
              new URL(response.url()).pathname ===
                '/api/v1/glossaryTerms/search' &&
              new URL(response.url()).searchParams.get('q') === 'acme'
          );
          await searchInput.fill('acme');
          const searchResponse = await searchResponsePromise;

          expect(searchResponse.status()).toBe(200);

          await waitForAllLoadersToDisappear(page);
        });

        const parentRow = page.locator(
          `[data-row-key=${JSON.stringify(parentFqn)}]`
        );
        const childRow = page.locator(
          `[data-row-key=${JSON.stringify(childFqn)}]`
        );
        const siblingRow = page.locator(
          `[data-row-key=${JSON.stringify(siblingFqn)}]`
        );

        // react-aria overwrites data-level with its own (flat) collection level,
        // so nesting is asserted through row order: an expanded parent's
        // children are rendered directly after it.
        const getRowKeys = () =>
          page
            .locator('[role="row"][data-row-key]')
            .evaluateAll((rows) =>
              rows.map((row) => row.getAttribute('data-row-key'))
            );

        await test.step('Verify both matching rows are listed once before expansion', async () => {
          await expect(parentRow).toHaveCount(1);
          await expect(childRow).toHaveCount(1);
          await expect(siblingRow).toHaveCount(0);
        });

        await test.step('Expand parent term and verify child term renders once under it', async () => {
          const childrenResponsePromise = page.waitForResponse(
            (response) =>
              response.request().method() === 'GET' &&
              new URL(response.url()).pathname === '/api/v1/glossaryTerms' &&
              new URL(response.url()).searchParams.get('directChildrenOf') ===
                parentFqn
          );
          await parentRow.getByTestId('expand-icon').click();
          const childrenResponse = await childrenResponsePromise;

          expect(childrenResponse.status()).toBe(200);

          await expect(siblingRow).toHaveCount(1);
          await expect(childRow).toHaveCount(1);
          await expect
            .poll(async () => {
              const keys = await getRowKeys();
              const parentIndex = keys.indexOf(parentFqn);

              return keys.slice(parentIndex + 1, parentIndex + 3).sort();
            })
            .toEqual([childFqn, siblingFqn].sort());
        });

        await test.step('Collapse parent term and verify child term returns to the root list', async () => {
          await parentRow.getByTestId('expand-icon').click();

          await expect(siblingRow).toHaveCount(0);
          await expect(childRow).toHaveCount(1);
          await expect
            .poll(async () => {
              const keys = await getRowKeys();

              return keys[keys.indexOf(parentFqn) + 1];
            })
            .not.toBe(childFqn);
        });
      } finally {
        try {
          await Promise.allSettled([
            ...(siblingTerm ? [siblingTerm.delete(apiContext)] : []),
            ...(childTerm ? [childTerm.delete(apiContext)] : []),
          ]);
          await Promise.allSettled([parentTerm.delete(apiContext)]);
          await Promise.allSettled([glossary.delete(apiContext)]);
        } finally {
          await afterAction();
        }
      }
    }
  );

  test.afterAll(async ({ browser }) => {
    const { afterAction, apiContext } = await performAdminLogin(browser);
    await user1.delete(apiContext);
    await user2.delete(apiContext);
    await user3.delete(apiContext);
    await team.delete(apiContext);
    await user4.delete(apiContext);
    await adminUser.delete(apiContext);
    await afterAction();
  });
});
