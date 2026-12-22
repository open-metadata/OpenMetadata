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
import { ACTION_TIMEOUT } from '../../constant/common';
import { DashboardClass } from '../../support/entity/DashboardClass';
import { PipelineClass } from '../../support/entity/PipelineClass';
import { TableClass } from '../../support/entity/TableClass';
import { TopicClass } from '../../support/entity/TopicClass';
import { expect, test } from '../../support/fixtures/base';
import { UserClass } from '../../support/user/UserClass';
import { createAdminApiContext } from '../../utils/admin';
import {
  fillDescriptionBox,
  getDescriptionBox,
  redirectToHomePage,
} from '../../utils/common';
import { pickEntityMatrix } from '../../utils/entityMatrix';
import { waitForPageLoaded } from '../../utils/polling';
import {
  waitForTaskCreateResponse,
  waitForTaskListResponse,
} from '../../utils/task';
import {
  addTagSuggestion,
  approveTaskFromDetails,
  closeTaskFromDetails,
  openEntityTasksTab,
  selectAssignee,
} from '../../utils/taskWorkflow';

const adminFile = 'playwright/.auth/admin.json';
test.use({ storageState: adminFile });

const entityClasses = pickEntityMatrix(
  __filename,
  [TableClass, DashboardClass, TopicClass, PipelineClass],
  [TableClass]
);

let entities: InstanceType<(typeof entityClasses)[number]>[] = [];

const createDescriptionTaskViaUI = async (
  page: Page,
  entityType: string,
  assigneeName: string,
  description: string
) => {
  await page.getByTestId('request-description').click();

  await expect(page.getByTestId('title').locator('input')).toBeVisible();

  expect(
    await page.getByTestId('title').locator('input').inputValue()
  ).toContain(`description for ${entityType}`);

  await selectAssignee(page, assigneeName);

  await getDescriptionBox(page).clear();
  await fillDescriptionBox(page, description);

  const taskResponse = waitForTaskCreateResponse(page);
  await page.click('button[type="submit"]');
  await taskResponse;

  // Wait for navigation after task creation (page navigates to entity page with tasks tab)
  await waitForPageLoaded(page);
};

const createTagTaskViaUI = async (
  page: Page,
  entityType: string,
  assigneeName: string,
  tagFQN: string
) => {
  await page.getByTestId('request-entity-tags').click();

  await expect(page.getByTestId('title').locator('input')).toBeVisible();

  expect(
    await page.getByTestId('title').locator('input').inputValue()
  ).toContain(`tags for ${entityType}`);

  await selectAssignee(page, assigneeName);
  await addTagSuggestion({
    page,
    searchText: tagFQN,
    tagTestId: `tag-${tagFQN}`,
  });

  const taskResponse = waitForTaskCreateResponse(page);
  await page.click('button[type="submit"]');
  await taskResponse;

  // Wait for navigation after task creation (page navigates to entity page with tasks tab)
  await waitForPageLoaded(page);
};

// isVisible() resolves immediately instead of retrying, so called right after
// task creation navigates it returned false before the card had painted. The
// click was then skipped and the resolve step ran against whatever panel was
// open — the source of this spec's intermittent failures. Wait for the card.
//
const openFirstTaskCard = async (page: Page) => {
  const taskCard = page.locator('[data-testid="task-feed-card"]').first();
  const taskDetailTab = page.locator('[data-testid="task-tab"]');

  await expect(taskCard).toBeVisible({ timeout: ACTION_TIMEOUT });

  await taskCard.click();
  await expect(taskDetailTab).toBeVisible();

  await waitForPageLoaded(page);
};

const resolveTaskWithApproval = async (page: Page) => {
  await openFirstTaskCard(page);

  await approveTaskFromDetails(page);
};

const resolveTaskWithRejection = async (page: Page) => {
  await openFirstTaskCard(page);

  await closeTaskFromDetails(page);
};

const navigateToActivityFeedTasks = async (page: Page) => {
  await openEntityTasksTab(page);
};

// Closed tasks live behind the task filter dropdown, not a tab. The previous
// getByRole('tab', { name: /Closed/i }) matched nothing anywhere in the app —
// the isVisible() guard around it meant the whole assertion never ran.
const switchToClosedTaskFilter = async (page: Page) => {
  await page.getByTestId('user-profile-page-task-filter-icon').click();

  const closedOption = page.getByTestId('closed-tasks');

  await expect(closedOption).toBeVisible();

  const tasksListResponse = waitForTaskListResponse(page);
  await closedOption.click();
  await tasksListResponse;
};

test.describe('Tasks UI Flow - Multi Entity Tests', () => {
  const user = new UserClass();

  test.beforeAll(async () => {
    // Fully parallel groups can run this hook again in the same worker. Old
    // entries refer to entities deleted by that group's afterAll hook.
    entities.length = 0;
    const { apiContext, afterAction } = await createAdminApiContext();

    try {
      await user.create(apiContext);

      entities = entityClasses.map((EntityClass) => new EntityClass());

      for (const entity of entities) {
        await entity.create(apiContext);
      }
    } finally {
      await afterAction();
    }
  });

  test.afterAll(async () => {
    const { apiContext, afterAction } = await createAdminApiContext();

    try {
      for (const entity of entities) {
        await entity.delete(apiContext);
      }
      await user.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  entityClasses.forEach((EntityClass) => {
    const entityName = new EntityClass().getType();

    // Stays in Playwright: needs the real task workflow engine end to end: files the task on the request page, then approves or rejects it on the asset page and the engine applies it

    test(`Create and resolve description task for ${entityName} via UI`, async ({
      page,
    }) => {
      const entity = entities.find(
        (e) => e instanceof EntityClass
      ) as InstanceType<typeof EntityClass>;
      const userName = user.responseData?.name ?? '';
      const description = `Test description for ${entityName} task`;

      await test.step('Navigate to entity page', async () => {
        await entity.visitEntityPage(page);
        await waitForPageLoaded(page);
      });

      await test.step('Create description task via UI', async () => {
        await createDescriptionTaskViaUI(
          page,
          entityName.toLowerCase(),
          userName,
          description
        );
      });

      await test.step('Verify task appears in activity feed', async () => {
        await entity.visitEntityPage(page);
        await waitForPageLoaded(page);
        await navigateToActivityFeedTasks(page);

        const taskCard = page.locator('[data-testid="task-feed-card"]').first();
        await expect(taskCard).toBeVisible();
        await expect(taskCard).toContainText('description');
      });

      await test.step('Resolve task with approval', async () => {
        await resolveTaskWithApproval(page);
      });
    });

    // Stays in Playwright: needs the real task workflow engine end to end: files the task on the request page, then approves or rejects it on the asset page and the engine applies it

    test(`Create and reject tag task for ${entityName} via UI`, async ({
      page,
    }) => {
      const entity = entities.find(
        (e) => e instanceof EntityClass
      ) as InstanceType<typeof EntityClass>;
      const userName = user.responseData?.name ?? '';
      const tagFQN = 'PII.None';

      await test.step('Navigate to entity page', async () => {
        await entity.visitEntityPage(page);
        await waitForPageLoaded(page);
      });

      await test.step('Create tag task via UI', async () => {
        await createTagTaskViaUI(
          page,
          entityName.toLowerCase(),
          userName,
          tagFQN
        );
      });

      await test.step('Verify task in activity feed', async () => {
        await entity.visitEntityPage(page);
        await waitForPageLoaded(page);
        await navigateToActivityFeedTasks(page);

        const taskCard = page.locator('[data-testid="task-feed-card"]').first();
        await expect(taskCard).toBeVisible();
        await expect(taskCard).toContainText('tags');
      });

      await test.step('Reject task with comment', async () => {
        await resolveTaskWithRejection(page);
      });
    });
  });
});

test.describe('Task Workflow - Table Column Tasks', () => {
  const user = new UserClass();
  let table: TableClass;

  test.beforeAll(async () => {
    const { apiContext, afterAction } = await createAdminApiContext();

    try {
      await user.create(apiContext);
      table = new TableClass();
      await table.create(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.afterAll(async () => {
    const { apiContext, afterAction } = await createAdminApiContext();

    try {
      await table.delete(apiContext);
      await user.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  // Stays in Playwright: needs the real task workflow engine end to end: files the task on the request page, then approves or rejects it on the asset page and the engine applies it

  test('Create description task for table column via UI', async ({ page }) => {
    const userName = user.responseData?.name ?? '';
    const columnName = table.columnsName[0];

    await test.step('Navigate to table and open column task menu', async () => {
      await table.visitEntityPage(page);
      await waitForPageLoaded(page);

      const schemaTab = page.getByTestId('schema');
      await schemaTab.click();

      const columnRow = page.locator(`[data-row-key*="${columnName}"]`);
      await columnRow.hover();

      // Click on the task-element icon button in the description cell
      // The task buttons are inside the description cell, which has "hover-cell-icon" class
      const descriptionCell = columnRow.locator('[data-testid="description"]');
      const taskBtn = descriptionCell.getByTestId('task-element');
      await taskBtn.click();
    });

    await test.step('Fill task form and submit', async () => {
      await expect(page.getByTestId('title').locator('input')).toBeVisible();

      expect(
        await page.getByTestId('title').locator('input').inputValue()
      ).toContain('columns');

      await selectAssignee(page, userName);

      await getDescriptionBox(page).clear();
      await fillDescriptionBox(page, 'Column description test');

      const taskResponse = page.waitForResponse('/api/v1/tasks');
      await page.click('button[type="submit"]');
      await taskResponse;
      await waitForPageLoaded(page);
    });

    await test.step('Resolve the column task', async () => {
      await table.visitEntityPage(page);
      await waitForPageLoaded(page);
      await navigateToActivityFeedTasks(page);

      await resolveTaskWithApproval(page);
    });
  });

  // Stays in Playwright: needs the real task workflow engine end to end: files the task on the request page, then approves or rejects it on the asset page and the engine applies it

  test('Create tag task for table column via UI', async ({ page }) => {
    const userName = user.responseData?.name ?? '';
    const columnName = table.columnsName[0];
    const tagFQN = 'PersonalData.Personal';

    await test.step('Navigate to table and open column task menu', async () => {
      await table.visitEntityPage(page);
      await waitForPageLoaded(page);

      const schemaTab = page.getByTestId('schema');
      await schemaTab.click();

      const columnRow = page.locator(`[data-row-key*="${columnName}"]`);
      await columnRow.hover();

      // Click on the task-element icon button in the tags cell
      // The tags cell has data-testid="classification-tags-{index}"
      const tagsCell = columnRow.locator(
        '[data-testid^="classification-tags-"]'
      );
      const taskBtn = tagsCell.getByTestId('task-element');
      await taskBtn.click();
    });

    await test.step('Fill tag task form and submit', async () => {
      await expect(page.getByTestId('title').locator('input')).toBeVisible();

      expect(
        await page.getByTestId('title').locator('input').inputValue()
      ).toContain('columns');

      await selectAssignee(page, userName);

      await addTagSuggestion({
        page,
        searchText: tagFQN,
        tagTestId: `tag-${tagFQN}`,
      });

      const taskResponse = page.waitForResponse('/api/v1/tasks');
      await page.click('button[type="submit"]');
      await taskResponse;
      await waitForPageLoaded(page);
    });

    await test.step('Resolve the column tag task', async () => {
      await table.visitEntityPage(page);
      await waitForPageLoaded(page);
      await navigateToActivityFeedTasks(page);

      await resolveTaskWithApproval(page);
    });
  });
});

test.describe('Task Activity Feed Integration', () => {
  const user = new UserClass();
  let table: TableClass;

  test.beforeAll(async () => {
    const { apiContext, afterAction } = await createAdminApiContext();

    try {
      await user.create(apiContext);
      table = new TableClass();
      await table.create(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.afterAll(async () => {
    const { apiContext, afterAction } = await createAdminApiContext();

    try {
      await table.delete(apiContext);
      await user.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  // Stays in Playwright: needs the real task workflow engine end to end: files the task on the request page, then approves or rejects it on the asset page and the engine applies it

  test('Verify task lifecycle in activity feed', async ({ page }) => {
    const userName = user.responseData?.name ?? '';

    await test.step('Create a task', async () => {
      await table.visitEntityPage(page);
      await waitForPageLoaded(page);

      await createDescriptionTaskViaUI(
        page,
        'table',
        userName,
        'Activity feed test description'
      );
    });

    await test.step('Verify task appears in Open tasks tab', async () => {
      await table.visitEntityPage(page);
      await waitForPageLoaded(page);
      await navigateToActivityFeedTasks(page);

      // Look for Open button/tab that shows task count
      const openTaskBtn = page.getByRole('button', { name: /Open \(\d+\)/ });
      await expect(openTaskBtn).toBeVisible();
    });

    await test.step('Resolve task and verify it moves to Closed', async () => {
      await resolveTaskWithApproval(page);

      // Already on the tasks panel here, so switch the filter directly.
      // Reloading and re-entering the panel hung openEntityTasksTab's loader
      // wait indefinitely — the panel was already settled and the second
      // navigation never produced the state that wait expects.
      await switchToClosedTaskFilter(page);

      const closedTaskCard = page
        .locator('[data-testid="task-feed-card"]')
        .first();

      await expect(closedTaskCard).toBeVisible({ timeout: ACTION_TIMEOUT });
    });
  });

  // Stays in Playwright: needs the real task workflow engine end to end: files the task on the request page, then approves or rejects it on the asset page and the engine applies it

  test('Verify task shows correct metadata', async ({ page }) => {
    const userName = user.responseData?.name ?? '';
    const taskDescription = 'Metadata verification test';

    await test.step('Create a task', async () => {
      await table.visitEntityPage(page);
      await waitForPageLoaded(page);

      await createDescriptionTaskViaUI(
        page,
        'table',
        userName,
        taskDescription
      );
    });

    await test.step('Verify task metadata in feed', async () => {
      await table.visitEntityPage(page);
      await waitForPageLoaded(page);
      await navigateToActivityFeedTasks(page);

      const taskCard = page.locator('[data-testid="task-feed-card"]').first();
      await expect(taskCard).toBeVisible();

      await expect(taskCard).toContainText('description');
    });

    await test.step('Cleanup - resolve task', async () => {
      await resolveTaskWithApproval(page);
    });
  });
});
