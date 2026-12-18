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
import { APIRequestContext, expect, Page } from '@playwright/test';
import type { Task } from '../../src/generated/entity/tasks/task';
import { okJson } from './apiResponse';

const REVIEW_LINK = { name: 'Review', exact: true } as const;

/** Waits for the workflow to assign the asset's review task to a user or team. */
export const waitForRegistryReviewTask = async (
  api: APIRequestContext,
  assetId: string,
  assigneeId: string
): Promise<string> => {
  let taskId = '';
  await expect
    .poll(
      async () => {
        const response = await api.get('/api/v1/tasks', {
          params: {
            aboutEntityIds: assetId,
            status: 'Open',
            type: 'RequestApproval',
            workflowDefinitionName: 'AIAssetApprovalWorkflow',
            fields: 'about,assignees',
          },
        });
        const { data } = await okJson<{ data: Task[] }>(
          response,
          'Read assigned registry review'
        );
        taskId =
          data.find(
            (task) =>
              task.about?.id === assetId &&
              task.assignees?.some(({ id }) => id === assigneeId)
          )?.id ?? '';

        return taskId;
      },
      {
        timeout: 60_000,
        message: 'The workflow assigned a review task for this asset',
      }
    )
    .not.toBe('');

  return taskId;
};

export const expectNoRegistryReview = async (page: Page, assetPath: string) => {
  const assignment = page.waitForResponse((response) => {
    const url = new URL(response.url());

    return (
      url.pathname === '/api/v1/tasks' &&
      url.searchParams.get('workflowDefinitionName') ===
        'AIAssetApprovalWorkflow' &&
      response.ok()
    );
  });
  await page.goto(assetPath);
  await assignment;
  await expect(page.getByRole('link', REVIEW_LINK)).toHaveCount(0);
};

export const followRegistryReview = async (
  page: Page,
  assetPath: string,
  taskId: string
) => {
  await page.goto(assetPath);
  await page.getByRole('link', REVIEW_LINK).click();
  await expect(page).toHaveURL(
    (url) =>
      url.pathname === `${assetPath}/activity_feed/tasks` &&
      url.searchParams.get('taskId') === taskId
  );
};

export const selectedRegistryReview = async (page: Page) => {
  const panel = page.getByTestId('task-detail-panel');
  await expect(panel.getByTestId('task-type-badge')).toBeVisible();

  return panel;
};
