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
import { migratedTo } from '../../constant/migration';
import { TableClass } from '../../support/entity/TableClass';
import { expect, test } from '../../support/fixtures/base';
import { TagClass } from '../../support/tag/TagClass';
import {
  closeCertificationDropdown,
  openCertificationDropdown,
  setCertificationClassificationDisabled,
  setTagDisabled,
} from '../../utils/certification';
import { createNewPage, redirectToHomePage } from '../../utils/common';
import { searchCertification } from '../../utils/entity';

test.use({ storageState: 'playwright/.auth/admin.json' });

const table = new TableClass();

test.describe.serial('Certification Dropdown', () => {
  test.beforeAll(async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    await table.create(apiContext);
    await setCertificationClassificationDisabled(apiContext, false);
    await afterAction();
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    await setCertificationClassificationDisabled(apiContext, false);
    await table.delete(apiContext);
    await afterAction();
  });

  test(
    'should show enabled certification tag in dropdown',
    migratedTo.split(
      'src/test/browser/tags/TagPickersDisabled.browser.test.tsx',
      'TagResourceIT#search_pickerFilterLeavesOutDisabledTagsAndDisabledClassifications'
    ),
    async ({ page, browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);
      const tag = new TagClass({ classification: 'Certification' });
      await tag.create(apiContext);

      try {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await openCertificationDropdown(page);

        await searchCertification(page, tag.responseData.name);

        await expect(
          page.getByTestId(tag.responseData.fullyQualifiedName)
        ).toBeVisible();

        await closeCertificationDropdown(page);
      } finally {
        await tag.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should NOT show disabled certification tag in dropdown',
    migratedTo.split(
      'src/test/browser/tags/TagPickersDisabled.browser.test.tsx',
      'TagResourceIT#search_pickerFilterLeavesOutDisabledTagsAndDisabledClassifications'
    ),
    async ({ page, browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);
      const enabledTag = new TagClass({ classification: 'Certification' });
      const disabledTag = new TagClass({ classification: 'Certification' });

      await enabledTag.create(apiContext);
      await disabledTag.create(apiContext);
      await setTagDisabled(apiContext, disabledTag.responseData.id, true);

      try {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await openCertificationDropdown(page);

        await searchCertification(page, disabledTag.responseData.name);

        await expect(
          page.getByTestId(disabledTag.responseData.fullyQualifiedName)
        ).not.toBeVisible();

        await searchCertification(page, enabledTag.responseData.name);

        await expect(
          page.getByTestId(enabledTag.responseData.fullyQualifiedName)
        ).toBeVisible();

        await closeCertificationDropdown(page);
      } finally {
        await enabledTag.delete(apiContext);
        await disabledTag.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should show certification after re-enabling disabled tag',
    migratedTo.split(
      'src/test/browser/tags/TagPickersDisabled.browser.test.tsx',
      'TagResourceIT#search_pickerFilterLeavesOutDisabledTagsAndDisabledClassifications'
    ),
    async ({ page, browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);
      const tag = new TagClass({ classification: 'Certification' });
      await tag.create(apiContext);
      await setTagDisabled(apiContext, tag.responseData.id, true);

      try {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await openCertificationDropdown(page);

        await searchCertification(page, tag.responseData.name);

        await expect(
          page.getByTestId(tag.responseData.fullyQualifiedName)
        ).not.toBeVisible();

        await closeCertificationDropdown(page);

        await setTagDisabled(apiContext, tag.responseData.id, false);

        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await openCertificationDropdown(page);

        await searchCertification(page, tag.responseData.name);

        await expect(
          page.getByTestId(tag.responseData.fullyQualifiedName)
        ).toBeVisible();

        await closeCertificationDropdown(page);
      } finally {
        await tag.delete(apiContext);
        await afterAction();
      }
    }
  );

  test(
    'should handle multiple disabled tags correctly',
    migratedTo.split(
      'src/test/browser/tags/TagPickersDisabled.browser.test.tsx',
      'TagResourceIT#search_pickerFilterLeavesOutDisabledTagsAndDisabledClassifications'
    ),
    async ({ page, browser }) => {
      const { apiContext, afterAction } = await createNewPage(browser);
      const enabledTag = new TagClass({ classification: 'Certification' });
      const disabledTag1 = new TagClass({ classification: 'Certification' });
      const disabledTag2 = new TagClass({ classification: 'Certification' });

      await enabledTag.create(apiContext);
      await disabledTag1.create(apiContext);
      await disabledTag2.create(apiContext);
      await setTagDisabled(apiContext, disabledTag1.responseData.id, true);
      await setTagDisabled(apiContext, disabledTag2.responseData.id, true);

      try {
        await redirectToHomePage(page);
        await table.visitEntityPage(page);
        await openCertificationDropdown(page);

        await searchCertification(page, disabledTag1.responseData.name);

        await expect(
          page.getByTestId(disabledTag1.responseData.fullyQualifiedName)
        ).not.toBeVisible();

        await searchCertification(page, disabledTag2.responseData.name);

        await expect(
          page.getByTestId(disabledTag2.responseData.fullyQualifiedName)
        ).not.toBeVisible();

        await searchCertification(page, enabledTag.responseData.name);

        await expect(
          page.getByTestId(enabledTag.responseData.fullyQualifiedName)
        ).toBeVisible();

        await closeCertificationDropdown(page);
      } finally {
        await enabledTag.delete(apiContext);
        await disabledTag1.delete(apiContext);
        await disabledTag2.delete(apiContext);
        await afterAction();
      }
    }
  );
});
