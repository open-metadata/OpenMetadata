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
import { expect } from '@playwright/test';
import { DashboardClass } from '../../support/entity/DashboardClass';
import { performAdminLogin } from '../../utils/admin';
import { toastNotification } from '../../utils/common';
import {
  openClassificationTagPicker,
  searchClassificationTagPicker,
} from '../../utils/entity';
import { test } from '../fixtures/pages';

const PICKED_TAG = 'PersonalData.Personal';
// The server sorts tags by FQN, so this one lands before PICKED_TAG.
const OTHER_WRITERS_TAG = 'PII.None';

const tagLabel = (tagFQN: string) => ({
  tagFQN,
  source: 'Classification',
  labelType: 'Manual',
  state: 'Confirmed',
});

test.describe('Tag save from a stale page', () => {
  const dashboard = new DashboardClass();

  test.beforeAll('Create a dashboard with one tag', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await dashboard.create(apiContext);
    await dashboard.patch({
      apiContext,
      patchData: [{ op: 'add', path: '/tags/0', value: tagLabel(PICKED_TAG) }],
    });
    await afterAction();
  });

  test.afterAll('Clean up', async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    await dashboard.delete(apiContext);
    await afterAction();
  });

  test("Data Steward removing a tag does not remove another writer's tag", async ({
    browser,
    dataStewardPage: page,
  }) => {
    const tags = page
      .getByTestId('KnowledgePanel.Tags')
      .getByTestId('tags-container');

    await dashboard.visitEntityPage(page);
    await expect(tags.getByTestId(`tag-${PICKED_TAG}`)).toBeVisible();

    await test.step('Another writer adds a tag that sorts first', async () => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      const { entity } = await dashboard.patch({
        apiContext,
        patchData: [
          { op: 'add', path: '/tags/0', value: tagLabel(OTHER_WRITERS_TAG) },
        ],
      });
      await afterAction();

      expect(entity).toMatchObject({
        tags: [{ tagFQN: OTHER_WRITERS_TAG }, { tagFQN: PICKED_TAG }],
      });
    });

    await test.step('The save from the stale page is refused', async () => {
      await openClassificationTagPicker(page, tags.getByTestId('edit-button'));
      const row = await searchClassificationTagPicker(page, PICKED_TAG);
      await row.click();

      const patchResponse = page.waitForResponse(
        (response) =>
          response.request().method() === 'PATCH' &&
          response.url().includes('/api/v1/dashboards/')
      );
      await page.getByTestId('update-btn').click();

      expect((await patchResponse).status()).toBe(400);
      await toastNotification(page, /This asset was changed elsewhere/);
    });

    await test.step('Both tags are still there after a reload', async () => {
      await dashboard.visitEntityPage(page);

      await expect(tags.getByTestId(`tag-${OTHER_WRITERS_TAG}`)).toBeVisible();
      await expect(tags.getByTestId(`tag-${PICKED_TAG}`)).toBeVisible();
    });
  });
});
