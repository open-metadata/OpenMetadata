/*
 *  Copyright 2025 Collate.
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
import { Domain } from '../../../support/domain/Domain';
import { expect, test } from '../../../support/fixtures/base';
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import { getApiContext, redirectToHomePage } from '../../../utils/common';
import { openDataProductDrawer } from '../../../utils/domain';
import {
  clickTreeNode,
  expandToGlossaryTermChildren,
  expectChecked,
} from '../../../utils/glossary';

test.use({ storageState: 'playwright/.auth/admin.json' });

test.describe('Glossary Mutual Exclusivity Feature - Data Product Tree', () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test.describe('Suite 3: Data Product Save Integration', () => {
    test('ME-T01: Apply single ME glossary term and save Data Product', async ({
      page,
    }) => {
      test.slow(); // drawer-settle + ES-indexing retries can each take up to 30 s
      const { apiContext, afterAction } = await getApiContext(page);
      const domain = new Domain();
      const glossary = new Glossary();
      const parentTerm = new GlossaryTerm(glossary);
      parentTerm.data.mutuallyExclusive = true;

      try {
        await domain.create(apiContext);
        await glossary.create(apiContext);
        await parentTerm.create(apiContext);

        const child = new GlossaryTerm(
          glossary,
          parentTerm.responseData.fullyQualifiedName,
          'SaveChild'
        );
        await child.create(apiContext);

        await redirectToHomePage(page);
        await openDataProductDrawer(page, domain);
        await expandToGlossaryTermChildren(
          page,
          glossary.responseData.displayName,
          parentTerm.responseData.displayName
        );

        const childId = child.responseData.fullyQualifiedName;
        await clickTreeNode(page, childId);
        await expectChecked(page, childId);

        await page.getByTestId('name').locator('input').click();

        const createResponse = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/dataProducts') &&
            response.request().method() === 'POST'
        );
        await page.getByTestId('save-btn').click();
        const response = await createResponse;
        const responseBody = await response.json();

        expect(responseBody.tags).toBeDefined();
        const glossaryTags = responseBody.tags.filter(
          (tag: { source: string }) => tag.source === 'Glossary'
        );
        expect(glossaryTags.length).toBeGreaterThan(0);
        expect(glossaryTags[0].tagFQN).toBe(
          child.responseData.fullyQualifiedName
        );

        await apiContext.delete(
          `/api/v1/dataProducts/name/${encodeURIComponent(
            responseBody.fullyQualifiedName
          )}?hardDelete=true`
        );
      } finally {
        await glossary.delete(apiContext);
        await domain.delete(apiContext);
        await afterAction();
      }
    });
  });
});
