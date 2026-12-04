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
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import { getApiContext, redirectToHomePage } from '../../../utils/common';
import {
  addReferences,
  addRelatedTerms,
  addRelatedTermsByRelationType,
  addSynonyms,
  selectActiveGlossary,
  selectActiveGlossaryTerm,
} from '../../../utils/glossary';
import {
  createGlossaryTermFromForm,
  fillGlossaryTermForm,
  getFormNameInput,
  openEditGlossaryTermForm,
  replaceFormDescription,
  saveGlossaryTermForm,
} from '../../../utils/glossaryForm';
import { sidebarClick } from '../../../utils/sidebar';

test.use({
  storageState: 'playwright/.auth/admin.json',
});

test.describe('Glossary Term Details Operations', () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test(
    'should add and remove synonyms from glossary term',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermRelations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);

        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await selectActiveGlossaryTerm(page, glossaryTerm.data.displayName);

        const synonym1 = 'TestSynonym1';
        const synonym2 = 'TestSynonym2';

        // Add synonyms
        await addSynonyms(page, [synonym1, synonym2]);

        // Verify synonyms are visible
        await expect(page.getByTestId(synonym1)).toBeVisible();
        await expect(page.getByTestId(synonym2)).toBeVisible();

        // Remove first synonym by clicking edit button (shown when synonyms exist)
        await page
          .getByTestId('synonyms-container')
          .getByTestId('edit-button')
          .click();

        // Find and remove the first synonym
        await page.getByTestId(`remove-synonym-${synonym1}`).click();

        const saveRes = page.waitForResponse('/api/v1/glossaryTerms/*');
        await page.getByTestId('save-synonym-btn').click();
        await saveRes;

        // Verify first synonym is removed, second still exists
        await expect(page.getByTestId(synonym1)).not.toBeVisible();
        await expect(page.getByTestId(synonym2)).toBeVisible();
      } finally {
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should add and remove references from glossary term',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermRelations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);

        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await selectActiveGlossaryTerm(page, glossaryTerm.data.displayName);

        const reference1 = { name: 'RefName1', url: 'http://example1.com' };
        const reference2 = { name: 'RefName2', url: 'http://example2.com' };

        // Add references
        await addReferences(page, [reference1, reference2]);

        // Verify references are visible
        await expect(
          page.getByTestId(`reference-link-${reference1.name}`)
        ).toBeVisible();
        await expect(
          page.getByTestId(`reference-link-${reference2.name}`)
        ).toBeVisible();

        // Click edit button (shown when references exist)
        await page
          .getByTestId('references-container')
          .getByTestId('edit-button')
          .click();

        await expect(
          page
            .getByTestId('glossary-term-references-modal')
            .getByText('References')
        ).toBeVisible();

        await page
          .getByTestId('glossary-term-references-modal')
          .getByTestId('delete-ref-btn')
          .first()
          .click();

        const saveRes = page.waitForResponse('/api/v1/glossaryTerms/*');
        await page.getByTestId('save-btn').click();
        await saveRes;

        // Verify first reference is removed, second still exists
        await expect(
          page.getByTestId(`reference-link-${reference1.name}`)
        ).not.toBeVisible();
        await expect(
          page.getByTestId(`reference-link-${reference2.name}`)
        ).toBeVisible();
      } finally {
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should add and remove related terms from glossary term',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermRelations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm1 = new GlossaryTerm(glossary);
      const glossaryTerm2 = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await glossaryTerm1.create(apiContext);
        await glossaryTerm2.create(apiContext);

        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await selectActiveGlossaryTerm(page, glossaryTerm1.data.displayName);

        // Add related term
        await addRelatedTerms(page, [glossaryTerm2]);

        // Verify related term is visible
        const relatedTermName = glossaryTerm2.responseData?.displayName;

        await expect(page.getByTestId(relatedTermName)).toBeVisible();

        // Click edit button (shown when related terms exist)
        await page
          .getByTestId('related-term-container')
          .getByTestId('edit-button')
          .click();

        await page.locator('[data-testid^="remove-row-"]').first().click();

        const saveRes = page.waitForResponse('/api/v1/glossaryTerms/*');
        await page.getByTestId('save-related-terms').click();
        await saveRes;

        // Verify related term is removed
        await expect(page.getByTestId(relatedTermName)).not.toBeVisible();
      } finally {
        await glossaryTerm1.delete(apiContext);
        await glossaryTerm2.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should keep multiple relation types for the same related term across reload',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryTermRelations.browser.test.tsx',
      'GlossaryTermResourceIT#patch_addSameRelatedTermWithDifferentRelationTypes'
    ),
    async ({ page }) => {
      // Reproduces the previously-silent data loss: adding the same target term
      // under two relation types collapsed to one on the next GET because the
      // entity_relationship row was keyed without relationType. After the fix,
      // both relation-type sections survive a reload.
      test.slow();

      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm1 = new GlossaryTerm(glossary);
      const glossaryTerm2 = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await glossaryTerm1.create(apiContext);
        await glossaryTerm2.create(apiContext);

        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await selectActiveGlossaryTerm(page, glossaryTerm1.data.displayName);

        await addRelatedTermsByRelationType(page, [
          { relationTypeLabel: 'Synonym', terms: [glossaryTerm2] },
          { relationTypeLabel: 'See Also', terms: [glossaryTerm2] },
        ]);

        const relatedTermName = glossaryTerm2.responseData?.displayName ?? '';

        // Both relation types render their own section with a chip for term 2.
        await expect(page.getByTestId(relatedTermName)).toHaveCount(2);

        // Reload — this is the failure path originally reported: PATCH succeeded
        // but the next GET only showed the last relation type.
        const reloadRes = page.waitForResponse(
          `/api/v1/glossaryTerms/name/*${encodeURIComponent(
            glossaryTerm1.data.name
          )}*`
        );
        await page.reload({ waitUntil: 'domcontentloaded' });
        await reloadRes;

        await expect(page.getByTestId(relatedTermName)).toHaveCount(2);
        await expect(
          page
            .getByTestId('related-term-container')
            .getByText('Synonym', { exact: true })
        ).toBeVisible();
        await expect(
          page
            .getByTestId('related-term-container')
            .getByText('See Also', { exact: true })
        ).toBeVisible();
      } finally {
        await glossaryTerm1.delete(apiContext);
        await glossaryTerm2.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should verify bidirectional related term link',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryTermRelations.browser.test.tsx',
      'GlossaryTermResourceIT#relatedTerms_theOtherTermCarriesTheInverseType'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm1 = new GlossaryTerm(glossary);
      const glossaryTerm2 = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await glossaryTerm1.create(apiContext);
        await glossaryTerm2.create(apiContext);

        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await selectActiveGlossaryTerm(page, glossaryTerm1.data.displayName);

        // Add related term
        await addRelatedTerms(page, [glossaryTerm2]);

        // Verify related term is visible on term1
        const relatedTermName = glossaryTerm2.responseData?.displayName;

        await expect(page.getByTestId(relatedTermName)).toBeVisible();

        // Navigate to term2 and verify term1 is shown as related
        await selectActiveGlossaryTerm(page, glossaryTerm2.data.displayName);

        const term1Name = glossaryTerm1.responseData?.displayName;

        await expect(page.getByTestId(term1Name)).toBeVisible();

        // Move mouse away to dismiss any tooltip that may be overlapping the edit button
        await page.mouse.move(0, 0);

        // Clean up: remove the related term from term2's page - use edit button since term exists
        await page
          .getByTestId('related-term-container')
          .getByTestId('edit-button')
          .click();

        await page.locator('[data-testid^="remove-row-"]').first().click();

        const saveRes = page.waitForResponse('/api/v1/glossaryTerms/*');
        await page.getByTestId('save-related-terms').click();
        await saveRes;
      } finally {
        await glossaryTerm1.delete(apiContext);
        await glossaryTerm2.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should edit term via pencil icon in table row',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermsTable.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const glossaryTerm = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);

        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        const termRow = page.locator(
          `[data-row-key*="${glossaryTerm.responseData.name}"]`
        );

        await expect(termRow).toBeVisible();

        const termForm = await openEditGlossaryTermForm(
          page,
          glossaryTerm.responseData.fullyQualifiedName
        );

        // Verify the form has the term name pre-filled
        await expect(getFormNameInput(termForm)).toHaveValue(
          glossaryTerm.data.name
        );

        const newDescription = 'Updated description via table edit modal';
        await replaceFormDescription(termForm, newDescription);

        const newSynonym = 'TableEditSynonym';
        await fillGlossaryTermForm(page, termForm, { synonyms: [newSynonym] });

        await saveGlossaryTermForm(page, 'edit');

        // Verify the description was updated in the table row
        const updatedTermRow = page.locator(
          `[data-row-key*="${glossaryTerm.responseData.name}"]`
        );

        await expect(updatedTermRow).toBeVisible();

        // Verify description column shows updated text
        await expect(updatedTermRow).toContainText('Updated description');

        // Navigate to term details page
        await selectActiveGlossaryTerm(page, glossaryTerm.data.displayName);

        // Verify the description was updated on the term details page
        await expect(
          page.getByTestId('asset-description-container')
        ).toContainText(newDescription);

        // Verify the synonym was added
        await expect(page.getByTestId(newSynonym)).toBeVisible();
      } finally {
        await glossaryTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should create term with all optional fields populated',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermCreate.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();

      try {
        await glossary.create(apiContext);

        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        const termName = `FullTerm${Date.now()}`;
        const synonyms = ['synonym1', 'synonym2', 'alternative'];

        await createGlossaryTermFromForm(page, {
          name: termName,
          displayName: termName,
          description: 'A comprehensive test term',
          synonyms,
          references: [
            { name: 'Documentation', endpoint: 'https://docs.example.com' },
          ],
          icon: { url: 'https://example.com/icon.png' },
        });

        // Verify term is created and visible in the table
        const termRow = page.locator(`[data-row-key*="${termName}"]`);

        await expect(termRow).toBeVisible();

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);

        // Click on the term to view its details
        await selectActiveGlossaryTerm(page, termName);

        // Verify synonyms are present on the term page
        for (const synonym of synonyms) {
          await expect(page.getByTestId(synonym)).toBeVisible();
        }

        // Verify reference is present
        await expect(
          page.getByTestId('reference-link-Documentation')
        ).toBeVisible();

        // Verify description
        await expect(
          page.getByTestId('asset-description-container')
        ).toContainText('A comprehensive test term');
      } finally {
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );
});
