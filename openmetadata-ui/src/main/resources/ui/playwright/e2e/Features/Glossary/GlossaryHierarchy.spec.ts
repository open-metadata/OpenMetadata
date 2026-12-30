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
import test, { expect } from '@playwright/test';
import { SidebarItem } from '../../../constant/sidebar';
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import { getApiContext, redirectToHomePage } from '../../../utils/common';
import { waitForAllLoadersToDisappear } from '../../../utils/entity';
import {
  changeTermHierarchyFromModal,
  confirmationDragAndDropGlossary,
  dragAndDropTerm,
  performExpandAll,
  selectActiveGlossary,
  selectActiveGlossaryTerm,
} from '../../../utils/glossary';
import { sidebarClick } from '../../../utils/sidebar';

test.use({
  storageState: 'playwright/.auth/admin.json',
});

test.describe('Glossary Hierarchy', () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  // H-M03: Move term to root of current glossary
  test('should move nested term to root level of same glossary', async ({
    page,
  }) => {
    test.slow(true);
    const { apiContext, afterAction } = await getApiContext(page);
    const glossary = new Glossary();
    const parentTerm = new GlossaryTerm(glossary);
    const childTerm = new GlossaryTerm(glossary);

    try {
      await glossary.create(apiContext);
      await parentTerm.create(apiContext);
      // Create child term under parent
      childTerm.data.parent = parentTerm.responseData.fullyQualifiedName;
      await childTerm.create(apiContext);

      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary.data.displayName);
      await performExpandAll(page);
      await selectActiveGlossaryTerm(page, childTerm.data.displayName);

      await changeTermHierarchyFromModal(
        page,
        glossary.responseData.displayName,
        glossary.responseData.fullyQualifiedName
      );

      // moveAsync is async — poll until the backend clears the term's parent.
      await expect
        .poll(
          async () => {
            const res = await apiContext.get(
              `/api/v1/glossaryTerms/${childTerm.responseData.id}`
            );
            if (!res.ok()) {
              return true; // keep retrying on transient errors
            }
            const term = await res.json();

            return term.parent;
          },
          { timeout: 60_000, intervals: [1000, 2000, 5000] }
        )
        .toBeFalsy();

      // Refresh so cleanup deletes by the post-move FQN, not the stale one.
      const refreshed = await apiContext.get(
        `/api/v1/glossaryTerms/${childTerm.responseData.id}`
      );
      childTerm.responseData = await refreshed.json();

      // Verify term is now at root level (not nested under parent)
      await redirectToHomePage(page);
      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary.data.displayName);

      // The child term should now be visible at root level
      await expect(
        page.locator(`[data-row-key*="${childTerm.responseData.name}"]`)
      ).toBeVisible();
    } finally {
      await childTerm.delete(apiContext);
      await parentTerm.delete(apiContext);
      await glossary.delete(apiContext);
      await afterAction();
    }
  });

  // H-M03b: Drag nested term to top level (root) of same glossary
  test('should drag nested term to root level of same glossary', async ({
    page,
  }) => {
    const { apiContext, afterAction } = await getApiContext(page);
    const glossary = new Glossary();
    const parentTerm = new GlossaryTerm(glossary);
    const childTerm = new GlossaryTerm(glossary);

    try {
      await glossary.create(apiContext);
      await parentTerm.create(apiContext);
      childTerm.data.parent = parentTerm.responseData.fullyQualifiedName;
      await childTerm.create(apiContext);

      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary.data.displayName);
      await performExpandAll(page);

      await dragAndDropTerm(page, childTerm.data.displayName, 'Terms');
      await confirmationDragAndDropGlossary(
        page,
        childTerm.data.name,
        glossary.responseData.displayName,
        true
      );

      // The move is async — poll until the backend clears the term's parent.
      await expect
        .poll(
          async () => {
            const res = await apiContext.get(
              `/api/v1/glossaryTerms/${childTerm.responseData.id}?fields=parent`
            );
            if (!res.ok()) {
              return true; // keep retrying on transient errors
            }

            return (await res.json()).parent;
          },
          { timeout: 60_000, intervals: [1000, 2000, 5000] }
        )
        .toBeFalsy();

      const refreshed = await apiContext.get(
        `/api/v1/glossaryTerms/${childTerm.responseData.id}?fields=parent`
      );
      const refreshedTerm = await refreshed.json();
      childTerm.responseData = refreshedTerm;

      expect(refreshedTerm.parent).toBeUndefined();

      await redirectToHomePage(page);
      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary.data.displayName);

      await expect(
        page.locator(
          // FQNs quote their parts, so JSON.stringify gives a valid CSS string.
          `[data-row-key=${JSON.stringify(
            childTerm.responseData.fullyQualifiedName
          )}]`
        )
      ).toBeVisible();
    } finally {
      await childTerm.delete(apiContext);
      await parentTerm.delete(apiContext);
      await glossary.delete(apiContext);
      await afterAction();
    }
  });

  // H-M04: Move term to root of different glossary
  test('should move term to root of different glossary', async ({ page }) => {
    test.slow(true);
    const { apiContext, afterAction } = await getApiContext(page);
    const glossary1 = new Glossary();
    const glossary2 = new Glossary();
    const term1 = new GlossaryTerm(glossary1);
    const term2 = new GlossaryTerm(glossary2);

    try {
      await glossary1.create(apiContext);
      await glossary2.create(apiContext);
      await term1.create(apiContext);
      await term2.create(apiContext);

      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary1.data.displayName);
      await selectActiveGlossaryTerm(page, term1.data.displayName);
      await changeTermHierarchyFromModal(
        page,
        term2.responseData.displayName,
        glossary2.responseData.fullyQualifiedName
      );

      // moveAsync returns 200 immediately; the actual hierarchy change is
      // processed asynchronously. Poll until the term's glossary updates.
      await expect
        .poll(
          async () => {
            const res = await apiContext.get(
              `/api/v1/glossaryTerms/${term1.responseData.id}`
            );
            const term = await res.json();

            return term.glossary?.fullyQualifiedName;
          },
          { timeout: 60_000, intervals: [1000, 2000, 5000] }
        )
        .toBe(glossary2.responseData.fullyQualifiedName);

      // Verify term is now in glossary2
      await redirectToHomePage(page);
      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary2.data.displayName);

      await expect(
        page.getByTestId(term1.responseData.displayName)
      ).toBeVisible();
    } finally {
      await glossary1.delete(apiContext);
      await glossary2.delete(apiContext);
      await afterAction();
    }
  });

  // H-M05: Move term with children to different glossary
  test('should move term with children to different glossary', async ({
    page,
  }) => {
    test.slow(true);
    const { apiContext, afterAction } = await getApiContext(page);
    const glossary1 = new Glossary();
    const glossary2 = new Glossary();
    const parentTerm = new GlossaryTerm(glossary1);
    const childTerm = new GlossaryTerm(glossary1);
    const glossary2ChildTerm = new GlossaryTerm(glossary2);

    try {
      await glossary1.create(apiContext);
      await glossary2.create(apiContext);
      await parentTerm.create(apiContext);
      await glossary2ChildTerm.create(apiContext);
      // Create child under parent
      childTerm.data.parent = parentTerm.responseData.fullyQualifiedName;
      await childTerm.create(apiContext);

      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary1.data.displayName);
      await performExpandAll(page);

      // Navigate to parent term
      await page.getByTestId(parentTerm.responseData.displayName).click();

      // Move parent term (with child) to glossary2
      await changeTermHierarchyFromModal(
        page,
        glossary2ChildTerm.responseData.displayName,
        glossary2.responseData.fullyQualifiedName
      );
      await waitForAllLoadersToDisappear(page);

      // moveAsync returns 200 immediately; the actual hierarchy change is
      // processed asynchronously (change-event consumer, ~1 req/s).
      // Poll the API until the parent term's glossary field updates before
      // asserting the UI — otherwise the UI check races the async write.
      await expect
        .poll(
          async () => {
            const res = await apiContext.get(
              `/api/v1/glossaryTerms/${parentTerm.responseData.id}`
            );
            const term = await res.json();

            return term.glossary?.fullyQualifiedName;
          },
          { timeout: 60_000, intervals: [1000, 2000, 5000] }
        )
        .toBe(glossary2.responseData.fullyQualifiedName);

      // Verify parent and child are now in glossary2
      await redirectToHomePage(page);
      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary2.data.displayName);
      await performExpandAll(page);

      // Parent should be visible
      await expect(
        page.getByTestId(parentTerm.responseData.displayName)
      ).toBeVisible();

      // Child should also be moved (visible under parent)
      await expect(
        page.getByTestId(childTerm.responseData.displayName)
      ).toBeVisible();
    } finally {
      await glossary1.delete(apiContext);
      await glossary2.delete(apiContext);
      await afterAction();
    }
  });
});
