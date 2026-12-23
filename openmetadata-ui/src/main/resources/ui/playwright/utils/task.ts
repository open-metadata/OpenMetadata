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
import { expect, Page } from '@playwright/test';

export type TaskDetails = {
  term: string;
  assignee?: string;
  tag?: string;
  description?: string;
  oldDescription?: string;
  columnName?: string;
};

export const TASK_OPEN_FETCH_LINK = '/api/v1/tasks**';

export const getTaskDisplayId = (taskId: string) => {
  expect(taskId).toMatch(/^TASK-\d+$/);

  return `#${Number(taskId.replace('TASK-', ''))}`;
};

const isTaskCreateRequest = (url: string) =>
  /\/api\/v1\/tasks(?:\?|$)/.test(url) &&
  !url.includes('/resolve') &&
  !url.includes('/close') &&
  !url.includes('/comments');

export const waitForTaskListResponse = (page: Page) =>
  page.waitForResponse(
    (response) =>
      response.request().method() === 'GET' &&
      (response.url().includes('/api/v1/tasks?') ||
        response.url().includes('/api/v1/tasks/assigned') ||
        response.url().includes('/api/v1/tasks/owned') ||
        response.url().includes('/api/v1/tasks/created'))
  );

export const waitForTaskCountResponse = (page: Page) =>
  page.waitForResponse(
    (response) =>
      response.request().method() === 'GET' &&
      response.url().includes('/api/v1/tasks/count')
  );

export const waitForTaskCreateResponse = (page: Page) =>
  page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      isTaskCreateRequest(response.url())
  );

export const waitForTaskResolveResponse = (page: Page) =>
  page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      /\/api\/v1\/tasks\/[^/]+\/resolve(?:\?|$)/.test(response.url())
  );

export const waitForTaskActionResponse = (page: Page) =>
  page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      /\/api\/v1\/tasks\/[^/]+\/(resolve|close)(?:\?|$)/.test(response.url())
  );

export const waitForTaskCommentResponse = (page: Page) =>
  page.waitForResponse(
    (response) =>
      ['POST', 'PATCH', 'DELETE'].includes(response.request().method()) &&
      /\/api\/v1\/tasks\/[^/]+\/comments(?:\/[^/]+)?(?:\?|$)/.test(
        response.url()
      )
  );
