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
import { selectActiveGlossary } from '../../../utils/glossary';
import {
  createGlossaryFromForm,
  fillGlossaryTermForm,
  openAddGlossaryTermForm,
  saveGlossaryFormExpectingError,
  saveGlossaryTermForm,
  updateReferenceInGlossaryTermForm,
} from '../../../utils/glossaryForm';
import { sidebarClick } from '../../../utils/sidebar';

test.use({
  storageState: 'playwright/.auth/admin.json',
});

// ============================================================================
// P3 TESTS - Nice to Have (Edge Cases, Stress Tests, UI States)
// ============================================================================

test.describe('Glossary P3 Tests', () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  // G-C10 / G-C11: Create glossary with special and unicode characters in name
  const glossaryNameCases = [
    { label: 'special characters', name: `Test_Glossary-${Date.now()}` },
    { label: 'unicode characters', name: `Glossary_日本語_${Date.now()}` },
  ];

  glossaryNameCases.forEach(({ label, name }) => {
    test(`should create glossary with ${label} in name`, async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();

      try {
        await sidebarClick(page, SidebarItem.GLOSSARY);

        const response = await createGlossaryFromForm(page, {
          name,
          description: `Glossary with ${label}`,
        });
        glossary.responseData = await response.json();
        expect(response.ok()).toBe(true);

        // Verify glossary was created with the exact name
        await expect(page.getByTestId('entity-header-name')).toHaveText(name);
      } finally {
        if (glossary.responseData) {
          await glossary.delete(apiContext);
        }
        await afterAction();
      }
    });
  });

  // Test for URL validation when creating a glossary term
  test('should validate reference URL requires http/https prefix when creating term', async ({
    page,
  }) => {
    const { apiContext, afterAction } = await getApiContext(page);
    const glossary = new Glossary();

    try {
      await glossary.create(apiContext);
      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary.data.displayName);

      const termForm = await openAddGlossaryTermForm(page);

      await fillGlossaryTermForm(page, termForm, {
        name: 'TestTerm',
        description: 'Test description',
        references: [{ name: 'BBC', endpoint: 'www.bbc.co.uk' }],
      });

      await saveGlossaryFormExpectingError(
        page,
        'glossaryTerm',
        'URL must start with http:// or https://'
      );

      await updateReferenceInGlossaryTermForm(termForm, 0, {
        endpoint: 'https://www.bbc.co.uk',
      });

      await saveGlossaryTermForm(page, 'create');

      await expect(
        page.getByTestId('entity-header-display-name')
      ).toBeVisible();
    } finally {
      await glossary.delete(apiContext);
      await afterAction();
    }
  });

  // Test for URL validation when editing a glossary term reference
  test('should validate reference URL requires http/https prefix when editing term', async ({
    page,
  }) => {
    const { apiContext, afterAction } = await getApiContext(page);
    const glossary = new Glossary();
    const glossaryTerm = new GlossaryTerm(glossary);

    try {
      await glossary.create(apiContext);
      await glossaryTerm.create(apiContext);

      await sidebarClick(page, SidebarItem.GLOSSARY);
      await selectActiveGlossary(page, glossary.data.displayName);

      await page
        .getByRole('link', { name: glossaryTerm.data.displayName })
        .click();

      await page.getByTestId('term-references-add-button').click();

      await expect(
        page
          .getByTestId('glossary-term-references-modal')
          .getByText('References')
      ).toBeVisible();

      await page.locator('#references_0_name').fill('Wikipedia');
      await page.locator('#references_0_endpoint').fill('en.wikipedia.org');

      await page.getByTestId('save-btn').click();

      await expect(
        page.getByText('URL must start with http:// or https://')
      ).toBeVisible();

      await page.locator('#references_0_endpoint').clear();
      await page
        .locator('#references_0_endpoint')
        .fill('https://en.wikipedia.org');

      const saveRes = page.waitForResponse('/api/v1/glossaryTerms/*');
      await page.getByTestId('save-btn').click();
      await saveRes;

      await expect(page.getByTestId('reference-link-Wikipedia')).toBeVisible();
    } finally {
      await glossaryTerm.delete(apiContext);
      await glossary.delete(apiContext);
      await afterAction();
    }
  });
});
