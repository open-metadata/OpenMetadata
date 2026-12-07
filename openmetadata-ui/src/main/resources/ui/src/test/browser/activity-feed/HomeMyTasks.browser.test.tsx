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
 * playwright/e2e/Features/Tasks/ActivityFeed.spec.ts (home page): the home
 * page's My Tasks card lists the tasks assigned to the viewer, each linking to
 * the Tasks tab of the asset it is about — never to a `/table/TASK-…` page.
 */
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { getEntityTasksPath } from '../../../utils/TaskNavigationUtils';
import { EntityType } from '../../../enums/entity.enum';
import { ADMIN_USER } from '../fixtures/user';
import { openLandingPage, serveLandingPage } from '../landing-page/landingPage';
import { suiteTimeout } from '../timeouts';
import { serveTasks, taskOf, userRef } from '../tasks/taskServer';
import { ABOUT } from '../tasks/tasksTab';

describe('Home page My Tasks', suiteTimeout(120_000), () => {
  test('lists the viewer’s tasks, each linking to its asset’s Tasks tab', async () => {
    const mine = taskOf(1, ABOUT, { assignees: [userRef(ADMIN_USER)] });
    const others = taskOf(2, ABOUT, { name: 'Not mine' });
    serveLandingPage();
    serveTasks([mine, others]);
    await openLandingPage();
    const row = page.getByTestId(`my-task-row-${mine.id}`);

    await expect.element(row).toBeVisible();
    await expect
      .element(page.getByTestId(`my-task-row-${others.id}`))
      .not.toBeInTheDocument();
    await expect
      .element(row.getByRole('link'))
      .toHaveAttribute(
        'href',
        getEntityTasksPath(
          EntityType.TABLE,
          ABOUT.fullyQualifiedName ?? ''
        )
      );
    expect(row.getByRole('link').element().getAttribute('href')).not.toMatch(
      /\/table\/TASK-/
    );
  });
});
