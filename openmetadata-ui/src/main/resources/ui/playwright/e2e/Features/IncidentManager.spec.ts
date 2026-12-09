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
import {
  expect,
  type Browser,
  type Locator,
  type Page,
} from '@playwright/test';
import { get } from 'lodash';
import { ACTION_TIMEOUT } from '../../constant/common';
import { PLAYWRIGHT_INGESTION_TAG_OBJ } from '../../constant/config';
import { migratedTo } from '../../constant/migration';
import { SidebarItem } from '../../constant/sidebar';
import { TableClass } from '../../support/entity/TableClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { resetTokenFromBotPage } from '../../utils/bot';
import { getApiContext, redirectToHomePage } from '../../utils/common';
import { waitForIncidentToBeIndexed } from '../../utils/dataQuality';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import {
  acknowledgeTask,
  addAssigneeFromPopoverWidget,
  assignIncident,
  seedFailedIncidents,
  triggerTestSuitePipelineAndWaitForSuccess,
  verifyIncidentStatus,
  visitProfilerTab,
} from '../../utils/incidentManager';

import { sidebarClick } from '../../utils/sidebar';
import { waitForTaskResolveResponse } from '../../utils/task';
import { verifyTestCaseLastRunBanner } from '../../utils/testCases';
import { clickAndWaitFor } from '../../utils/waitHelpers';
import { test } from '../fixtures/pages';
import {
  disableAiAppMode,
  enableAiAppMode,
  stubUserPreferencesAppMode,
} from '../Utils/appMode';

let user1: UserClass;
let user2: UserClass;
let user3: UserClass;
let users: UserClass[] = [];
let table1: TableClass;

const performIncidentAdminLogin = async (browser: Browser) => {
  try {
    const context = await browser.newContext({
      storageState: 'playwright/.auth/admin.json',
    });
    const page = await context.newPage();
    await redirectToHomePage(page);
    const { apiContext } = await getApiContext(page);
    const afterAction = async () => {
      await apiContext.dispose();
      await page.close();
      await context.close();
    };

    return { page, apiContext, afterAction };
  } catch {
    return performAdminLogin(browser, { navigate: true });
  }
};

const openIncidentTaskTab = async (page: Page, waitForTaskPanel = false) => {
  const incidentTab = page.getByRole('tab', { name: /Incident/i });
  const taskListResponse = page
    .waitForResponse(
      (response) =>
        response.request().method() === 'GET' &&
        response.url().includes('/api/v1/tasks') &&
        response.url().includes('aboutEntity='),
      {
        timeout: 10_000,
      }
    )
    .catch(() => null);

  await expect(incidentTab).toBeVisible();
  await incidentTab.click();
  await waitForAllLoadersToDisappear(page);
  await expect(page.getByTestId('issue-tab-container')).toBeVisible();
  await taskListResponse;

  if (waitForTaskPanel) {
    await expect(page.getByTestId('task-cta-buttons')).toBeVisible({
      timeout: ACTION_TIMEOUT,
    });
  }
};

const waitForIncidentTask = async (page: Page, testCaseFqn?: string) => {
  const { apiContext, afterAction } = await getApiContext(page);

  try {
    await expect
      .poll(
        async () => {
          const response = await apiContext.get('/api/v1/tasks', {
            params: {
              category: 'Incident',
              // The test case's own task: the list is oldest first, so a
              // database with more than 100 incidents never shows a new one.
              ...(testCaseFqn ? { aboutEntity: testCaseFqn } : {}),
              limit: 100,
              fields: 'about,payload,assignees',
            },
          });

          if (!response.ok()) {
            throw new Error(
              `HTTP ${response.status()} querying ${response.url()}`
            );
          }

          const body = await response.json();

          return (body.data ?? []).some(
            (task: {
              about?: { fullyQualifiedName?: string };
              payload?: {
                testCaseResult?: { fullyQualifiedName?: string };
                testCaseReference?: { fullyQualifiedName?: string };
              };
            }) =>
              task.about?.fullyQualifiedName === testCaseFqn ||
              task.payload?.testCaseResult?.fullyQualifiedName ===
                testCaseFqn ||
              task.payload?.testCaseReference?.fullyQualifiedName ===
                testCaseFqn
          );
        },
        {
          message: `Wait for incident task for ${testCaseFqn}`,
          timeout: 60_000,
          intervals: [1_000, 2_000, 5_000],
        }
      )
      .toBe(true);
  } finally {
    await afterAction();
  }
};

const isVisible = async (locator: Locator) =>
  locator.isVisible().catch(() => false);

const expectIncidentTableRowsToContain = async (page: Page, text: string) => {
  const rows = page.locator(
    '[data-testid="test-case-incident-manager-table"] tbody tr'
  );
  const allRows = await rows.all();

  expect(allRows.length).toBeGreaterThan(0);

  for (const row of allRows) {
    await expect(row).toContainText(text);
  }
};

const openIncidentReassignModal = async (page: Page, testCaseName?: string) => {
  const visibleReassignButton = page.getByRole('button', {
    name: /^Re-?assign$/,
  });
  const primaryActionButton = page.locator(
    '[data-testid="incident-task-action-primary"]:visible, [data-testid="workflow-task-action-primary"]:visible'
  );
  const actionTrigger = page.locator(
    '[data-testid="incident-task-action-trigger"]:visible, [data-testid="workflow-task-action-trigger"]:visible'
  );
  const editAssigneesButton = page.locator(
    '[data-testid="edit-assignees"]:visible'
  );
  const reassignModal = page
    .locator('[role="dialog"]:visible')
    .filter({ hasText: /Re-?assign Task/i });
  const reassignMenuItem = page
    .locator('.task-action-dropdown:visible')
    .getByRole('menuitem', { name: /^Reassign$/ });
  const incidentListRowAction = testCaseName
    ? page
        .locator('[data-testid="test-case-incident-manager-table"] tbody tr')
        .filter({ hasText: testCaseName })
        .locator('button')
        .last()
    : null;
  const getPrimaryActionText = async () =>
    (await primaryActionButton.textContent())?.trim() ?? '';

  if (await isVisible(visibleReassignButton)) {
    await visibleReassignButton.click();
    await expect(reassignModal).toBeVisible({ timeout: 10_000 });

    return reassignModal;
  }

  try {
    await expect
      .poll(getPrimaryActionText, {
        timeout: 15_000,
      })
      .toContain('Reassign');

    await primaryActionButton.click();

    await expect(reassignModal).toBeVisible({ timeout: 10_000 });

    return reassignModal;
  } catch {
    // Fall back to explicit menu selection if the incident status has not
    // switched the primary action to Reassign yet.
  }

  if (await isVisible(editAssigneesButton)) {
    await editAssigneesButton.click();
    await expect(reassignModal).toBeVisible({ timeout: 10_000 });

    return reassignModal;
  }

  if (incidentListRowAction && (await isVisible(incidentListRowAction))) {
    await incidentListRowAction.click();
    await expect(reassignModal).toBeVisible({ timeout: 10_000 });

    return reassignModal;
  }

  await expect(actionTrigger).toBeVisible();
  await actionTrigger.scrollIntoViewIfNeeded();
  await actionTrigger.click();
  await expect(reassignMenuItem).toBeVisible();
  await reassignMenuItem.click();

  try {
    await expect(reassignModal).toBeVisible({ timeout: 3_000 });
  } catch {
    await expect
      .poll(getPrimaryActionText, {
        timeout: 3_000,
      })
      .toContain('Reassign');
    await primaryActionButton.click();
    await expect(reassignModal).toBeVisible({ timeout: 10_000 });
  }

  return reassignModal;
};

const reassignIncidentTask = async (
  page: Page,
  assignee: {
    name: string;
    displayName: string;
  },
  testCaseName?: string
) => {
  const reassignModal = await openIncidentReassignModal(page, testCaseName);
  const assigneeSelect = reassignModal.getByTestId('select-assignee');
  const assigneeInput = assigneeSelect.getByRole('combobox');
  const assigneeOption = page.getByTestId(assignee.name.toLowerCase());

  // Single-select core Autocomplete hides its input while an item is selected.
  const selectedAssignee = assigneeSelect.getByTestId(
    'autocomplete-selected-item'
  );
  if (await selectedAssignee.isVisible()) {
    await selectedAssignee.getByRole('button').click();
  }

  await expect(assigneeInput).toBeVisible();
  await assigneeInput.click();
  await assigneeInput.fill(assignee.displayName);
  await expect(assigneeOption).toBeVisible({ timeout: ACTION_TIMEOUT });

  await assigneeOption.click();
  // The open combobox popover aria-hides the rest of the dialog, Save included.
  await reassignModal.getByTestId('dialog-title').click();
  await expect(assigneeOption).toBeHidden();

  const updateAssignee = waitForTaskResolveResponse(page);

  await reassignModal.getByRole('button', { name: 'Save' }).click();

  await updateAssignee;
  await waitForAllLoadersToDisappear(page);

  try {
    await expect(reassignModal).not.toBeVisible({ timeout: 10_000 });

    return;
  } catch {
    // Fall through and close the modal explicitly only if it remains open.
  }

  const cancelButton = reassignModal.getByRole('button', { name: 'Cancel' });

  if (await isVisible(cancelButton)) {
    await cancelButton.click();
  }
  await expect(reassignModal).not.toBeVisible();
};

const openIncidentResolveDialog = async (
  page: Page,
  allowProgressTransition = true
) => {
  const primaryActionButton = page.locator(
    '[data-testid="incident-task-action-primary"]:visible, [data-testid="workflow-task-action-primary"]:visible'
  );
  const actionTrigger = page.locator(
    '[data-testid="incident-task-action-trigger"]:visible, [data-testid="workflow-task-action-trigger"]:visible'
  );
  // Menu popovers are role=dialog too; data-trigger tells them from modals.
  const resolveModal = page.locator(
    '[role="dialog"]:not([data-trigger]):visible'
  );
  // The comment is a rich text editor (contenteditable), which is a textbox too.
  const modalTextboxes = resolveModal.getByRole('textbox');

  if (await isVisible(resolveModal)) {
    return resolveModal;
  }

  const primaryActionText =
    (await primaryActionButton.textContent())?.trim() ?? '';
  const canAdvanceWorkflowFromPrimaryAction =
    allowProgressTransition &&
    /move to pending|start progress/i.test(primaryActionText);

  if (primaryActionText.includes('Resolve')) {
    await primaryActionButton.click();
  } else if (canAdvanceWorkflowFromPrimaryAction) {
    const advanceIncident = page.waitForResponse(
      (response) =>
        response.request().method() === 'POST' &&
        response.url().includes('/api/v1/tasks/') &&
        response.url().includes('/resolve')
    );

    await primaryActionButton.click();
    const response = await advanceIncident;
    expect(response.ok()).toBeTruthy();

    await waitForAllLoadersToDisappear(page);

    return openIncidentResolveDialog(page, false);
  } else {
    await expect(actionTrigger).toBeVisible();
    await actionTrigger.scrollIntoViewIfNeeded();
    await actionTrigger.click();

    const resolveMenuItem = page
      .locator(
        '[data-testid="task-action-menu-item-resolve"]:visible, [data-testid="workflow-transition-menu-item-resolve"]:visible'
      )
      .last();
    const startProgressMenuItem = page
      .locator(
        '[data-testid="task-action-menu-item-startProgress"]:visible, [data-testid="workflow-transition-menu-item-startProgress"]:visible'
      )
      .last();
    const workflowMenuItem = page
      .locator(
        '[data-testid="task-action-menu-item-resolve"]:visible, [data-testid="workflow-transition-menu-item-resolve"]:visible, [data-testid="task-action-menu-item-startProgress"]:visible, [data-testid="workflow-transition-menu-item-startProgress"]:visible'
      )
      .first();

    await expect(workflowMenuItem).toBeVisible({ timeout: 5_000 });

    if (await resolveMenuItem.isVisible().catch(() => false)) {
      await resolveMenuItem.click();
    } else if (
      allowProgressTransition &&
      (await startProgressMenuItem.isVisible().catch(() => false))
    ) {
      await startProgressMenuItem.click();

      if (await resolveModal.isVisible().catch(() => false)) {
        const advanceIncident = page.waitForResponse(
          (response) =>
            response.request().method() === 'POST' &&
            response.url().includes('/api/v1/tasks/') &&
            response.url().includes('/resolve')
        );

        await resolveModal.getByRole('button', { name: /ok|save/i }).click();
        await advanceIncident;
      } else {
        await expect
          .poll(async () => (await primaryActionButton.textContent())?.trim(), {
            timeout: 10_000,
          })
          .toContain('Resolve');
      }

      await waitForAllLoadersToDisappear(page);

      return openIncidentResolveDialog(page, false);
    } else {
      await expect(resolveMenuItem).toBeVisible();
      await resolveMenuItem.click();
    }
    // The resolve menu item opens the modal itself; it renders asynchronously, so wait for it
    // below. Clicking the primary action while it mounts lands behind its mask and never resolves.
  }

  await expect(resolveModal).toBeVisible({
    timeout: 10_000,
  });
  await expect(modalTextboxes).not.toHaveCount(0, {
    timeout: 10_000,
  });

  return resolveModal;
};

test.describe.configure({ mode: 'serial' });

/**
 * Incident Manager — End-to-End Coverage
 * @description Validates the full lifecycle of Data Quality incidents: acknowledge, assign/reassign, mentions/notifications,
 * resolve, and interactions with pipeline reruns. Also verifies filters in the Incident Manager page and incident counts in lineage.
 *
 * Preconditions
 * - Admin-authenticated session and bot setup.
 * - Three users created and three test cases on a table; TestSuite pipeline deployed and executed to create failures.
 *
 * Coverage
 * - Lifecycle: Claim table ownership, acknowledge failure, assign & reassign incident, add mention, resolve.
 * - Reruns: Trigger pipeline rerun and verify incident states across Data Quality and Incident tabs.
 * - Filters: Assignee, status, test case, time-range filters.
 * - Lineage: Incident counts displayed on lineage node flyout.
 *
 * API Interactions
 * - POST `/api/v1/services/ingestionPipelines/deploy/:id` deploys TestSuite pipeline.
 * - Various `GET/POST` under `/api/v1/dataQuality/testCases/*` for incident state and assignment.
 * - Search endpoints for user and test case selectors.
 */
test.describe('Incident Manager', PLAYWRIGHT_INGESTION_TAG_OBJ, () => {
  test.beforeAll(async ({ browser }) => {
    // Setup provisions test cases and waits for a TestSuite pipeline run before the first
    // incident workflow assertion can start, so the default slow timeout is not sufficient.
    test.setTimeout(7 * 60 * 1000);

    const { afterAction, apiContext, page } = await performIncidentAdminLogin(
      browser
    );

    user1 = new UserClass();
    user2 = new UserClass();
    user3 = new UserClass();
    users = [user1, user2, user3];
    table1 = new TableClass();

    if (!process.env.PLAYWRIGHT_IS_OSS) {
      // Todo: Remove this patch once the issue is fixed #19140
      await resetTokenFromBotPage(page, 'testsuite-bot');
    }

    for (const user of users) {
      await user.create(apiContext);
    }

    for (let i = 0; i < 3; i++) {
      await table1.createTestCase(apiContext, {
        parameterValues: [
          { name: 'minColValue', value: 12 },
          { name: 'maxColValue', value: 24 },
        ],
        testDefinition: 'tableColumnCountToBeBetween',
      });
    }

    const pipeline = await table1.createTestSuitePipeline(apiContext);

    const deployResponse = await apiContext.post(
      `/api/v1/services/ingestionPipelines/deploy/${pipeline.id}`
    );
    expect(deployResponse.ok(), await deployResponse.text()).toBe(true);

    await triggerTestSuitePipelineAndWaitForSuccess({
      page,
      pipeline,
      apiContext,
    });

    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    for (const entity of [...users, table1].filter(Boolean)) {
      await entity.delete(apiContext);
    }
    await afterAction();
  });

  test.beforeEach(async ({ page }) => {
    await disableAiAppMode(page);
    await stubUserPreferencesAppMode(page, 'classic');
    await redirectToHomePage(page);
  });

  /**
   * Complete incident lifecycle with table owner
   * @description Claims table ownership, acknowledges a failed test case, assigns and reassigns the incident,
   * validates notifications for mentions, and resolves the incident.
   */
  test('Complete Incident lifecycle with table owner', async ({
    page: adminPage,
    ownerPage,
    browser,
  }) => {
    test.slow();
    const testCase = table1.testCasesResponseData[0];
    const testCaseName = testCase?.['name'];
    const testCaseFqn = testCase?.['fullyQualifiedName'];
    let actorPage = ownerPage;
    const assignee = {
      name: user1.data.email.split('@')[0],
      displayName: user1.getUserDisplayName(),
    };

    /**
     * Step: Claim ownership of table
     * @description Admin assigns logged-in user as table owner to enable incident actions.
     */
    await test.step('Claim ownership of table', async () => {
      const loggedInUserRequest = actorPage.waitForResponse(
        `/api/v1/users/loggedInUser*`
      );
      await redirectToHomePage(actorPage);
      const loggedInUserResponse = await loggedInUserRequest;
      const loggedInUser = await loggedInUserResponse.json();
      const { apiContext, afterAction } = await getApiContext(adminPage);

      try {
        await table1.setOwner(apiContext, {
          id: loggedInUser.id,
          type: 'user',
        });

        await expect
          .poll(
            async () => {
              const tableResponse = await apiContext.get(
                `/api/v1/tables/name/${encodeURIComponent(
                  table1.entityResponseData.fullyQualifiedName ?? ''
                )}?fields=owners`
              );
              const table = await tableResponse.json();

              return (
                table.owners?.some(
                  (owner: { id: string }) => owner.id === loggedInUser.id
                ) ?? false
              );
            },
            {
              timeout: 30_000,
              intervals: [1_000, 2_000, 5_000],
            }
          )
          .toBe(true);
      } finally {
        await afterAction();
      }

      await table1.visitEntityPage(adminPage);
      await waitForAllLoadersToDisappear(adminPage);
    });

    /**
     * Step: Acknowledge failure
     * @description Acknowledge the failed test case to transition incident state.
     */
    await test.step("Acknowledge table test case's failure", async () => {
      await acknowledgeTask({
        page: actorPage,
        testCase: testCaseName,
        table: table1,
      });
    });

    /**
     * Step: Assign incident
     * @description Assigns incident to a specific user and confirms state update.
     */
    await test.step('Assign incident to user', async () => {
      await waitForIncidentTask(actorPage, testCaseFqn);
      await assignIncident({
        page: actorPage,
        testCaseName,
        user: assignee,
        direct: true,
      });
    });

    /**
     * Step: Reassign incident
     * @description Reassigns the incident to another user via header actions.
     */
    await test.step('Re-assign incident to user', async () => {
      const assignee1 = {
        name: user2.data.email.split('@')[0],
        displayName: user2.getUserDisplayName(),
      };
      const testCasePageUrl = `/test-case/${encodeURIComponent(
        testCase.fullyQualifiedName
      )}/test-case-results`;
      actorPage = await browser.newPage();
      await user1.signIn(actorPage);
      const testCaseResponse = actorPage.waitForResponse(
        '/api/v1/dataQuality/testCases/name/*?fields=*'
      );
      await actorPage.goto(testCasePageUrl, { waitUntil: 'domcontentloaded' });

      await testCaseResponse;
      await waitForIncidentTask(actorPage, testCaseFqn);
      await verifyTestCaseLastRunBanner(actorPage, 'failed');
      await expect(actorPage.getByTestId('entity-page-header')).toBeVisible();
      await openIncidentTaskTab(actorPage, true);
      await reassignIncidentTask(actorPage, assignee1);
      await expect(
        actorPage.getByTestId('incident-manager-task-header-container')
      ).toContainText(assignee1.displayName);
    });

    /**
     * Step: Mentions
     * @description Adds a mention in entity feed and verifies the mention reaches the incident manager.
     * Notification drawer and Mentions tab UI are covered in dedicated activity feed tests.
     */
    await test.step('Verify that incident mentions are created for the incident manager', async () => {
      const testcaseName = testCaseName;
      const { apiContext: actorApiContext, afterAction: afterActorApiAction } =
        await getApiContext(actorPage);

      try {
        await actorApiContext.post('/api/v1/conversations', {
          data: {
            message: 'Can you resolve this thread for me? <#E::user::admin>',
            about: `<#E::testCase::${get(testCase, 'fullyQualifiedName')}>`,
          },
        });
      } finally {
        await afterActorApiAction();
      }

      await waitForAllLoadersToDisappear(adminPage);
      await adminPage.getByRole('button', { name: 'Notifications' }).click();
      await expect(adminPage.locator('.notification-box')).toBeVisible();

      const mentionResponse = adminPage.waitForResponse(
        (response) =>
          response.url().includes('/api/v1/conversations') &&
          response.url().includes('filterType=MENTIONS') &&
          response.request().method() === 'GET'
      );
      await adminPage
        .locator('.notification-box')
        .getByRole('tab', { name: /Mentions/ })
        .click();
      const mention = await mentionResponse;
      expect(mention.status()).toBe(200);

      await waitForAllLoadersToDisappear(adminPage);

      const { apiContext: adminApiContext, afterAction: afterAdminApiAction } =
        await getApiContext(adminPage);

      try {
        const loggedInUserResponse = await adminApiContext.get(
          '/api/v1/users/loggedInUser'
        );
        const loggedInUser = await loggedInUserResponse.json();

        await expect
          .poll(
            async () => {
              const mentionsResponse = await adminApiContext.get(
                '/api/v1/conversations',
                {
                  params: {
                    userId: loggedInUser.id,
                    filterType: 'MENTIONS',
                  },
                }
              );
              const mentions = await mentionsResponse.json();

              return JSON.stringify(mentions.data ?? []);
            },
            {
              timeout: 60_000,
              intervals: [5_000],
            }
          )
          .toContain(testcaseName);

        await expect(adminPage.getByLabel('Mentions')).toContainText(
          `mentioned you on the testCase ${testcaseName}`
        );
      } finally {
        await afterAdminApiAction();
      }
    });

    /**
     * Step: Reassign from header
     * @description Uses popover assign widget to change assignee from the test case header.
     */
    await test.step("Re-assign incident from test case page's header", async () => {
      const assignee2 = {
        name: user3.data.email.split('@')[0],
        displayName: user3.getUserDisplayName(),
      };
      const testCasePageUrl = `/test-case/${encodeURIComponent(
        testCase.fullyQualifiedName
      )}/test-case-results`;
      actorPage = ownerPage;
      await redirectToHomePage(actorPage);
      const testCaseResponse = actorPage.waitForResponse(
        '/api/v1/dataQuality/testCases/name/*?fields=*'
      );
      await actorPage.goto(testCasePageUrl, { waitUntil: 'domcontentloaded' });

      await testCaseResponse;
      await verifyTestCaseLastRunBanner(actorPage, 'failed');
      await expect(actorPage.getByTestId('entity-page-header')).toBeVisible();
      await openIncidentTaskTab(actorPage, true);
      await addAssigneeFromPopoverWidget({
        page: actorPage,
        user: assignee2,
      });
    });

    /**
     * Step: Resolve incident
     * @description Marks incident as resolved with reason and comment.
     */
    await test.step('Resolve incident', async () => {
      const currentUrl = actorPage.url();
      actorPage = await browser.newPage();
      await user3.signIn(actorPage);
      const testCaseResponse = actorPage.waitForResponse(
        '/api/v1/dataQuality/testCases/name/*?fields=*'
      );
      await actorPage.goto(currentUrl, { waitUntil: 'domcontentloaded' });

      await testCaseResponse;
      await expect(actorPage.getByTestId('entity-page-header')).toBeVisible();
      await openIncidentTaskTab(actorPage, true);
      const resolveModal = await openIncidentResolveDialog(actorPage);
      // Root Cause is a select or, on the schema form, a plain textarea; the
      // comment is a rich text editor labelled Comment or Resolution.
      const rootCauseTextarea = resolveModal.locator('textarea');
      const resolveComment = resolveModal.getByRole('textbox', {
        name: /^(Comment|Resolution)$/,
      });
      const resolveReasonSelect = resolveModal.getByRole('button', {
        name: /Root Cause/i,
      });

      if (await resolveReasonSelect.isVisible().catch(() => false)) {
        await resolveReasonSelect.click();
        await actorPage.getByRole('option', { name: 'MissingData' }).click();
      } else if ((await rootCauseTextarea.count()) > 0) {
        await rootCauseTextarea.fill('Missing Data');
      }
      await resolveComment.fill('test');

      const updateIncident = waitForTaskResolveResponse(actorPage);
      await resolveModal.getByRole('button', { name: /Save|Ok/i }).click();
      await updateIncident;
    });
  });

  /**
   * Resolve incident and rerun pipeline
   * @description Resolves a failed incident from the list page, confirms closed status, and reruns the TestSuite pipeline
   * to re-evaluate incident state.
   */
  test('Resolving incident & re-run pipeline', async ({ page }) => {
    // This test does UI steps and then waits on a pipeline re-run. The wait can
    // consume the helper's appearance window (up to 60s) plus the success poll
    // (successTimeout below), so the budget must exceed those combined plus the
    // UI steps — test.slow() (180s) is not enough.
    test.setTimeout(5 * 60 * 1000);
    const testCase = table1.testCasesResponseData[1];
    const testCaseName = testCase?.['name'];
    const pipeline = table1.testSuitePipelineResponseData[0];
    const { apiContext } = await getApiContext(page);

    /**
     * Step: Acknowledge failure
     * @description Acknowledges the failed test case to update incident status.
     */
    await test.step("Acknowledge table test case's failure", async () => {
      await acknowledgeTask({
        page,
        testCase: testCaseName,
        table: table1,
      });
    });

    /**
     * Step: Resolve from list page
     * @description Resolves incident via Incident Manager page with reason and comment.
     */
    await test.step('Resolve task from incident list page', async () => {
      await visitProfilerTab(page, table1);
      await waitForAllLoadersToDisappear(page);

      await expect(
        page.locator(`[data-testid="status-badge-${testCaseName}"]`)
      ).toContainText('Failed');
      await expect(page.getByTestId(`${testCaseName}-status`)).toContainText(
        'Ack'
      );

      const incidentDetailsRes = page.waitForResponse(
        '/api/v1/dataQuality/testCases/testCaseIncidentStatus/search/list?*'
      );
      await sidebarClick(page, SidebarItem.INCIDENT_MANAGER);
      await incidentDetailsRes;

      await expect(
        page.locator(`[data-testid="test-case-${testCaseName}"]`)
      ).toBeVisible();

      await page.click(`[data-testid="${testCaseName}-status"]`);
      await page.getByTestId('status-item-Resolved').click();
      await page.click('[data-testid="reason-chip-MissingData"]');
      const resolutionEditor = page
        .getByTestId('resolved-comment-textarea')
        .getByRole('textbox', { name: 'Comment' });
      await resolutionEditor.fill('Fixed upstream, please verify ');
      await resolutionEditor.pressSequentially(`@${user1.responseData.name}`);
      await page.locator(`#mention-item-${user1.responseData.id}`).click();
      const updateTestCaseIncidentStatus = waitForTaskResolveResponse(page);
      await page.getByTestId('submit-resolved-popover-button').click();
      const resolutionResponse = await updateTestCaseIncidentStatus;
      expect(resolutionResponse.status()).toBe(200);
      expect(resolutionResponse.request().postDataJSON().comment).toContain(
        `<#E::user::${user1.responseData.fullyQualifiedName}|`
      );
    });

    /**
     * Step: Verify closed task
     * @description Confirms resolved status appears under Closed tab in incident details.
     */
    await test.step('Task should be closed', async () => {
      await visitProfilerTab(page, table1);
      await waitForAllLoadersToDisappear(page);

      await expect(
        page.locator(`[data-testid="status-badge-${testCaseName}"]`)
      ).toContainText('Failed');

      await page.getByTestId(testCaseName).getByText(testCaseName).click();
      await expect(page.getByTestId('entity-page-header')).toBeVisible();
      await openIncidentTaskTab(page);
      await page.click('[data-testid="closed-task"]');
      await page.getByTestId('task-feed-card').waitFor();

      const taskTab = page.getByTestId('task-tab');

      await expect(taskTab).toContainText('Resolved');
      await expect(taskTab).toContainText('Failure Comment:');
    });

    /**
     * Step: Re-run pipeline
     * @description Triggers TestSuite pipeline rerun and waits for successful completion.
     */
    await test.step('Re-run pipeline', async () => {
      await triggerTestSuitePipelineAndWaitForSuccess({
        page,
        pipeline,
        apiContext,
        // Warm re-run completes fast; keep the poll under the 180s test budget.
        successTimeout: 150_000,
      });
    });

    /**
     * Step: Verify open vs closed
     * @description Verifies incident counts for Open and Closed after the rerun.
     */
    await test.step('Verify open and closed task', async () => {
      // table1 has an owner by now, so the rerun's incident is auto-assigned on
      // creation. Ack is not reachable from the Assigned stage.
      await verifyIncidentStatus({
        page,
        status: 'Assigned',
        table: table1,
        testCase: testCaseName,
      });
      await page.reload({ waitUntil: 'domcontentloaded' });

      await openIncidentTaskTab(page);

      await expect(page.locator(`[data-testid="open-task"]`)).toHaveText(
        '1 Open'
      );
      await expect(page.locator(`[data-testid="closed-task"]`)).toHaveText(
        '1 Closed'
      );
    });
  });

  /**
   * Rerun pipeline for open incident
   * @description Acknowledges and assigns an open incident, reruns pipeline, and validates status reflects Assigned.
   */
  test('Rerunning pipeline for an open incident', async ({ page }) => {
    // This test does UI steps and then waits on a pipeline re-run. The wait can
    // consume the helper's appearance window (up to 60s) plus the success poll
    // (successTimeout below), so the budget must exceed those combined plus the
    // UI steps — test.slow() (180s) is not enough.
    test.setTimeout(5 * 60 * 1000);
    const testCase = table1.testCasesResponseData[2];
    const testCaseName = testCase?.['name'];
    const pipeline = table1.testSuitePipelineResponseData[0];
    const assignee = {
      name: user1.data.email.split('@')[0],
      displayName: user1.getUserDisplayName(),
    };
    const { apiContext } = await getApiContext(page);

    /**
     * Step: Ack and verify open
     * @description Acknowledges incident and verifies Open task count.
     */
    await test.step('Ack incident and verify open task', async () => {
      await acknowledgeTask({
        page,
        testCase: testCaseName,
        table: table1,
      });

      await page.reload({ waitUntil: 'domcontentloaded' });

      await openIncidentTaskTab(page);

      await expect(page.locator(`[data-testid="open-task"]`)).toHaveText(
        '1 Open'
      );
    });

    /**
     * Step: Assign incident
     * @description Assigns the incident and confirms state.
     */
    await test.step('Assign incident to user', async () => {
      await assignIncident({
        page,
        testCaseName,
        user: assignee,
      });
    });

    /**
     * Step: Re-run pipeline
     * @description Triggers pipeline rerun for the open incident.
     */
    await test.step('Re-run pipeline', async () => {
      await triggerTestSuitePipelineAndWaitForSuccess({
        page,
        pipeline,
        apiContext,
        // Warm re-run completes fast; keep the poll under the 180s test budget.
        successTimeout: 150_000,
      });
    });

    /**
     * Step: Verify status on DQ page
     * @description Confirms incident shows Failed + Assigned status in the Data Quality tab post-rerun.
     */
    await test.step("Verify incident's status on DQ page", async () => {
      await visitProfilerTab(page, table1);
      await waitForAllLoadersToDisappear(page);

      await expect(
        page.locator(`[data-testid="status-badge-${testCaseName}"]`)
      ).toContainText('Failed');
      await expect(page.getByTestId(`${testCaseName}-status`)).toContainText(
        'Assigned'
      );
    });
  });

  /**
   * Validate Incident tab in entity page
   * @description Verifies incidents list within entity details, lineage incident counts, and navigation back to tab.
   */
  test(
    'Validate Incident Tab in Entity details page',
    migratedTo.browser(
      'src/test/browser/data-quality/incident-manager/EntityIncidentsTab.browser.test.tsx'
    ),
    async ({ page }) => {
      const testCases = table1.testCasesResponseData;
      await visitProfilerTab(page, table1);

      const incidentListResponse = page.waitForResponse(
        `/api/v1/dataQuality/testCases/testCaseIncidentStatus/search/list?*originEntityFQN=${table1.entityResponseData?.['fullyQualifiedName']}*`
      );

      await page.getByRole('tab', { name: 'Incidents' }).click();
      await incidentListResponse;

      for (const testCase of testCases) {
        await expect(
          page.locator(`[data-testid="test-case-${testCase?.['name']}"]`)
        ).toBeVisible();
      }
      const lineageResponse = page.waitForResponse(
        `/api/v1/lineage/getLineage?*fqn=${table1.entityResponseData?.['fullyQualifiedName']}*`
      );

      await page.click('[data-testid="lineage"]');
      await lineageResponse;

      const incidentCountResponse = page.waitForResponse(
        `/api/v1/dataQuality/testCases/testCaseIncidentStatus?*originEntityFQN=${table1.entityResponseData?.['fullyQualifiedName']}*limit=0*`
      );
      const nodeFqn = get(table1, 'entityResponseData.fullyQualifiedName');
      await page.locator(`[data-testid="lineage-node-${nodeFqn}"]`).click();
      await incidentCountResponse;

      await expect(page.getByTestId('Incidents-label')).toBeVisible();
      await expect(page.getByTestId('Incidents-value')).toContainText('3');

      const incidentTabResponse = page.waitForResponse(
        `/api/v1/dataQuality/testCases/testCaseIncidentStatus/search/list?*originEntityFQN=${table1.entityResponseData?.['fullyQualifiedName']}*`
      );

      await page.getByTestId('Incidents-value').locator('a').click();

      await incidentTabResponse;

      for (const testCase of testCases) {
        await expect(
          page.locator(`[data-testid="test-case-${testCase?.['name']}"]`)
        ).toBeVisible();
      }
    }
  );

  /**
   * Delete a comment from an incident's task tab
   * @description #33112 was reported on the Incident Manager page, but the rest of
   * the task-comment coverage exercises the activity-feed drawer only. This runs
   * the same post-then-delete flow through TestCaseIncidentTab, which renders the
   * task tab (and so CommentCard) rather than the drawer.
   */
  test(
    'Delete a task comment from the incident task tab',
    migratedTo.browser(
      'src/test/browser/data-quality/incident-manager/TestCaseIncidentTab.browser.test.tsx'
    ),
    async ({ page }) => {
      const testCase = table1.testCasesResponseData[0];
      const testCaseName = testCase?.['name'] as string;

      await visitProfilerTab(page, table1);
      await waitForAllLoadersToDisappear(page);

      await page.getByTestId(testCaseName).getByText(testCaseName).click();
      await expect(page.getByTestId('entity-page-header')).toBeVisible();

      await openIncidentTaskTab(page, true);

      const taskTab = page.getByTestId('task-tab');
      await expect(taskTab).toBeVisible();

      // Post a comment to delete. Unique per run so the card can be matched by
      // text rather than by position.
      const message = `Incident tab comment ${Date.now()}`;
      // The input is a trigger that opens the editor - it cannot be filled.
      const commentInput = taskTab.getByTestId('comments-input-field');
      await expect(commentInput).toBeVisible();
      await commentInput.click();

      const editor = taskTab.locator(
        '[data-testid="editor-wrapper"] .ql-editor'
      );
      await expect(editor).toBeVisible({ timeout: 15_000 });
      await editor.click();
      await editor.type(message);

      // Anchored so it cannot match the tab's own GET of the task with its comments.
      const postResponse = await clickAndWaitFor(
        page,
        taskTab.getByTestId('send-button'),
        /\/api\/v1\/tasks\/[^/]+\/comments$/
      );
      const postedTask = await postResponse.json();
      const comments = postedTask.comments ?? [];
      const commentId = comments[comments.length - 1]?.id as string;

      const card = taskTab
        .locator('[data-testid="feed-reply-card"]')
        .filter({ hasText: message });
      await expect(card).toBeVisible();

      // The menu renders in a popover outside the card.
      await card.getByTestId('conversation-actions').click();
      await page.getByRole('menuitem', { name: 'Delete' }).click();
      await clickAndWaitFor(
        page,
        page.getByTestId('save-button'),
        new RegExp(`/comments/${commentId}$`)
      );

      await expect(
        taskTab
          .locator('[data-testid="feed-reply-card"]')
          .filter({ hasText: message })
      ).toHaveCount(0);
    }
  );

  /**
   * Verify filters in Incident Manager page
   * @description Tests Assignee, Status, Test Case, and Date filters and confirms list updates accordingly.
   */
  test(
    "Verify filters in Incident Manager's page",
    migratedTo.split(
      'src/pages/IncidentManager/IncidentManagerPage.browser.test.tsx',
      'IncidentPaginationIT#testSearchListFiltersByAssigneeStatusTestCaseAndDateField'
    ),
    async ({ page }) => {
      const assigneeTestCase = {
        username: user1.data.email.split('@')[0].toLocaleLowerCase(),
        userDisplayName: user1.getUserDisplayName(),
        testCaseName: table1.testCasesResponseData[2]?.['name'],
        testCaseFqn: table1.testCasesResponseData[2]?.['fullyQualifiedName'],
      };
      const testCase1 = table1.testCasesResponseData[0]?.['name'];
      const assignmentStartedAt = Date.now();
      // assignIncident navigates to Incident Manager itself; a second sidebar
      // click while already there lands on the half-open Observability submenu.
      await assignIncident({
        page,
        testCaseName: assigneeTestCase.testCaseName,
        user: {
          name: assigneeTestCase.username,
          displayName: assigneeTestCase.userDisplayName,
        },
        direct: true,
      });
      // Browser API calls read the JWT from local storage, which page.request
      // does not inherit. Poll with an authenticated context so a 401 cannot be
      // mistaken for search-index lag.
      const { apiContext, afterAction } = await getApiContext(page);

      try {
        await waitForIncidentToBeIndexed(
          apiContext,
          assigneeTestCase.testCaseFqn,
          assignmentStartedAt,
          'Assigned',
          assigneeTestCase.username
        );
      } finally {
        await afterAction();
      }

      await page.getByTestId('select-assignee').click();
      await page
        .getByTestId('select-owner-tabs')
        .getByRole('tab', { name: /Users/ })
        .click();
      await page
        .getByTestId('owner-select-users-search-bar')
        .fill(assigneeTestCase.userDisplayName);
      const assigneeOption = page
        .getByTestId('owner-select-users-panel')
        .getByTestId('owner-option')
        .filter({ hasText: assigneeTestCase.userDisplayName });
      await expect(assigneeOption).toBeVisible();

      const assigneeFilterRes = page.waitForResponse(
        `/api/v1/dataQuality/testCases/testCaseIncidentStatus/search/list?*assignee=${assigneeTestCase.username}*`
      );
      await assigneeOption.click();
      await assigneeFilterRes;

      await expectIncidentTableRowsToContain(
        page,
        assigneeTestCase.userDisplayName
      );

      await expect(page.getByTestId('select-assignee')).toContainText(
        assigneeTestCase.userDisplayName
      );
      await page.getByTestId('select-assignee').click();
      const nonAssigneeFilterRes = page.waitForResponse((response) => {
        const url = new URL(response.url());
        return (
          url.pathname.endsWith('/testCaseIncidentStatus/search/list') &&
          !url.searchParams.has('assignee')
        );
      });
      await page
        .getByTestId('owner-select-users-panel')
        .getByTestId('remove-owner')
        .click();
      await nonAssigneeFilterRes;

      await page.click(`[data-testid="status-select"]`);
      const statusFilterRes = page.waitForResponse(
        '/api/v1/dataQuality/testCases/testCaseIncidentStatus/search/list?*testCaseResolutionStatusType=Assigned*'
      );
      await page.getByTestId('drop-down-menu').getByTestId('Assigned').click();
      await statusFilterRes;

      await expectIncidentTableRowsToContain(page, 'Assigned');

      const nonStatusFilterRes = page.waitForResponse((response) => {
        const url = new URL(response.url());
        return (
          url.pathname.endsWith('/testCaseIncidentStatus/search/list') &&
          !url.searchParams.has('testCaseResolutionStatusType')
        );
      });
      await page.getByTestId('incident-clear-filters').click();
      await nonStatusFilterRes;

      await page.click('[data-testid="test-case-select"]');
      const testCaseOption = page
        .getByTestId('drop-down-menu')
        .getByTestId(table1.testCasesResponseData[0]?.['fullyQualifiedName']);
      await page
        .getByTestId('drop-down-menu')
        .getByTestId('search-input')
        .fill(testCase1);
      await expect(testCaseOption).toBeVisible();

      const testCaseFilterRes = page.waitForResponse(
        `/api/v1/dataQuality/testCases/testCaseIncidentStatus/search/list?*testCaseFQN=*`
      );
      await testCaseOption.click();
      await testCaseFilterRes;

      await expect(
        page.locator(
          `[data-testid="test-case-${assigneeTestCase.testCaseName}"]`
        )
      ).not.toBeVisible();
      await expect(
        page.locator(`[data-testid="test-case-${testCase1}"]`)
      ).toBeVisible();

      const nonTestCaseFilterRes = page.waitForResponse((response) => {
        const url = new URL(response.url());
        return (
          url.pathname.endsWith('/testCaseIncidentStatus/search/list') &&
          !url.searchParams.has('testCaseFQN')
        );
      });
      await page.getByTestId('incident-clear-filters').click();
      await nonTestCaseFilterRes;

      await page.getByTestId('sort-field-dropdown-trigger').click();
      const dateFieldResponse = page.waitForResponse(
        '/api/v1/dataQuality/testCases/testCaseIncidentStatus/search/list?*dateField=updatedAt*'
      );
      await page.getByTestId('drop-down-menu').getByTestId('updatedAt').click();
      await dateFieldResponse;

      await page
        .getByRole('group', { name: 'Date Range', exact: true })
        .getByRole('button')
        .click();
      await page
        .getByRole('dialog')
        .getByRole('button', { name: 'Today', exact: true })
        .click();
      const timeSeriesFilterRes = page.waitForResponse((response) => {
        const url = new URL(response.url());
        return (
          url.pathname.endsWith('/testCaseIncidentStatus/search/list') &&
          url.searchParams.has('startTs') &&
          url.searchParams.has('endTs')
        );
      });
      await page
        .getByRole('dialog')
        .getByRole('button', { name: 'Apply', exact: true })
        .click();
      await timeSeriesFilterRes;

      for (const testCase of table1.testCasesResponseData) {
        await expect(
          page.locator(`[data-testid="test-case-${testCase?.['name']}"]`)
        ).toBeVisible();
      }
      const clearFiltersResponse = page.waitForResponse((response) => {
        const url = new URL(response.url());
        return (
          url.pathname.endsWith('/testCaseIncidentStatus/search/list') &&
          [
            'assignee',
            'testCaseFQN',
            'testCaseResolutionStatusType',
            'startTs',
            'endTs',
            'dateField',
          ].every((param) => !url.searchParams.has(param))
        );
      });
      await page.getByTestId('incident-clear-filters').click();
      await clearFiltersResponse;
      await expect(
        page.getByTestId('incident-clear-filters')
      ).not.toBeVisible();
    }
  );
});

test(
  'Incident resolution mentions work in both editors and reach the recipient Inbox',
  {
    tag: '@observability',
  },
  async ({ browser }) => {
    test.slow();
    const { page, apiContext, afterAction } = await performAdminLogin(browser, {
      navigate: true,
    });
    page.setDefaultTimeout(ACTION_TIMEOUT);
    const mentionTable = new TableClass();
    const mentionedUser = new UserClass();

    try {
      await mentionTable.create(apiContext);
      await mentionedUser.create(apiContext);
      await expect
        .poll(async () => {
          const response = await apiContext.get('/api/v1/search/query', {
            params: {
              q: mentionedUser.responseData.name,
              index: 'user_search_index',
            },
          });
          expect(response.ok()).toBeTruthy();
          const results = await response.json();
          return results.hits.hits.some(
            (hit: { _id: string }) => hit._id === mentionedUser.responseData.id
          );
        })
        .toBe(true);
      const incidents = await seedFailedIncidents({
        apiContext,
        table: mentionTable,
        count: 2,
      });

      const resolvedTasks: { id: string; testCaseFqn: string }[] = [];

      for (const [index, entryPoint] of ['popover', 'modal'].entries()) {
        await test.step(`Select and persist a mention from the ${entryPoint}`, async () => {
          const testCase = incidents[index];
          await page.goto(
            `/test-case/${encodeURIComponent(
              testCase.fullyQualifiedName
            )}/test-case-results`
          );
          await waitForAllLoadersToDisappear(page);

          if (entryPoint === 'popover') {
            await sidebarClick(page, SidebarItem.INCIDENT_MANAGER);
            await expect(
              page.getByTestId(`test-case-${testCase.name}`)
            ).toBeVisible();
            await page.getByTestId(`${testCase.name}-status`).click();
            await page.getByTestId('status-item-Resolved').click();
            await page.getByTestId('reason-chip-Other').click();
          } else {
            await page
              .getByRole('button', { name: 'Edit Status', exact: true })
              .click();
            await page
              .getByTestId('test-case-resolution-status-type')
              .getByRole('button')
              .click();
            await page
              .getByRole('option', { name: 'Resolved', exact: true })
              .click();
            await page
              .getByTestId('test-case-failure-reason')
              .getByRole('button')
              .click();
            await page
              .getByRole('option', { name: 'Other', exact: true })
              .click();
          }

          const editor = page.getByRole('textbox', {
            name: 'Comment',
            exact: true,
          });
          if (entryPoint === 'popover') {
            await editor.press('Enter');
            await editor.press('Shift+Enter');
            await expect(
              page.getByTestId('submit-resolved-popover-button')
            ).toBeDisabled();
          }
          await editor.pressSequentially(`@${mentionedUser.responseData.name}`);
          const suggestion = page.locator(
            `#mention-item-${mentionedUser.responseData.id}`
          );
          await expect(suggestion).toBeVisible();
          await suggestion.click();
          const resolved = waitForTaskResolveResponse(page);
          const saveButton =
            entryPoint === 'popover'
              ? page.getByTestId('submit-resolved-popover-button')
              : page
                  .getByRole('dialog', { name: 'Update Status' })
                  .getByRole('button', { name: 'Save', exact: true });
          await saveButton.click();
          const response = await resolved;
          expect(response.status()).toBe(200);
          const mention = `<#E::user::${mentionedUser.responseData.fullyQualifiedName}|`;
          expect(response.request().postDataJSON().comment).toContain(mention);
          const task = await response.json();
          resolvedTasks.push({
            id: task.id,
            testCaseFqn: testCase.fullyQualifiedName,
          });
          const stored = await apiContext.get(
            `/api/v1/tasks/${task.id}?fields=resolution`
          );
          expect(stored.ok()).toBeTruthy();
          expect((await stored.json()).resolution.comment).toContain(mention);
        });
      }

      await test.step('Open both incidents from the recipient Inbox', async () => {
        const recipient = await browser.newPage();
        try {
          await enableAiAppMode(recipient);
          await mentionedUser.signIn(recipient, undefined, undefined, {
            landingPath: '/inbox/activity?filter=mentions',
          });
          for (const { id, testCaseFqn } of resolvedTasks) {
            const incidentPath = `/observability/test-case/${encodeURIComponent(
              testCaseFqn
            )}/issues?taskId=${id}`;
            const notification = recipient
              .getByTestId('task-mention-notification')
              .and(recipient.locator(`[href="${incidentPath}"]`));
            await expect(notification).toBeVisible();
            await expect(notification).toContainText('mentioned you');
            await notification.click();
            await expect(recipient).toHaveURL(
              (url) => `${url.pathname}${url.search}` === incidentPath
            );
            await expect(
              recipient
                .getByTestId('issue-tab-container')
                .getByTestId('right-container')
            ).toContainText(
              `@${
                mentionedUser.responseData.displayName ||
                mentionedUser.responseData.name
              }`
            );
            await recipient.goBack();
          }

          await recipient.goto(`/inbox/tasks?taskId=${resolvedTasks[0].id}`);
          const resolutionComment = recipient
            .getByTestId('task-detail-summary')
            .getByTestId('task-detail-row-resolutionComment');
          await expect(
            resolutionComment.getByRole('link', {
              name: `@${mentionedUser.responseData.name}`,
            })
          ).toBeVisible();
        } finally {
          await recipient.close();
        }
      });
    } finally {
      await Promise.allSettled([
        mentionTable.delete(apiContext),
        mentionedUser.delete(apiContext),
      ]);
      await afterAction();
    }
  }
);
