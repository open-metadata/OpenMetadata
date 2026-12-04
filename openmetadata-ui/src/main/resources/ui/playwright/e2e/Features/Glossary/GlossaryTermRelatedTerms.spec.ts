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
import { migratedTo } from '../../../constant/migration';
import test, { expect } from '@playwright/test';
import { SidebarItem } from '../../../constant/sidebar';
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import { getApiContext, redirectToHomePage } from '../../../utils/common';
import {
  addRelatedTermsByRelationType,
  addRelationRow,
  getOnlyRelationRow,
  getRelationRows,
  selectActiveGlossary,
  selectActiveGlossaryTerm,
  selectRelationType,
} from '../../../utils/glossary';
import { pickGlossaryTermInField } from '../../../utils/glossaryPicker';
import { sidebarClick } from '../../../utils/sidebar';

test.use({
  storageState: 'playwright/.auth/admin.json',
});

test.describe('Glossary Term — Related Terms', () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test(
    'should add multiple different target terms in a single save',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermRelations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const termA = new GlossaryTerm(glossary);
      const termB = new GlossaryTerm(glossary);
      const termC = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await termA.create(apiContext);
        await termB.create(apiContext);
        await termC.create(apiContext);

        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await selectActiveGlossaryTerm(page, termA.data.displayName);
        await page.getByTestId('related-term-add-button').click();

        const firstRow = await getOnlyRelationRow(page);

        const termBName =
          termB.responseData?.displayName ?? termB.data.displayName;
        await pickGlossaryTermInField(
          page,
          firstRow.locator('[data-testid^="term-picker-"]'),
          {
            name: termB.data.name,
            displayName: termBName,
            fullyQualifiedName: termB.responseData?.fullyQualifiedName ?? '',
          }
        );

        const secondRow = await addRelationRow(page);

        const termCName =
          termC.responseData?.displayName ?? termC.data.displayName;
        await pickGlossaryTermInField(
          page,
          secondRow.locator('[data-testid^="term-picker-"]'),
          {
            name: termC.data.name,
            displayName: termCName,
            fullyQualifiedName: termC.responseData?.fullyQualifiedName ?? '',
          }
        );

        const saveRes = page.waitForResponse('/api/v1/glossaryTerms/*');
        await page.getByTestId('save-related-terms').click();
        await saveRes;
        await expect(page.getByTestId(termBName)).toBeVisible();
        await expect(page.getByTestId(termCName)).toBeVisible();
      } finally {
        await termA.delete(apiContext);
        await termB.delete(apiContext);
        await termC.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should edit the relation type of an existing related term',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermRelations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const termA = new GlossaryTerm(glossary);
      const termB = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await termA.create(apiContext);
        await termB.create(apiContext);

        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await selectActiveGlossaryTerm(page, termA.data.displayName);
        await addRelatedTermsByRelationType(page, [
          { relationTypeLabel: 'Related To', terms: [termB] },
        ]);

        const termBName =
          termB.responseData?.displayName ?? termB.data.displayName;

        await expect(page.getByTestId(termBName)).toBeVisible();
        await expect(
          page
            .getByTestId('related-term-container')
            .getByText('Related To', { exact: true })
        ).toBeVisible();

        await page
          .getByTestId('related-term-container')
          .getByTestId('edit-button')
          .click();

        await selectRelationType(
          page,
          await getOnlyRelationRow(page),
          'See Also'
        );

        const saveRes = page.waitForResponse('/api/v1/glossaryTerms/*');
        await page.getByTestId('save-related-terms').click();
        await saveRes;

        // The chip still exists but the relation-type heading changed.
        await expect(page.getByTestId(termBName)).toBeVisible();
        await expect(
          page
            .getByTestId('related-term-container')
            .getByText('See Also', { exact: true })
        ).toBeVisible();
        await expect(
          page
            .getByTestId('related-term-container')
            .getByText('Related To', { exact: true })
        ).not.toBeVisible();
      } finally {
        await termA.delete(apiContext);
        await termB.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should delete a specific relation while keeping others',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermRelations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const termA = new GlossaryTerm(glossary);
      const termB = new GlossaryTerm(glossary);
      const termC = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await termA.create(apiContext);
        await termB.create(apiContext);
        await termC.create(apiContext);

        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await selectActiveGlossaryTerm(page, termA.data.displayName);

        const termBName =
          termB.responseData?.displayName ?? termB.data.displayName;
        const termCName =
          termC.responseData?.displayName ?? termC.data.displayName;

        await addRelatedTermsByRelationType(page, [
          { relationTypeLabel: 'Related To', terms: [termB] },
          { relationTypeLabel: 'See Also', terms: [termC] },
        ]);

        await expect(page.getByTestId(termBName)).toBeVisible();
        await expect(page.getByTestId(termCName)).toBeVisible();

        await page
          .getByTestId('related-term-container')
          .getByTestId('edit-button')
          .click();

        // Match on the trigger: each row's hidden native <select> lists every type.
        await getRelationRows(page)
          .filter({
            has: page.locator('button[aria-haspopup="listbox"]', {
              hasText: 'Related To',
            }),
          })
          .locator('[data-testid^="remove-row-"]')
          .click();

        const saveRes = page.waitForResponse('/api/v1/glossaryTerms/*');
        await page.getByTestId('save-related-terms').click();
        await saveRes;

        await expect(page.getByTestId(termBName)).not.toBeVisible();
        await expect(page.getByTestId(termCName)).toBeVisible();
      } finally {
        await termA.delete(apiContext);
        await termB.delete(apiContext);
        await termC.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should add three relations to a single term and persist all after reload',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermRelations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const termA = new GlossaryTerm(glossary);
      const termB = new GlossaryTerm(glossary);
      const termC = new GlossaryTerm(glossary);
      const termD = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await termA.create(apiContext);
        await termB.create(apiContext);
        await termC.create(apiContext);
        await termD.create(apiContext);

        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await selectActiveGlossaryTerm(page, termA.data.displayName);

        const termBName =
          termB.responseData?.displayName ?? termB.data.displayName;
        const termCName =
          termC.responseData?.displayName ?? termC.data.displayName;
        const termDName =
          termD.responseData?.displayName ?? termD.data.displayName;

        await addRelatedTermsByRelationType(page, [
          { relationTypeLabel: 'Related To', terms: [termB] },
          { relationTypeLabel: 'Synonym', terms: [termC] },
          { relationTypeLabel: 'See Also', terms: [termD] },
        ]);

        await expect(page.getByTestId(termBName)).toBeVisible();
        await expect(page.getByTestId(termCName)).toBeVisible();
        await expect(page.getByTestId(termDName)).toBeVisible();

        const reloadRes = page.waitForResponse(
          `/api/v1/glossaryTerms/name/*${encodeURIComponent(termA.data.name)}*`
        );
        await page.reload({ waitUntil: 'domcontentloaded' });
        await reloadRes;

        await expect(page.getByTestId(termBName)).toBeVisible();
        await expect(page.getByTestId(termCName)).toBeVisible();
        await expect(page.getByTestId(termDName)).toBeVisible();
        await expect(
          page
            .getByTestId('related-term-container')
            .getByText('Related To', { exact: true })
        ).toBeVisible();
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
        await termA.delete(apiContext);
        await termB.delete(apiContext);
        await termC.delete(apiContext);
        await termD.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should add Related To, Narrower, and Has Part to the same target term and persist all after reload',
    migratedTo.split(
      'src/test/browser/glossary/GlossaryTermRelations.browser.test.tsx',
      'GlossaryTermResourceIT#patch_addSameRelatedTermWithDifferentRelationTypes'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const termBalance = new GlossaryTerm(glossary);
      const termRelated = new GlossaryTerm(glossary);

      try {
        await glossary.create(apiContext);
        await termBalance.create(apiContext);
        await termRelated.create(apiContext);

        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await selectActiveGlossaryTerm(page, termBalance.data.displayName);

        const relatedName =
          termRelated.responseData?.displayName ?? termRelated.data.displayName;
        await addRelatedTermsByRelationType(page, [
          { relationTypeLabel: 'Related To', terms: [termRelated] },
          { relationTypeLabel: 'Narrower', terms: [termRelated] },
          { relationTypeLabel: 'Has Part', terms: [termRelated] },
        ]);

        await expect(page.getByTestId(relatedName)).toHaveCount(3);
        const reloadRes = page.waitForResponse(
          `/api/v1/glossaryTerms/name/*${encodeURIComponent(
            termBalance.data.name
          )}*`
        );
        await page.reload({ waitUntil: 'domcontentloaded' });
        await reloadRes;

        await expect(page.getByTestId(relatedName)).toHaveCount(3);

        await expect(
          page
            .getByTestId('related-term-container')
            .getByText('Related To', { exact: true })
        ).toBeVisible();
        await expect(
          page
            .getByTestId('related-term-container')
            .getByText('Narrower', { exact: true })
        ).toBeVisible();
        await expect(
          page
            .getByTestId('related-term-container')
            .getByText('Has Part', { exact: true })
        ).toBeVisible();
      } finally {
        await termBalance.delete(apiContext);
        await termRelated.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should reveal the related terms hidden behind the overflow toggle',
    migratedTo.browser(
      'src/test/browser/glossary/GlossaryTermRelations.browser.test.tsx'
    ),
    async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const parentTerm = new GlossaryTerm(glossary);
      // Seven related terms against a five-badge display limit, so two stay hidden.
      const relatedTerms = Array.from(
        { length: 7 },
        () => new GlossaryTerm(glossary)
      );

      try {
        await glossary.create(apiContext);
        await parentTerm.create(apiContext);

        for (const term of relatedTerms) {
          await term.create(apiContext);
        }

        // Seeded over the API: seven picker round-trips through the UI pushed this
        // test past its timeout, and adding relations is covered by the tests above.
        await parentTerm.patch(apiContext, [
          {
            op: 'add',
            path: '/relatedTerms',
            value: relatedTerms.map((term) => ({
              relationType: 'relatedTo',
              term: {
                id: term.responseData.id,
                type: 'glossaryTerm',
                name: term.responseData.name,
                displayName: term.responseData.displayName,
                fullyQualifiedName: term.responseData.fullyQualifiedName,
              },
            })),
          },
        ]);

        await sidebarClick(page, SidebarItem.GLOSSARY);
        await selectActiveGlossary(page, glossary.data.displayName);
        await selectActiveGlossaryTerm(page, parentTerm.data.displayName);

        const container = page.getByTestId('related-term-container');
        const toggle = page.getByTestId('related-terms-toggle-relatedTo');
        const names = relatedTerms.map(
          (term) => term.responseData?.displayName ?? term.data.displayName
        );
        // Count by name rather than position — the server does not guarantee the
        // order relations come back in, so which two are hidden is not fixed.
        const countVisibleTerms = async () => {
          const visibility = await Promise.all(
            names.map((name) => container.getByTestId(name).isVisible())
          );

          return visibility.filter(Boolean).length;
        };

        await expect(toggle).toBeVisible();

        await expect.poll(countVisibleTerms).toBe(5);

        await toggle.click();

        await expect.poll(countVisibleTerms).toBe(7);

        await toggle.click();

        await expect.poll(countVisibleTerms).toBe(5);
      } finally {
        for (const term of relatedTerms) {
          await term.delete(apiContext);
        }

        await parentTerm.delete(apiContext);
        await glossary.delete(apiContext);
        await afterAction();
      }
    }
  );
});
