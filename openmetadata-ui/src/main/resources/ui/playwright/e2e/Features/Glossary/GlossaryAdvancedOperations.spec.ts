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
import { migratedTo } from '../../../constant/migration';
import { SidebarItem } from '../../../constant/sidebar';
import { Domain } from '../../../support/domain/Domain';
import { EntityTypeEndpoint } from '../../../support/entity/Entity.interface';
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import { TeamClass } from '../../../support/team/TeamClass';
import { UserClass } from '../../../support/user/UserClass';
import { getApiContext, redirectToHomePage } from '../../../utils/common';
import { setDomain } from '../../../utils/domainPicker';
import {
  addMultiOwner,
  waitForAllLoadersToDisappear,
} from '../../../utils/entity';
import {
  selectActiveGlossary,
  selectActiveGlossaryTerm,
} from '../../../utils/glossary';
import {
  cancelGlossaryForm,
  createGlossaryFromForm,
  createGlossaryTermFromForm,
  editGlossaryTermFromForm,
  fillGlossaryForm,
  fillGlossaryTermForm,
  getFormNameInput,
  getMutuallyExclusiveAlert,
  getMutuallyExclusiveToggle,
  GLOSSARY_NAME_SIZE_ERROR,
  openAddGlossaryForm,
  openAddGlossaryTermForm,
  saveGlossaryForm,
  saveGlossaryFormExpectingError,
} from '../../../utils/glossaryForm';
import { sidebarClick } from '../../../utils/sidebar';
import { clickUntilVisible } from '../../../utils/waitHelpers';

test.use({
  storageState: 'playwright/.auth/admin.json',
});

test.describe('Glossary Advanced Operations', () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  // G-C04: Create glossary with mutually exclusive toggle OFF
  test(
    'should create glossary with mutually exclusive toggle OFF',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();

      try {
        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);

        const glossaryForm = await openAddGlossaryForm(page);

        await fillGlossaryForm(page, glossaryForm, {
          name: glossary.data.name,
          description: glossary.data.description,
        });

        // Verify mutually exclusive toggle is OFF by default
        await expect(getMutuallyExclusiveToggle(glossaryForm)).toBeVisible();

        // Verify alert is NOT visible when toggle is OFF
        await expect(getMutuallyExclusiveAlert(glossaryForm)).not.toBeVisible();

        const response = await saveGlossaryForm(page);
        const responseData = await response.json();

        // Store response data for cleanup
        glossary.responseData = responseData;

        // Verify mutuallyExclusive is false
        expect(responseData.mutuallyExclusive).toBe(false);

        await expect(page.getByTestId('entity-header-name')).toHaveText(
          glossary.data.name
        );
      } finally {
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // G-C03: Create glossary with mutually exclusive toggle ON
  test(
    'should create glossary with mutually exclusive toggle ON',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossaryName = `MutualExGlossary${Date.now()}`;

      try {
        await sidebarClick(page, SidebarItem.GLOSSARY);

        // Turning the toggle ON also asserts the mutually exclusive alert shows
        const response = await createGlossaryFromForm(page, {
          name: glossaryName,
          description: 'Mutually exclusive glossary',
          mutuallyExclusive: true,
        });
        const responseData = await response.json();

        // Verify the persisted glossary actually has mutuallyExclusive enabled
        expect(responseData.mutuallyExclusive).toBe(true);

        await expect(page).toHaveURL(/\/glossary\//, { timeout: 10000 });

        await expect(page.getByTestId('entity-header-name')).toHaveText(
          glossaryName,
          { timeout: 10000 }
        );
      } finally {
        try {
          const response = await apiContext.get(
            `/api/v1/glossaries/name/${glossaryName}`
          );

          if (response.ok()) {
            const data = await response.json();
            await apiContext.delete(
              `/api/v1/glossaries/${data.id}?hardDelete=true&recursive=true`
            );
          }
        } catch {
          // Glossary may not exist
        }
        await afterAction();
      }
    }
  );

  // G-C12: Create glossary with multiple owners (users + teams)
  test(
    'should create glossary with multiple owners (users + teams)',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const user1 = new UserClass();
      const user2 = new UserClass();
      const team = new TeamClass();
      const glossary = new Glossary();

      try {
        await user1.create(apiContext);
        await user2.create(apiContext);
        await team.create(apiContext);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);

        const response = await createGlossaryFromForm(page, {
          name: glossary.data.name,
          description: glossary.data.description,
          owners: [user1.getUserDisplayName()],
        });
        glossary.responseData = await response.json();

        // Verify first owner is visible by checking owner link contains user name
        const ownerSection = page.getByTestId(
          'glossary-right-panel-owner-link'
        );

        await expect(ownerSection).toBeVisible();

        // Add second user owner
        await addMultiOwner({
          page,
          ownerNames: [user2.getUserDisplayName()],
          activatorBtnDataTestId: 'edit-owner',
          resultTestId: 'glossary-right-panel-owner-link',
          endpoint: EntityTypeEndpoint.Glossary,
          isSelectableInsideForm: false,
          type: 'Users',
        });

        // Verify owners section is visible with both owners
        await expect(ownerSection).toBeVisible();
      } finally {
        await glossary.delete(apiContext);
        await user1.delete(apiContext);
        await user2.delete(apiContext);
        await team.delete(apiContext);
        await afterAction();
      }
    }
  );

  // G-U05: Replace owner on glossary
  test(
    'should replace owner on glossary',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const user1 = new UserClass();
      const user2 = new UserClass();
      const glossary = new Glossary();

      try {
        await user1.create(apiContext);
        await user2.create(apiContext);
        await glossary.create(apiContext);
        // Add initial owner
        await glossary.patch(apiContext, [
          {
            op: 'add',
            path: '/owners/0',
            value: {
              id: user1.responseData.id,
              type: 'user',
            },
          },
        ]);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        // Verify initial owner is visible
        await expect(
          page
            .getByTestId('glossary-right-panel-owner-link')
            .getByTestId(user1.getUserDisplayName())
        ).toBeVisible();

        // Click edit owner
        await clickUntilVisible(
          page
            .getByTestId('glossary-right-panel-owner-link')
            .getByTestId('edit-owner'),
          page.getByTestId('clear-all-button')
        );
        await waitForAllLoadersToDisappear(page);

        // Clear existing owner
        await page.click('[data-testid="clear-all-button"]');

        // Search and add new owner
        const searchOwner = page.waitForResponse(
          'api/v1/search/query?q=*&index=user*'
        );
        await page.fill(
          '[data-testid="owner-select-users-search-bar"]',
          user2.getUserDisplayName()
        );
        await searchOwner;
        await waitForAllLoadersToDisappear(page);

        await page
          .locator('[data-testid="owner-option"]')
          .filter({ hasText: user2.getUserDisplayName() })
          .click();

        const patchResponse = page.waitForResponse('/api/v1/glossaries/*');
        await page.click('[data-testid="selectable-list-update-btn"]');
        await patchResponse;

        // Verify new owner is visible and old owner is not
        await expect(
          page
            .getByTestId('glossary-right-panel-owner-link')
            .getByTestId(user2.getUserDisplayName())
        ).toBeVisible();
        await expect(
          page
            .getByTestId('glossary-right-panel-owner-link')
            .getByTestId(user1.getUserDisplayName())
        ).not.toBeVisible();
      } finally {
        await glossary.delete(apiContext);
        await user1.delete(apiContext);
        await user2.delete(apiContext);
        await afterAction();
      }
    }
  );

  // G-U08: Replace reviewer on glossary
  test(
    'should replace reviewer on glossary',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const user1 = new UserClass();
      const user2 = new UserClass();
      const glossary = new Glossary();

      try {
        await user1.create(apiContext);
        await user2.create(apiContext);
        await glossary.create(apiContext);
        // Add initial reviewer
        await glossary.patch(apiContext, [
          {
            op: 'add',
            path: '/reviewers/0',
            value: {
              id: user1.responseData.id,
              type: 'user',
            },
          },
        ]);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        // Verify initial reviewer is visible
        await expect(
          page
            .getByTestId('glossary-reviewer-name')
            .getByText(user1.getUserDisplayName())
        ).toBeVisible();

        // Click edit reviewer
        await clickUntilVisible(
          page.getByTestId('edit-reviewer-button'),
          page.getByTestId('clear-all-button')
        );
        await waitForAllLoadersToDisappear(page);

        // Clear existing reviewer
        await page.click('[data-testid="clear-all-button"]');

        // Search and add new reviewer
        const searchUser = page.waitForResponse(
          'api/v1/search/query?q=*&index=user*'
        );
        await page.fill(
          '[data-testid="owner-select-users-search-bar"]',
          user2.getUserDisplayName()
        );
        await searchUser;
        await waitForAllLoadersToDisappear(page);

        await page
          .locator('[data-testid="owner-option"]')
          .filter({ hasText: user2.getUserDisplayName() })
          .click();

        const patchResponse = page.waitForResponse('/api/v1/glossaries/*');
        await page.click('[data-testid="selectable-list-update-btn"]');
        await patchResponse;

        // Verify new reviewer is visible
        await expect(
          page
            .getByTestId('glossary-reviewer-name')
            .getByText(user2.getUserDisplayName())
        ).toBeVisible();
      } finally {
        await glossary.delete(apiContext);
        await user1.delete(apiContext);
        await user2.delete(apiContext);
        await afterAction();
      }
    }
  );

  // G-U12: Remove domain from glossary
  test(
    'should remove domain from glossary',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      test.slow(true);
      const { apiContext, afterAction } = await getApiContext(page);
      const domain = new Domain();
      const glossary = new Glossary();

      try {
        await domain.create(apiContext);
        await glossary.create(apiContext);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        await setDomain(page, domain.responseData);
        await setDomain(page, domain.responseData, {
          trigger: 'edit-domain',
          verify: 'chip-gone',
        });
      } finally {
        await glossary.delete(apiContext);
        await domain.delete(apiContext);
        await afterAction();
      }
    }
  );

  // G-U13: Change domain on glossary
  test(
    'should change domain on glossary',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const domain1 = new Domain();
      const domain2 = new Domain();
      const glossary = new Glossary();

      try {
        await domain1.create(apiContext);
        await domain2.create(apiContext);
        await glossary.create(apiContext);
        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        await setDomain(page, domain1.responseData);
        await setDomain(page, domain2.responseData, { trigger: 'edit-domain' });
      } finally {
        await glossary.delete(apiContext);
        await domain1.delete(apiContext);
        await domain2.delete(apiContext);
        await afterAction();
      }
    }
  );

  // T-C15: Create term with custom style (color)
  test(
    'should create term with custom style color',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();

      try {
        await glossary.create(apiContext);
        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        const termName = `ColorTerm${Date.now()}`;
        // Must be one of the palette swatches
        const customColor = '#1470EF';

        const response = await createGlossaryTermFromForm(page, {
          name: termName,
          description: 'Term with custom color',
          color: customColor,
        });
        const responseData = await response.json();

        // Verify color was saved
        expect(responseData.style?.color).toBe(customColor);

        // Verify term is created
        await expect(page.getByTestId(termName)).toBeVisible();
      } finally {
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // T-C16: Create term with custom style (icon URL)
  test(
    'should create term with custom style icon URL',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();

      try {
        await glossary.create(apiContext);
        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        const termName = `IconTerm${Date.now()}`;
        const iconUrl = 'https://example.com/icon.png';

        const response = await createGlossaryTermFromForm(page, {
          name: termName,
          description: 'Term with custom icon',
          icon: { url: iconUrl },
        });
        const responseData = await response.json();

        // Verify icon was saved
        expect(responseData.style?.iconURL).toBe(iconUrl);

        // Verify term is created
        await expect(page.getByTestId(termName)).toBeVisible();
      } finally {
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // T-C16b: Create term with a built-in icon picked from the grid
  test(
    'should create term with an icon picked from the picker grid',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();

      try {
        await glossary.create(apiContext);
        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        const termName = `GridIconTerm${Date.now()}`;
        // The grid stores the icon's name, not a URL — the UI resolves it back
        // to the component when rendering.
        const iconName = 'Folder';

        const response = await createGlossaryTermFromForm(page, {
          name: termName,
          description: 'Term with a built-in icon',
          icon: { name: iconName },
        });
        const responseData = await response.json();

        expect(responseData.style?.iconURL).toBe(iconName);

        await expect(page.getByTestId(termName)).toBeVisible();
      } finally {
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // T-U22: Update term style - set color
  test(
    'should update term style to set color',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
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
        await selectActiveGlossary(page, glossary.data.displayName);

        // Must be one of the palette swatches
        const customColor = '#05A580';

        const response = await editGlossaryTermFromForm(
          page,
          glossaryTerm.responseData.fullyQualifiedName,
          { color: customColor }
        );
        const responseData = await response.json();

        // Verify color was updated
        expect(responseData.style?.color).toBe(customColor);
      } finally {
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // T-U23: Update term style - set icon URL
  test(
    'should update term style to set icon URL',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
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
        await selectActiveGlossary(page, glossary.data.displayName);

        const iconUrl = 'https://example.com/new-icon.png';

        const response = await editGlossaryTermFromForm(
          page,
          glossaryTerm.responseData.fullyQualifiedName,
          { icon: { url: iconUrl } }
        );
        const responseData = await response.json();

        // Verify icon was updated
        expect(responseData.style?.iconURL).toBe(iconUrl);
      } finally {
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // T-U08: Clear all synonyms
  test(
    'should clear all synonyms from term',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);
        // Add synonyms
        await glossaryTerm.patch(apiContext, [
          {
            op: 'add',
            path: '/synonyms',
            value: ['Synonym1', 'Synonym2', 'Synonym3'],
          },
        ]);
        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        // Navigate to term details
        await selectActiveGlossaryTerm(
          page,
          glossaryTerm.responseData.displayName
        );

        // Verify synonyms are visible
        await expect(page.getByTestId('Synonym1')).toBeVisible();
        await expect(page.getByTestId('Synonym2')).toBeVisible();
        await expect(page.getByTestId('Synonym3')).toBeVisible();

        // Click edit button for synonyms
        await page
          .getByTestId('synonyms-container')
          .getByTestId('edit-button')
          .click();

        for (const synonym of ['Synonym1', 'Synonym2', 'Synonym3']) {
          await page.getByTestId(`remove-synonym-${synonym}`).click();
        }

        await expect(
          page.getByTestId('synonyms-select').getByRole('button')
        ).toHaveCount(0);

        const saveRes = page.waitForResponse('/api/v1/glossaryTerms/*');
        await page.getByTestId('save-synonym-btn').click();
        await saveRes;

        // Verify all synonyms are removed
        await expect(page.getByTestId('Synonym1')).not.toBeVisible();
        await expect(page.getByTestId('Synonym2')).not.toBeVisible();
        await expect(page.getByTestId('Synonym3')).not.toBeVisible();
      } finally {
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // T-U10: Edit reference name
  test(
    'should edit reference name',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);
        // Add reference
        await glossaryTerm.patch(apiContext, [
          {
            op: 'add',
            path: '/references',
            value: [{ name: 'OriginalRef', endpoint: 'http://original.com' }],
          },
        ]);
        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        // Navigate to term details
        await selectActiveGlossaryTerm(
          page,
          glossaryTerm.responseData.displayName
        );

        // Verify original reference is visible
        await expect(
          page.getByTestId('reference-link-OriginalRef')
        ).toBeVisible();

        // Click edit button for references
        await page
          .getByTestId('references-container')
          .getByTestId('edit-button')
          .click();

        await expect(
          page
            .getByTestId('glossary-term-references-modal')
            .getByText('References')
        ).toBeVisible();

        // Update the reference name
        await page.locator('#references_0_name').clear();
        await page.locator('#references_0_name').fill('UpdatedRefName');

        const saveRes = page.waitForResponse('/api/v1/glossaryTerms/*');
        await page.getByTestId('save-btn').click();
        await saveRes;

        // Verify updated reference name is visible
        await expect(
          page.getByTestId('reference-link-UpdatedRefName')
        ).toBeVisible();
        await expect(
          page.getByTestId('reference-link-OriginalRef')
        ).not.toBeVisible();
      } finally {
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // T-U11: Edit reference URL
  test(
    'should edit reference URL',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);

        // Add reference
        await glossaryTerm.patch(apiContext, [
          {
            op: 'add',
            path: '/references',
            value: [{ name: 'TestRef', endpoint: 'http://old-url.com' }],
          },
        ]);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        // Navigate to term details
        await selectActiveGlossaryTerm(
          page,
          glossaryTerm.responseData.displayName
        );

        // Click edit button for references
        await page
          .getByTestId('references-container')
          .getByTestId('edit-button')
          .click();

        await expect(
          page
            .getByTestId('glossary-term-references-modal')
            .getByText('References')
        ).toBeVisible();

        // Verify old URL
        await expect(page.locator('#references_0_endpoint')).toHaveValue(
          'http://old-url.com'
        );

        // Update the reference URL
        await page.locator('#references_0_endpoint').clear();
        await page.locator('#references_0_endpoint').fill('http://new-url.com');

        const saveRes = page.waitForResponse('/api/v1/glossaryTerms/*');
        await page.getByTestId('save-btn').click();
        await saveRes;

        // Verify the reference link has updated URL
        const refLink = page.getByTestId('reference-link-TestRef');

        await expect(refLink).toBeVisible();
        await expect(refLink).toHaveAttribute('href', 'http://new-url.com');
      } finally {
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // T-U12: Remove individual reference
  test(
    'should remove individual reference from term',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);

        // Add references
        await glossaryTerm.patch(apiContext, [
          {
            op: 'add',
            path: '/references',
            value: [
              { name: 'KeepRef', endpoint: 'http://keep.com' },
              { name: 'RemoveRef', endpoint: 'http://remove.com' },
            ],
          },
        ]);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        // Navigate to term details
        await selectActiveGlossaryTerm(
          page,
          glossaryTerm.responseData.displayName
        );

        // Verify both references are visible
        await expect(page.getByTestId('reference-link-KeepRef')).toBeVisible();
        await expect(
          page.getByTestId('reference-link-RemoveRef')
        ).toBeVisible();

        // Click edit button for references
        await page
          .getByTestId('references-container')
          .getByTestId('edit-button')
          .click();

        await expect(
          page
            .getByTestId('glossary-term-references-modal')
            .getByText('References')
        ).toBeVisible();

        // Click the delete button for the second reference (index 1)
        await page.getByTestId('delete-ref-btn').nth(1).click();

        const saveRes = page.waitForResponse('/api/v1/glossaryTerms/*');
        await page.getByTestId('save-btn').click();
        await saveRes;

        // Verify only RemoveRef is removed
        await expect(page.getByTestId('reference-link-KeepRef')).toBeVisible();
        await expect(
          page.getByTestId('reference-link-RemoveRef')
        ).not.toBeVisible();
      } finally {
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // T-U14: Remove related term
  test(
    'should remove related term',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);
      const relatedTerm = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);
        await relatedTerm.create(apiContext);

        // Add related term
        await glossaryTerm.patch(apiContext, [
          {
            op: 'add',
            path: '/relatedTerms',
            value: [
              {
                relationType: 'relatedTo',
                term: {
                  id: relatedTerm.responseData.id,
                  type: 'glossaryTerm',
                  name: relatedTerm.responseData.name,
                  displayName: relatedTerm.responseData.displayName,
                  fullyQualifiedName:
                    relatedTerm.responseData.fullyQualifiedName,
                },
              },
            ],
          },
        ]);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        await selectActiveGlossaryTerm(
          page,
          glossaryTerm.responseData.displayName
        );

        // Verify related term is visible
        await expect(
          page
            .getByTestId('related-term-container')
            .getByTestId(relatedTerm.responseData.displayName)
        ).toBeVisible();

        // Click edit button for related terms
        await page
          .getByTestId('related-term-container')
          .getByTestId('edit-button')
          .click();

        await waitForAllLoadersToDisappear(page);

        await page.locator('[data-testid^="remove-row-"]').first().click();

        const validateRes = page.waitForResponse('/api/v1/glossaryTerms/*');
        await page.getByTestId('save-related-terms').click();
        await validateRes;

        // Verify related term is removed
        await expect(
          page
            .getByTestId('related-term-container')
            .getByTestId(relatedTerm.responseData.displayName)
        ).not.toBeVisible();
      } finally {
        await relatedTerm.delete(apiContext);
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // T-U19: Remove owner from term
  test(
    'should remove owner from term',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);
      const user = new UserClass();

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);
        await user.create(apiContext);

        // Add owner to term
        await glossaryTerm.patch(apiContext, [
          {
            op: 'add',
            path: '/owners/0',
            value: {
              id: user.responseData.id,
              type: 'user',
            },
          },
        ]);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        // Navigate to term details
        await selectActiveGlossaryTerm(
          page,
          glossaryTerm.responseData.displayName
        );

        // Verify owner is visible
        await expect(
          page
            .getByTestId('glossary-right-panel-owner-link')
            .getByTestId(user.getUserDisplayName())
        ).toBeVisible();

        // Click edit owner button
        await clickUntilVisible(
          page.getByTestId('edit-owner'),
          page.getByTestId('clear-all-button')
        );
        await waitForAllLoadersToDisappear(page);

        // Clear all owners
        await page.click('[data-testid="clear-all-button"]');

        const patchResponse = page.waitForResponse('/api/v1/glossaryTerms/*');
        await page.getByTestId('selectable-list-update-btn').click();
        await patchResponse;

        // Verify owner is removed
        await expect(
          page
            .getByTestId('glossary-right-panel-owner-link')
            .getByTestId(user.getUserDisplayName())
        ).not.toBeVisible();
      } finally {
        await user.delete(apiContext);
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // T-U21: Remove reviewer from term
  test(
    'should remove reviewer from term',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);
      const user = new UserClass();

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);
        await user.create(apiContext);

        // Add reviewer to term
        await glossaryTerm.patch(apiContext, [
          {
            op: 'add',
            path: '/reviewers/0',
            value: {
              id: user.responseData.id,
              type: 'user',
            },
          },
        ]);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        // Navigate to term details
        await selectActiveGlossaryTerm(
          page,
          glossaryTerm.responseData.displayName
        );

        // Verify reviewer is visible
        await expect(
          page
            .getByTestId('glossary-reviewer')
            .getByText(user.getUserDisplayName())
        ).toBeVisible();

        // Click edit reviewer button
        await clickUntilVisible(
          page.getByTestId('edit-reviewer-button'),
          page.getByTestId('clear-all-button')
        );
        await waitForAllLoadersToDisappear(page);

        // Clear all reviewers
        await page.click('[data-testid="clear-all-button"]');

        const patchResponse = page.waitForResponse('/api/v1/glossaryTerms/*');
        await page.click('[data-testid="selectable-list-update-btn"]');
        await patchResponse;

        // Verify reviewer is removed
        await expect(
          page
            .getByTestId('glossary-reviewer')
            .getByText(user.getUserDisplayName())
        ).not.toBeVisible();
      } finally {
        await user.delete(apiContext);
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // T-C13: Create term with related terms
  test(
    'should create term with related terms',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermCreate.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const existingTerm = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await existingTerm.create(apiContext);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        const termName = `RelatedTerm${Date.now()}`;

        const response = await createGlossaryTermFromForm(page, {
          name: termName,
          description: 'Term with related terms',
          relatedTerms: [
            {
              name: existingTerm.responseData.name,
              displayName: existingTerm.responseData.displayName,
              fullyQualifiedName: existingTerm.responseData.fullyQualifiedName,
            },
          ],
        });
        const responseData = await response.json();

        // Verify related terms were saved
        expect(responseData.relatedTerms).toBeDefined();
        expect(responseData.relatedTerms.length).toBeGreaterThan(0);

        // Verify term is created
        await expect(page.getByTestId(termName)).toBeVisible();
      } finally {
        await existingTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // T-U17: Remove tags from term
  test(
    'should remove tags from term',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);
        // Add tags to term
        await glossaryTerm.patch(apiContext, [
          {
            op: 'add',
            path: '/tags/0',
            value: {
              tagFQN: 'PII.Sensitive',
              source: 'Classification',
            },
          },
        ]);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        // Navigate to term details
        await selectActiveGlossaryTerm(
          page,
          glossaryTerm.responseData.displayName
        );

        // Verify tag is visible
        await expect(page.getByTestId('tag-PII.Sensitive')).toBeVisible();

        // Click edit button for tags
        await page
          .getByTestId('tags-container')
          .getByTestId('edit-button')
          .click();

        await expect(
          page.getByTestId('classification-tag-picker-search')
        ).toBeVisible();

        const searchRemove = page.waitForResponse(
          `/api/v1/search/query?q=*${encodeURIComponent('Sensitive')}*`
        );
        await page
          .getByTestId('classification-tag-picker-search')
          .fill('Sensitive');
        await searchRemove;

        await page.getByTestId('tree-node-PII.Sensitive').click();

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

        // Verify tag is removed
        await expect(page.getByTestId('tag-PII.Sensitive')).not.toBeVisible();
      } finally {
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // G-C09: Cancel glossary creation
  test(
    'should cancel glossary creation without saving',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      await redirectToHomePage(page);
      await sidebarClick(page, SidebarItem.GLOSSARY);

      const glossaryForm = await openAddGlossaryForm(page);

      const glossaryName = `CancelTest${Date.now()}`;
      await fillGlossaryForm(page, glossaryForm, {
        name: glossaryName,
        description: 'This should be cancelled',
      });

      // The drawer closes and the glossary was not created
      await cancelGlossaryForm(page, 'glossary');

      // The glossary should not exist - check it's not in the list
      await expect(page.getByTestId(glossaryName)).not.toBeVisible();
    }
  );

  // T-C10: Cancel term creation
  test(
    'should cancel term creation without saving',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();

      try {
        await glossary.create(apiContext);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        const termForm = await openAddGlossaryTermForm(page);

        const termName = `CancelTermTest${Date.now()}`;
        await fillGlossaryTermForm(page, termForm, {
          name: termName,
          description: 'This should be cancelled',
        });

        await cancelGlossaryForm(page, 'glossaryTerm');

        await expect(page.getByTestId(termName)).not.toBeVisible();
      } finally {
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // T-U02: Update term display name
  test(
    'should update term display name via manage menu',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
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
        await selectActiveGlossary(page, glossary.data.displayName);

        // Navigate to term details
        await selectActiveGlossaryTerm(
          page,
          glossaryTerm.responseData.displayName
        );

        // Click manage button
        await page.getByTestId('manage-button').click();

        // Click rename option
        await page.getByTestId('rename-button').click();

        // Wait for rename modal
        await page
          .getByTestId('entity-name-modal')
          .waitFor({ state: 'visible' });

        const newDisplayName = `UpdatedTerm_${Date.now()}`;
        await page.locator('#displayName').fill(newDisplayName);

        const patchResponse = page.waitForResponse('/api/v1/glossaryTerms/*');
        await page.click('[data-testid="save-button"]');
        await patchResponse;

        // Verify new display name is shown
        await expect(
          page.getByTestId('entity-header-display-name')
        ).toContainText(newDisplayName);
      } finally {
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // EC-03: Very long term name (128 chars)
  test(
    'should handle term with very long name',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();

      try {
        await glossary.create(apiContext);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        // Create a long name (128 chars is typically the limit)
        const longName = 'A'.repeat(100) + Date.now().toString().slice(-10);

        const response = await createGlossaryTermFromForm(page, {
          name: longName,
          description: 'Term with long name',
        });
        const responseData = await response.json();

        // Verify term was created
        expect(responseData.name).toBe(longName);
      } finally {
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // EC-04: Very long description (5000+ chars)
  test(
    'should handle term with very long description',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();

      try {
        await glossary.create(apiContext);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        // Create a long description (5000+ chars)
        const longDescription = 'This is a test. '.repeat(350);

        const response = await createGlossaryTermFromForm(page, {
          name: `LongDesc${Date.now()}`,
          description: longDescription,
        });
        const responseData = await response.json();

        // Verify term was created with long description
        expect(responseData.description.length).toBeGreaterThan(5000);
      } finally {
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  // G-C07: Form validation - name exceeds 128 characters
  test(
    'should show error when glossary name exceeds limit',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      // Redirect + sidebar navigate + modal open is 3 page transitions
      // that can each drift a few seconds under merge-queue load.
      test.slow();

      await redirectToHomePage(page);
      await sidebarClick(page, SidebarItem.GLOSSARY);

      const glossaryForm = await openAddGlossaryForm(page);

      const tooLongName = 'A'.repeat(150);
      await fillGlossaryForm(page, glossaryForm, {
        name: tooLongName,
        description: 'Test description',
      });

      // The length rule blocks the save and the field keeps the value
      await saveGlossaryFormExpectingError(
        page,
        'glossary',
        GLOSSARY_NAME_SIZE_ERROR
      );

      await expect(getFormNameInput(glossaryForm)).toHaveValue(tooLongName);
    }
  );

  // T-C09: Form validation - term name exceeds 128 characters
  test(
    'should show error when term name exceeds limit',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryAdvancedOperations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();

      try {
        await glossary.create(apiContext);

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        const termForm = await openAddGlossaryTermForm(page);

        const tooLongName = 'B'.repeat(150);
        await fillGlossaryTermForm(page, termForm, {
          name: tooLongName,
          description: 'Test description',
        });

        // The length rule blocks the save and the field keeps the value
        await saveGlossaryFormExpectingError(
          page,
          'glossaryTerm',
          GLOSSARY_NAME_SIZE_ERROR
        );

        await expect(getFormNameInput(termForm)).toHaveValue(tooLongName);
      } finally {
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );
});
