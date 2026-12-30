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
import { getApiContext, redirectToHomePage } from '../../../utils/common';
import { createGlossaryFromForm } from '../../../utils/glossaryForm';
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

  // G-C11: a unicode name must survive the real server's FQN encoding and the redirect to the new glossary
  const glossaryNameCases = [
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
});
