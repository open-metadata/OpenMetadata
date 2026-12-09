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
import { SidebarItem } from '../constant/sidebar';
import { redirectToHomePage } from './common';
import { waitForAllLoadersToDisappear } from './entity';
import { sidebarClick } from './sidebar';

export const navigateToMarketplace = async (page: Page) => {
  await redirectToHomePage(page);
  await sidebarClick(page, SidebarItem.DATA_MARKETPLACE);
  await waitForAllLoadersToDisappear(page);
};

/**
 * `name` is worth setting whenever a test asserts the order announcements come
 * back in: the list endpoint sorts by `name`, and when the caller omits one the
 * server generates `announcement-<uuid>` — so the order is a random UUID sort,
 * not creation order.
 */
export const createAnnouncementViaApi = async (
  apiContext: APIRequestContext,
  entityLink: string,
  message: string,
  description: string,
  name?: string
) => {
  const startTime = Date.now();
  const endTime = startTime + 86400 * 1000;
  const response = await apiContext.post('/api/v1/announcements', {
    data: {
      ...(name ? { name } : {}),
      displayName: message,
      description,
      entityLink,
      startTime,
      endTime,
    },
  });
  expect(response.ok()).toBeTruthy();

  return response.json();
};

export const deleteAnnouncementViaApi = async (
  apiContext: APIRequestContext,
  announcementId: string
) => {
  await apiContext.delete(`/api/v1/announcements/${announcementId}`);
};
