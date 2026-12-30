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
import { TableClass } from '../../support/entity/TableClass';
import {
  getDefaultAdminAPIContext,
  redirectToHomePage,
} from '../../utils/common';
import {
  connectEdgeBetweenNodesViaAPI,
  openImpactAnalysisTab,
  visitLineageTab,
} from '../../utils/lineage';
import { test } from '../fixtures/pages';

const PII_TAG = 'PII.Sensitive';

// The journey a hover card adds to a page: from an asset named on one page,
// through its card, to the page of something the asset is tagged with.
test.describe('Hover card links', () => {
  const upstream = new TableClass();
  const downstream = new TableClass();

  test.beforeAll(async ({ browser }) => {
    const { apiContext, afterAction } = await getDefaultAdminAPIContext(
      browser
    );

    await Promise.all([
      upstream.create(apiContext),
      downstream.create(apiContext),
    ]);
    await downstream.patch({
      apiContext,
      patchData: [
        {
          op: 'add',
          path: '/tags/0',
          value: {
            tagFQN: PII_TAG,
            source: 'Classification',
            labelType: 'Manual',
            state: 'Confirmed',
          },
        },
      ],
    });
    await connectEdgeBetweenNodesViaAPI(
      apiContext,
      { id: upstream.entityResponseData.id, type: 'table' },
      { id: downstream.entityResponseData.id, type: 'table' }
    );
    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await getDefaultAdminAPIContext(
      browser
    );
    await upstream.delete(apiContext);
    await downstream.delete(apiContext);
    await afterAction();
  });

  test('a tag chip in an asset hover card opens the tag page', async ({
    page,
  }) => {
    await redirectToHomePage(page);
    await upstream.visitEntityPage(page);
    await visitLineageTab(page);
    const lineageResponse = page.waitForResponse(
      '/api/v1/lineage/getLineageByEntityCount?*'
    );
    await openImpactAnalysisTab(page);
    await lineageResponse;

    await page
      .getByTestId('lineage-card-table')
      .getByRole('link', { name: downstream.entityResponseData.displayName })
      .hover();

    const card = page.getByTestId('context-card');
    const tagChip = card.getByRole('link', { name: PII_TAG });

    await expect(tagChip).toHaveAttribute('href', `/tag/${PII_TAG}`);

    await tagChip.click();

    await expect(page).toHaveURL(new RegExp(`/tag/${PII_TAG}$`));
    await expect(card).toBeHidden();
    await expect(page.getByTestId('entity-header-name')).toContainText(
      'Sensitive'
    );
  });
});
