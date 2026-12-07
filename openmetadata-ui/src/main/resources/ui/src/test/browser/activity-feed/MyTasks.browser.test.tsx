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
 * the Tasks tab of the asset it is about — never to a `/table/TASK-…` page;
 * the navbar's notification bell lists the same open tasks
 * (TeamActivity.spec.ts). Which tasks the server counts as the viewer's —
 * their own and their teams' — is TaskResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import NavBar from '../../../components/NavBar/NavBar';
import { EntityType } from '../../../enums/entity.enum';
import { getEntityTasksPath } from '../../../utils/TaskNavigationUtils';
import { ADMIN_USER } from '../fixtures/user';
import { openLandingPage, serveLandingPage } from '../landing-page/landingPage';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { serveTasks, taskOf, userRef } from '../tasks/taskServer';
import { ABOUT } from '../tasks/tasksTab';
import { suiteTimeout } from '../timeouts';

describe(
  'My tasks on the home page and in the navbar',
  suiteTimeout(120_000),
  () => {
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
          getEntityTasksPath(EntityType.TABLE, ABOUT.fullyQualifiedName ?? '')
        );
      expect(row.getByRole('link').element().getAttribute('href')).not.toMatch(
        /\/table\/TASK-/
      );
    });

    test('the notification bell lists the open tasks assigned to the viewer', async () => {
      const mine = taskOf(1, ABOUT, { assignees: [userRef(ADMIN_USER)] });
      const server = serveTasks([mine, taskOf(2, ABOUT)]);
      worker.use(
        http.get('/api/v1/system/search/nlq', () => HttpResponse.json(false)),
        http.get('/api/v1/system/version', () =>
          HttpResponse.json({ version: '1.12.0' })
        ),
        http.get('/api/v1/domains/hierarchy', () =>
          HttpResponse.json({ data: [], paging: { total: 0 } })
        )
      );
      await renderApp('/glossary', ADMIN_USER, { router: <NavBar /> });

      await userEvent.click(page.getByTestId('task-notifications'));

      await expect
        .element(page.getByTestId('notification-heading'))
        .toBeVisible();
      await expect
        .element(
          page.getByRole('link', { name: '#1 Description Update', exact: true })
        )
        .toBeVisible();

      await networkIdle();

      expect(page.getByRole('link', { name: /^#2 / }).query()).toBeNull();
      expect(
        server.lists.some((params) => params.get('status') === 'Open')
      ).toBe(true);
    });
  }
);
