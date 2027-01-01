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
 * Two people and one article, against a real server: a Data Consumer suggests a block, the owner
 * accepts it, adds a picture from a file and publishes, and the consumer reads the result. What the
 * page shows in each state is covered by the browser tests in
 * `components/discovery/context-center/ArticlePage`.
 */

import { DOMAIN_TAGS } from '../../../constant/config';
import { expect, test } from '../../../support/fixtures/userPages';
import { okJson } from '../../../utils/apiResponse';
import { getDefaultAdminAPIContext, uuid } from '../../../utils/common';
import {
  deleteArticleByFqn,
  insertImageViaUpload,
} from '../../../utils/ContextCenterUtil';
import { enableAiAppMode } from '../../Utils/appMode';

test.describe(
  'An article in AI mode',
  { tag: ['@Features', DOMAIN_TAGS.DISCOVERY] },
  () => {
    const name = `pw_article_${uuid()}`;
    const url = `/context-center/articles/${name}`;

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await getDefaultAdminAPIContext(
        browser
      );
      await deleteArticleByFqn(apiContext, name);
      const { id } = await okJson<{ id: string }>(
        await apiContext.get('/api/v1/users/loggedInUser'),
        'Get the admin'
      );
      await okJson(
        await apiContext.post('/api/v1/contextCenter/pages', {
          data: {
            name,
            displayName: name,
            description: '<p>Refunds take five days.</p>',
            pageType: 'Article',
            page: { publicationDate: Date.now(), relatedArticles: [] },
            owners: [{ id, type: 'user' }],
          },
        }),
        `Create article ${name}`
      );
      await afterAction();
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await getDefaultAdminAPIContext(
        browser
      );
      await deleteArticleByFqn(apiContext, name);
      await afterAction();
    });

    test('a suggested block and an uploaded picture reach its readers', async ({
      adminPage,
      dataConsumerPage,
    }) => {
      const heading = `Exceptions ${uuid()}`;
      const picture = `flow_${uuid()}.png`;
      const headingIn = (page: typeof adminPage) =>
        page.getByTestId('article-body').getByRole('heading', {
          name: heading,
        });
      const pictureIn = (page: typeof adminPage) =>
        page.getByTestId('article-body').getByRole('img', { name: picture });

      await enableAiAppMode(dataConsumerPage);
      await enableAiAppMode(adminPage);

      await test.step('A Data Consumer suggests a block', async () => {
        await dataConsumerPage.goto(url);
        await dataConsumerPage.getByRole('button', { name: /^Mode: / }).click();
        await dataConsumerPage
          .getByRole('menuitemradio', { name: /^Suggesting/ })
          .click();
        await dataConsumerPage
          .getByRole('button', { name: /^Click to keep writing/ })
          .click();
        const newBlock = dataConsumerPage.getByTestId('new-block');

        await expect(newBlock.getByRole('textbox')).toBeFocused();

        await dataConsumerPage.keyboard.type('/small');
        await newBlock.getByRole('menuitem', { name: 'Small heading' }).click();
        await dataConsumerPage.keyboard.type(heading);
        await newBlock.getByRole('button', { name: 'Suggest' }).click();

        await expect(newBlock).toBeHidden();
        await expect(headingIn(dataConsumerPage)).toBeVisible();
      });

      // ArticleReviewerWorkflow.spec.ts runs a page workflow on the same server. It excludes this
      // article, but the status picker is hidden while any workflow exists for the type.
      await adminPage.route(
        '**/api/v1/metadata/types/lifecycleStages?*',
        async (route) => {
          const response = await route.fetch();
          const stages = await okJson<{
            entityTypes: { stageWorkflows: string[] }[];
          }>(response, 'Get the lifecycle stages');
          await route.fulfill({
            response,
            json: {
              ...stages,
              entityTypes: stages.entityTypes.map((type) => ({
                ...type,
                stageWorkflows: [],
              })),
            },
          });
        }
      );

      await test.step('Its owner accepts it, adds a picture and publishes', async () => {
        await adminPage.goto(url);
        const suggested = adminPage.getByRole('group', { name: 'New block' });
        await suggested.getByRole('button', { name: 'Accept' }).click();

        await expect(suggested).toBeHidden();
        await expect(headingIn(adminPage)).toBeVisible();

        await adminPage
          .getByRole('button', { name: /^Click to keep writing/ })
          .click();
        await insertImageViaUpload(adminPage, picture);

        await expect(pictureIn(adminPage)).toBeVisible();

        await adminPage.getByTestId('publish-article').click();

        await expect(adminPage.getByTestId('publish-article')).toBeHidden();
      });

      await test.step('The consumer reads both after a reload', async () => {
        await dataConsumerPage.reload();

        await expect(headingIn(dataConsumerPage)).toBeVisible();
        await expect(pictureIn(dataConsumerPage)).toBeVisible();
      });

      await test.step('The status an admin sets stays', async () => {
        const status = adminPage
          .getByTestId('article-status')
          .getByRole('combobox', { name: 'Status' });

        await expect(status).toHaveValue('Approved');

        await status.selectOption('Deprecated');

        await expect(status).toHaveValue('Deprecated');

        await dataConsumerPage.reload();

        await expect(
          dataConsumerPage.getByTestId('article-status')
        ).toContainText('Deprecated');
      });
    });
  }
);
