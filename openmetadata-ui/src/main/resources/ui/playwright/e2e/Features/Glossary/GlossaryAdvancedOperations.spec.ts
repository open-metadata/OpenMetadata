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
import { Domain } from '../../../support/domain/Domain';
import { EntityTypeEndpoint } from '../../../support/entity/Entity.interface';
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import { UserClass } from '../../../support/user/UserClass';
import { okJson } from '../../../utils/apiResponse';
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
  createGlossaryFromForm,
  createGlossaryTermFromForm,
  editGlossaryTermFromForm,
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

  // G-C03: Create glossary with mutually exclusive toggle ON
  test('should create glossary with mutually exclusive toggle ON', async ({
    page,
  }) => {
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
  });

  // G-C12: Create glossary with multiple owners. An owner list holds either
  // users or a single team, never both, so this covers two user owners.
  test('should create glossary with multiple owners (users + teams)', async ({
    page,
  }) => {
    const { apiContext, afterAction } = await getApiContext(page);
    const user1 = new UserClass();
    const user2 = new UserClass();
    const glossary = new Glossary();

    try {
      await user1.create(apiContext);
      await user2.create(apiContext);

      await redirectToHomePage(page);
      await sidebarClick(page, SidebarItem.GLOSSARY);

      const response = await createGlossaryFromForm(page, {
        name: glossary.data.name,
        description: glossary.data.description,
        owners: [user1.getUserDisplayName()],
      });
      glossary.responseData = await response.json();

      const ownerSection = page.getByTestId('glossary-right-panel-owner-link');

      await expect(
        ownerSection.getByTestId(user1.getUserDisplayName())
      ).toBeVisible();

      await addMultiOwner({
        page,
        ownerNames: [user2.getUserDisplayName()],
        activatorBtnDataTestId: 'edit-owner',
        resultTestId: 'glossary-right-panel-owner-link',
        endpoint: EntityTypeEndpoint.Glossary,
        isSelectableInsideForm: false,
        type: 'Users',
        clearAll: false,
      });

      await expect(
        ownerSection.getByTestId(user1.getUserDisplayName())
      ).toBeVisible();
      await expect(
        ownerSection.getByTestId(user2.getUserDisplayName())
      ).toBeVisible();

      await page.reload();

      await expect(
        ownerSection.getByTestId(user1.getUserDisplayName())
      ).toBeVisible();
      await expect(
        ownerSection.getByTestId(user2.getUserDisplayName())
      ).toBeVisible();
    } finally {
      await glossary.delete(apiContext);
      await user1.delete(apiContext);
      await user2.delete(apiContext);
      await afterAction();
    }
  });

  // G-U05: Replace owner on glossary
  test('should replace owner on glossary', async ({ page }) => {
    const { apiContext, afterAction } = await getApiContext(page);
    const user1 = new UserClass();
    const user2 = new UserClass();
    const glossary = new Glossary();

    try {
      await user1.create(apiContext);
      await user2.create(apiContext);
      await glossary.create(apiContext);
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

      const ownerLink = page.getByTestId('glossary-right-panel-owner-link');

      await expect(
        ownerLink.getByTestId(user1.getUserDisplayName())
      ).toBeVisible();

      await clickUntilVisible(
        ownerLink.getByTestId('edit-owner'),
        page.getByTestId('clear-all-button')
      );
      await waitForAllLoadersToDisappear(page);

      await page.getByTestId('clear-all-button').click();

      const searchOwner = page.waitForResponse(
        'api/v1/search/query?q=*&index=user*'
      );
      await page
        .getByTestId('owner-select-users-search-bar')
        .fill(user2.getUserDisplayName());
      await searchOwner;
      await waitForAllLoadersToDisappear(page);

      await page
        .getByTestId('owner-option')
        .filter({ hasText: user2.getUserDisplayName() })
        .click();

      const patchResponse = page.waitForResponse(
        (response) =>
          response
            .url()
            .includes(`/api/v1/glossaries/${glossary.responseData.id}`) &&
          response.request().method() === 'PATCH'
      );
      await page.getByTestId('selectable-list-update-btn').click();
      const response = await patchResponse;

      expect(response.status()).toBe(200);
      expect(
        (await response.json()).owners.map(({ id }: { id: string }) => id)
      ).toEqual([user2.responseData.id]);

      await page.reload();

      await expect(
        ownerLink.getByTestId(user2.getUserDisplayName())
      ).toBeVisible();
      await expect(
        ownerLink.getByTestId(user1.getUserDisplayName())
      ).not.toBeVisible();
    } finally {
      await glossary.delete(apiContext);
      await user1.delete(apiContext);
      await user2.delete(apiContext);
      await afterAction();
    }
  });

  // G-U12: Remove domain from glossary
  test('should remove domain from glossary', async ({ page }) => {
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
  });

  // G-U13: Change domain on glossary
  test('should change domain on glossary', async ({ page }) => {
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
  });

  // T-C15: Create term with custom style (color)
  test('should create term with custom style color', async ({ page }) => {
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
  });

  // T-C16b: Create term with a built-in icon picked from the grid
  test('should create term with an icon picked from the picker grid', async ({
    page,
  }) => {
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

      const stored = await okJson<{ style?: { iconURL?: string } }>(
        await apiContext.get(`/api/v1/glossaryTerms/${responseData.id}`),
        'Term created with a grid icon'
      );

      expect(stored.style?.iconURL).toBe(iconName);
    } finally {
      await glossary.delete(apiContext);
      await afterAction();
    }
  });

  // T-U22: Update term style - set color
  test('should update term style to set color', async ({ page }) => {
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
  });

  // T-U23: Update term style - set icon URL
  test('should update term style to set icon URL', async ({ page }) => {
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

      expect(response.status()).toBe(200);
      expect((await response.json()).style?.iconURL).toBe(iconUrl);

      const stored = await okJson<{ style?: { iconURL?: string } }>(
        await apiContext.get(
          `/api/v1/glossaryTerms/${glossaryTerm.responseData.id}`
        ),
        'Term after its icon URL was edited'
      );

      expect(stored.style?.iconURL).toBe(iconUrl);
    } finally {
      await glossaryTerm.delete(apiContext);
      await glossary.delete(apiContext);
      await afterAction();
    }
  });

  // T-U08: Clear all synonyms
  test('should clear all synonyms from term', async ({ page }) => {
    const { apiContext, afterAction } = await getApiContext(page);
    const glossary = new Glossary();
    const glossaryTerm = new GlossaryTerm(glossary);
    const synonyms = ['Synonym1', 'Synonym2', 'Synonym3'];

    try {
      await glossary.create(apiContext);
      await glossaryTerm.create(apiContext);
      await glossaryTerm.patch(apiContext, [
        {
          op: 'add',
          path: '/synonyms',
          value: synonyms,
        },
      ]);
      await redirectToHomePage(page);
      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary.data.displayName);
      await selectActiveGlossaryTerm(
        page,
        glossaryTerm.responseData.displayName
      );

      const synonymsContainer = page.getByTestId('synonyms-container');

      for (const synonym of synonyms) {
        await expect(synonymsContainer.getByTestId(synonym)).toBeVisible();
      }

      await synonymsContainer.getByTestId('edit-button').click();

      for (const synonym of synonyms) {
        await page.getByTestId(`remove-synonym-${synonym}`).click();
      }

      await expect(
        page.getByTestId('synonyms-select').getByRole('button')
      ).toHaveCount(0);

      const saveRes = page.waitForResponse(
        (response) =>
          response
            .url()
            .includes(
              `/api/v1/glossaryTerms/${glossaryTerm.responseData.id}`
            ) && response.request().method() === 'PATCH'
      );
      await page.getByTestId('save-synonym-btn').click();

      expect((await saveRes).status()).toBe(200);

      await page.reload();

      await expect(synonymsContainer).toBeVisible();

      for (const synonym of synonyms) {
        await expect(synonymsContainer.getByTestId(synonym)).toHaveCount(0);
      }

      const stored = await okJson<{ synonyms?: string[] }>(
        await apiContext.get(
          `/api/v1/glossaryTerms/${glossaryTerm.responseData.id}`
        ),
        'Term after its synonyms were cleared'
      );

      expect(stored.synonyms ?? []).toEqual([]);
    } finally {
      await glossaryTerm.delete(apiContext);
      await glossary.delete(apiContext);
      await afterAction();
    }
  });

  // T-U10: Edit reference name
  test('should edit reference name', async ({ page }) => {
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
  });

  // T-C13: Create term with related terms
  test('should create term with related terms', async ({ page }) => {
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

      expect(
        responseData.relatedTerms.map(
          (relation: { term: { fullyQualifiedName: string } }) =>
            relation.term.fullyQualifiedName
        )
      ).toEqual([existingTerm.responseData.fullyQualifiedName]);

      // Verify term is created
      await expect(page.getByTestId(termName)).toBeVisible();
    } finally {
      await existingTerm.delete(apiContext);
      await glossary.delete(apiContext);
      await afterAction();
    }
  });

  // T-U02: Update term display name
  test('should update term display name via manage menu', async ({ page }) => {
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
      await page.getByTestId('entity-name-modal').waitFor({ state: 'visible' });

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
  });
});
