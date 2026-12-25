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
 * Writing an article from the Context Center menu against a real server. What the menu and the
 * lists render for a given state is covered by the browser tests in
 * `components/discovery/context-center/ContextCenterMenu` and `pages/ContextCenterPage`; this
 * proves that the menu, the folder's list and the search index agree after a reload, and that the
 * text people read is the one that was published.
 */

import { DOMAIN_TAGS } from '../../../constant/config';
import { expect, test } from '../../../support/fixtures/userPages';
import { getDefaultAdminAPIContext, uuid } from '../../../utils/common';
import {
  createArticleFromButton,
  deleteArticleByFqn,
} from '../../../utils/ContextCenterUtil';
import { waitForSearchIndexed } from '../../../utils/polling';
import { enableAiAppMode } from '../../Utils/appMode';

const PAGE_INDEX = 'page';

test.describe(
  'Context Center menu in AI mode',
  { tag: ['@Features', DOMAIN_TAGS.DISCOVERY] },
  () => {
    const folderName = `pw_folder_${uuid()}`;

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await getDefaultAdminAPIContext(
        browser
      );
      await deleteArticleByFqn(apiContext, folderName);
      await afterAction();
    });

    test('an article written and published in a menu folder is there after a reload', async ({
      adminPage: page,
      browser,
    }) => {
      const articleTitle = `pw article ${uuid()}`;
      const text = `Refunds take five days ${uuid()}`;
      const articleText = page.getByTestId('article-body');
      const folderList = `/context-center/articles?folder=${folderName}`;
      const folderRow = page.getByTestId(`menu-page-${folderName}`);
      const articleRow = page.getByTestId(`menu-page-${articleTitle}`);
      const { apiContext, afterAction } = await getDefaultAdminAPIContext(
        browser
      );

      await enableAiAppMode(page);

      await test.step('Create a folder from the menu', async () => {
        await page.goto('/context-center/articles');
        await page.getByTestId('ask-sub-panel-item-articles').hover();
        await page.getByTestId('menu-articles-add').click();
        await page.getByTestId('menu-articles-add-new-folder').click();
        await page
          .getByTestId('folder-name-input')
          .getByRole('textbox')
          .fill(folderName);
        await page.getByTestId('create-folder-btn').click();

        await expect(page.getByTestId('create-folder-btn')).toBeHidden();

        await waitForSearchIndexed(apiContext, folderName, PAGE_INDEX);
      });

      await test.step('Write an article in the folder and publish it', async () => {
        await page.goto(folderList);
        await createArticleFromButton(page);
        await page.getByTestId('article-template-blank').click();
        await page.getByTestId('article-title').fill(articleTitle);
        await articleText.click();
        await page.keyboard.type(text);
        await page.getByTestId('publish-article').click();

        await expect(page.getByTestId('publish-article')).toBeHidden();

        await expect(articleRow).toBeVisible();

        // Indexed under its title means the server has saved it.
        await waitForSearchIndexed(apiContext, articleTitle, PAGE_INDEX, {
          matchBy: 'nameOrDisplayName',
        });
      });

      await test.step('The menu opens down to it after a reload', async () => {
        await page.reload();

        await expect(folderRow).toBeVisible();
        await expect(articleRow).toBeVisible();
        await expect(articleText).toHaveText(text);
      });

      await test.step('The folder lists it', async () => {
        await page.goto(folderList);
        const listing = page.getByTestId('knowledge-page-listing');

        await expect(listing.getByTestId('knowledge-card-title')).toHaveText(
          articleTitle
        );
        await expect(listing.getByTestId('folder-name')).toHaveText(folderName);
      });

      await afterAction();
    });
  }
);
