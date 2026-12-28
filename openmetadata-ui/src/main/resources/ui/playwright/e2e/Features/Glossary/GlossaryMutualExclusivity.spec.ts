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
import { TableClass } from '../../../support/entity/TableClass';
import { expect, test } from '../../../support/fixtures/base';
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import { getApiContext, redirectToHomePage } from '../../../utils/common';
import {
  closeColumnDetailPanel,
  waitForAllLoadersToDisappear,
} from '../../../utils/entity';
import {
  applyGlossaryPicker,
  openGlossaryPicker,
  toggleGlossaryTermInPicker,
} from '../../../utils/glossaryPicker';

test.use({ storageState: 'playwright/.auth/admin.json' });

test.describe('Glossary Mutual Exclusivity Feature', () => {
  test.beforeEach(async ({ page }) => {
    await redirectToHomePage(page);
  });

  test.describe('Suite 3: Tag Application to Entities', () => {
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
});
