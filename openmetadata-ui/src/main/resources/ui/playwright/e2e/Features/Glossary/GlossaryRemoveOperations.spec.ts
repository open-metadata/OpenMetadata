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
import { migratedTo } from '../../../constant/migration';
import test, { expect } from '@playwright/test';
import { SidebarItem } from '../../../constant/sidebar';
import { EntityTypeEndpoint } from '../../../support/entity/Entity.interface';
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import { UserClass } from '../../../support/user/UserClass';
import { getApiContext, redirectToHomePage } from '../../../utils/common';
import {
  addMultiOwner,
  assignTag,
  escapeESReservedCharacters,
  openClassificationTagPicker,
  removeTag,
  waitForAllLoadersToDisappear,
} from '../../../utils/entity';
import {
  removeReviewer,
  selectActiveGlossary,
  selectActiveGlossaryTerm,
} from '../../../utils/glossary';
import { sidebarClick } from '../../../utils/sidebar';

test.use({
  storageState: 'playwright/.auth/admin.json',
});

test.describe('Glossary Remove Operations', () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test(
    'should add and remove owner from glossary',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryPageBasics.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const user = new UserClass();
      const glossary = new Glossary();

      try {
        await user.create(apiContext);
        await glossary.create(apiContext);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.responseData.displayName);

        // Add owner
        await addMultiOwner({
          page,
          ownerNames: [user.getUserDisplayName()],
          activatorBtnDataTestId: 'add-owner',
          resultTestId: 'glossary-right-panel-owner-link',
          endpoint: EntityTypeEndpoint.Glossary,
          isSelectableInsideForm: false,
          type: 'Users',
        });

        // Verify owner is added
        await expect(
          page
            .getByTestId('glossary-right-panel-owner-link')
            .getByTestId(user.getUserDisplayName())
        ).toBeVisible();

        // Remove owner - click the owner link to edit
        await page
          .getByTestId('glossary-right-panel-owner-link')
          .getByTestId('edit-owner')
          .click();
        await waitForAllLoadersToDisappear(page);

        const patchResponse = page.waitForResponse('/api/v1/glossaries/*');
        await page.click('[data-testid="clear-all-button"]');
        await page.click('[data-testid="selectable-list-update-btn"]');
        await patchResponse;

        // Verify owner is removed - Add button should be visible again
        await expect(page.getByTestId('add-owner')).toBeVisible();
      } finally {
        await glossary.delete(apiContext);
        await user.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should add and remove reviewer from glossary',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryPageBasics.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const user = new UserClass();
      const glossary = new Glossary();

      try {
        await user.create(apiContext);
        await glossary.create(apiContext);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.responseData.displayName);

        // Add reviewer using the Add button
        await addMultiOwner({
          page,
          ownerNames: [user.getUserDisplayName()],
          activatorBtnDataTestId: 'Add',
          resultTestId: 'glossary-reviewer-name',
          endpoint: EntityTypeEndpoint.Glossary,
          type: 'Users',
        });

        // Verify reviewer is added
        await expect(
          page
            .getByTestId('glossary-reviewer-name')
            .getByText(user.getUserDisplayName())
        ).toBeVisible();

        // Remove reviewer
        await removeReviewer(page, EntityTypeEndpoint.Glossary);

        // Verify reviewer is removed (Add button is shown)
        await expect(
          page.getByTestId('glossary-reviewer').getByTestId('Add')
        ).toBeVisible();
      } finally {
        await glossary.delete(apiContext);
        await user.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should add and remove owner from glossary term',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryPageBasics.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const user = new UserClass();
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);

      try {
        await user.create(apiContext);
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.responseData.displayName);
        await selectActiveGlossaryTerm(
          page,
          glossaryTerm.responseData.displayName
        );

        // Add owner
        await addMultiOwner({
          page,
          ownerNames: [user.getUserDisplayName()],
          activatorBtnDataTestId: 'add-owner',
          resultTestId: 'glossary-right-panel-owner-link',
          endpoint: EntityTypeEndpoint.GlossaryTerm,
          isSelectableInsideForm: false,
          type: 'Users',
        });

        // Verify owner is added
        await expect(
          page
            .getByTestId('glossary-right-panel-owner-link')
            .getByTestId(user.getUserDisplayName())
        ).toBeVisible();

        // Remove owner - click the edit icon
        await page
          .getByTestId('glossary-right-panel-owner-link')
          .getByTestId('edit-owner')
          .click();
        await waitForAllLoadersToDisappear(page);

        const patchResponse = page.waitForResponse('/api/v1/glossaryTerms/*');
        await page.click('[data-testid="clear-all-button"]');
        await page.click('[data-testid="selectable-list-update-btn"]');
        await patchResponse;

        // Verify owner is removed - Add button should be visible again
        await expect(page.getByTestId('add-owner')).toBeVisible();
      } finally {
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await user.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should add and remove reviewer from glossary term',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryPageBasics.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const user = new UserClass();
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);

      try {
        await user.create(apiContext);
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.responseData.displayName);
        await selectActiveGlossaryTerm(
          page,
          glossaryTerm.responseData.displayName
        );

        // Add reviewer using Add button
        await addMultiOwner({
          page,
          ownerNames: [user.getUserDisplayName()],
          activatorBtnDataTestId: 'Add',
          resultTestId: 'glossary-reviewer-name',
          endpoint: EntityTypeEndpoint.GlossaryTerm,
          type: 'Users',
        });

        // Verify reviewer is added
        await expect(
          page
            .getByTestId('glossary-reviewer-name')
            .getByText(user.getUserDisplayName())
        ).toBeVisible();

        // Remove reviewer
        await removeReviewer(page, EntityTypeEndpoint.GlossaryTerm);

        // Verify reviewer is removed (Add button is shown)
        await expect(
          page.getByTestId('glossary-reviewer').getByTestId('Add')
        ).toBeVisible();
      } finally {
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await user.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should add and remove tags from glossary',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryPageBasics.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();

      try {
        await glossary.create(apiContext);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.responseData.displayName);

        const tagFqn = 'PersonalData.Personal';

        // Add tag to glossary
        await assignTag(
          page,
          'Personal',
          'Add',
          EntityTypeEndpoint.Glossary,
          'KnowledgePanel.Tags',
          tagFqn
        );

        // Verify tag is added
        await expect(
          page
            .getByTestId('KnowledgePanel.Tags')
            .getByTestId('tags-container')
            .getByTestId(`tag-${tagFqn}`)
        ).toBeVisible();

        await removeTag(page, [tagFqn]);

        // Verify tag is removed
        await expect(
          page
            .getByTestId('KnowledgePanel.Tags')
            .getByTestId('tags-container')
            .getByTestId(`tag-${tagFqn}`)
        ).not.toBeVisible();
      } finally {
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should add and remove tags from glossary term',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryPageBasics.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.responseData.displayName);
        await selectActiveGlossaryTerm(
          page,
          glossaryTerm.responseData.displayName
        );

        const tagFqn = 'PII.Sensitive';
        const tagName = 'Sensitive';

        // On glossary term page, tags are in the main content area, not KnowledgePanel
        await openClassificationTagPicker(
          page,
          page.getByTestId('tags-container').getByTestId('add-tag')
        );

        // Search and select tag
        const searchTags = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/search/query') &&
            response
              .url()
              .includes(encodeURIComponent(escapeESReservedCharacters(tagName)))
        );
        await page
          .getByTestId('classification-tag-picker-search')
          .fill(tagName);
        await searchTags;

        await page.getByTestId(`tree-node-${tagFqn}`).click();

        await page.getByTestId('update-btn').waitFor({ state: 'visible' });
        await expect(page.getByTestId('update-btn')).toBeEnabled();
        await page.getByTestId('update-btn').click();

        await expect(
          page.getByRole('heading', {
            name: 'Would you like to proceed with updating the tags?',
          })
        ).toBeVisible();

        const validateRes = page.waitForResponse('/api/v1/glossaryTerms/*');
        await page.getByRole('button', { name: 'Yes, confirm' }).click();
        await validateRes;

        // Verify tag is added
        await expect(
          page.getByTestId('tags-container').getByTestId(`tag-${tagFqn}`)
        ).toBeVisible();

        await openClassificationTagPicker(
          page,
          page.getByTestId('tags-container').getByTestId('edit-button')
        );

        const searchRemove = page.waitForResponse(
          (response) =>
            response.url().includes('/api/v1/search/query') &&
            response
              .url()
              .includes(encodeURIComponent(escapeESReservedCharacters(tagName)))
        );
        await page
          .getByTestId('classification-tag-picker-search')
          .fill(tagName);
        await searchRemove;

        await page.getByTestId(`tree-node-${tagFqn}`).click();

        await page.getByTestId('update-btn').waitFor({ state: 'visible' });
        await expect(page.getByTestId('update-btn')).toBeEnabled();
        await page.getByTestId('update-btn').click();

        await expect(
          page.getByRole('heading', {
            name: 'Would you like to proceed with updating the tags?',
          })
        ).toBeVisible();

        const patchRequest2 = page.waitForResponse('/api/v1/glossaryTerms/*');
        await page.getByRole('button', { name: 'Yes, confirm' }).click();
        await patchRequest2;

        // Verify tag is removed
        await expect(
          page.getByTestId('tags-container').getByTestId(`tag-${tagFqn}`)
        ).not.toBeVisible();
      } finally {
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );
});
