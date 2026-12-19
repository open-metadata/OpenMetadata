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
import { Page } from '@playwright/test';
import { SidebarItem } from '../../../constant/sidebar';
import { TableClass } from '../../../support/entity/TableClass';
import { expect, test } from '../../../support/fixtures/base';
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import { getApiContext, redirectToHomePage } from '../../../utils/common';
import {
  closeColumnDetailPanel,
  waitForAllLoadersToDisappear,
} from '../../../utils/entity';
import { editGlossaryTermFromForm } from '../../../utils/glossaryForm';
import {
  applyGlossaryPicker,
  openGlossaryPicker,
  searchGlossaryPicker,
  toggleGlossaryTermInPicker,
} from '../../../utils/glossaryPicker';
import { sidebarClick } from '../../../utils/sidebar';

test.use({ storageState: 'playwright/.auth/admin.json' });

const POPOVER = 'glossary-term-picker-popover';

// getByTestId + .or() so FQNs with quotes and percent signs stay escaped.
const selectionControl = (page: Page, fqn: string) => {
  const popover = page.getByTestId(POPOVER);

  return popover
    .getByTestId(`checkbox-${fqn}`)
    .or(popover.getByTestId(`radio-${fqn}`));
};

const treeNode = (page: Page, fqn: string) =>
  page.getByTestId(POPOVER).getByTestId(`tree-node-${fqn}`);

const openAndSearch = async (page: Page, glossaryName: string) => {
  await openGlossaryPicker(
    page,
    page.getByTestId('KnowledgePanel.GlossaryTerms').getByTestId('add-tag')
  );
  await searchGlossaryPicker(page, glossaryName);
};

test.describe('Glossary Mutual Exclusivity Feature', () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test.describe('Suite 3: Tag Application to Entities', () => {
    test('ME-T01: Apply single ME glossary term to table', async ({ page }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const parentTerm = new GlossaryTerm(glossary);
      parentTerm.data.mutuallyExclusive = true;

      try {
        await glossary.create(apiContext);
        await parentTerm.create(apiContext);

        const child = new GlossaryTerm(
          glossary,
          parentTerm.responseData.fullyQualifiedName,
          'ApplyTermChild'
        );
        await child.create(apiContext);

        const table = new TableClass();
        await table.create(apiContext);

        await redirectToHomePage(page);
        await table.visitEntityPage(page);

        await openAndSearch(page, glossary.responseData.name);

        await treeNode(page, child.responseData.fullyQualifiedName).click();

        await applyGlossaryPicker(
          page,
          (response) =>
            response.url().includes('/api/v1/tables/') &&
            response.request().method() === 'PATCH'
        );

        // Verify tag appears
        await expect(
          page
            .getByTestId('glossary-container')
            .getByTestId(`tag-${child.responseData.fullyQualifiedName}`)
        ).toBeVisible();

        await table.delete(apiContext);
      } finally {
        await glossary.delete(apiContext);
        await afterAction();
      }
    });

    test('ME-T02: Apply ME term to table column via detail panel', async ({
      page,
    }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const parentTerm = new GlossaryTerm(glossary);
      parentTerm.data.mutuallyExclusive = true;

      try {
        await glossary.create(apiContext);
        await parentTerm.create(apiContext);

        const child = new GlossaryTerm(
          glossary,
          parentTerm.responseData.fullyQualifiedName,
          'ColumnTermChild'
        );
        await child.create(apiContext);

        const table = new TableClass();
        await table.create(apiContext);

        await redirectToHomePage(page);
        await table.visitEntityPage(page);

        // Open column detail panel by clicking on the first column name
        const firstColumnName = table.columnsName[0];
        const columnRow = page.locator(`[data-row-key$="${firstColumnName}"]`);
        await columnRow.waitFor({ state: 'visible' });
        const columnNameCell = columnRow.getByTestId('column-name-cell');
        await columnNameCell.waitFor({ state: 'visible' });
        await columnNameCell.click();
        const panelContainer = page.locator('.column-detail-panel');
        await expect(panelContainer).toBeVisible();
        await expect(panelContainer.getByTestId('entity-link')).toBeVisible();

        await openGlossaryPicker(
          page,
          panelContainer.getByTestId('edit-glossary-terms')
        );

        await toggleGlossaryTermInPicker(page, {
          name: child.responseData.name,
          displayName: child.responseData.displayName,
          fullyQualifiedName: child.responseData.fullyQualifiedName,
        });

        await applyGlossaryPicker(page, (response) =>
          Boolean(
            response.url().includes('/api/v1/columns/name/') ||
              response.url().includes('/api/v1/tables/')
          )
        );

        await waitForAllLoadersToDisappear(page);

        // Verify glossary term appears in the column detail panel
        await expect(
          panelContainer.getByTestId(
            `tag-${child.responseData.fullyQualifiedName}`
          )
        ).toBeVisible();

        await closeColumnDetailPanel(page);
        await table.delete(apiContext);
      } finally {
        await glossary.delete(apiContext);
        await afterAction();
      }
    });
  });

  test.describe('Suite 4: Hierarchy & Edge Cases', () => {
    test('ME-H04: Toggle ME flag via edit after children exist', async ({
      page,
    }) => {
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary();
      const parentTerm = new GlossaryTerm(glossary);
      parentTerm.data.mutuallyExclusive = false; // Start as non-ME

      try {
        await glossary.create(apiContext);
        await parentTerm.create(apiContext);

        const child1 = new GlossaryTerm(
          glossary,
          parentTerm.responseData.fullyQualifiedName,
          'ToggleChild1'
        );
        const child2 = new GlossaryTerm(
          glossary,
          parentTerm.responseData.fullyQualifiedName,
          'ToggleChild2'
        );
        await child1.create(apiContext);
        await child2.create(apiContext);

        // Navigate to glossary page
        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.GLOSSARY);

        // Select the glossary
        const glossaryResponse = page.waitForResponse('/api/v1/glossaryTerms*');
        await page
          .getByTestId('glossary-left-panel')
          .getByRole('link', { name: glossary.data.displayName })
          .click();
        await glossaryResponse;

        // Expand all terms
        const expandResponse = page.waitForResponse('/api/v1/glossaryTerms*');
        await page.click('[data-testid="expand-collapse-all-button"]');
        await expandResponse;

        await editGlossaryTermFromForm(
          page,
          parentTerm.responseData.fullyQualifiedName,
          { mutuallyExclusive: true }
        );

        // Now test in entity tagging
        const table = new TableClass();
        await table.create(apiContext);

        await redirectToHomePage(page);
        await table.visitEntityPage(page);

        await openAndSearch(page, glossary.responseData.name);

        // Children should now have selection controls (ME was toggled on)
        await expect(
          selectionControl(page, child1.responseData.fullyQualifiedName)
        ).toBeVisible();

        await table.delete(apiContext);
      } finally {
        await glossary.delete(apiContext);
        await afterAction();
      }
    });
  });
});
