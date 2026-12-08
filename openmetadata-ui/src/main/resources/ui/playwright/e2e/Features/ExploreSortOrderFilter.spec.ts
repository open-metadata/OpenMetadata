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
import { PLAYWRIGHT_BASIC_TEST_TAG_OBJ } from '../../constant/config';
import { DATA_ASSETS_SORT } from '../../constant/explore';
import { migratedTo } from '../../constant/migration';
import { SidebarItem } from '../../constant/sidebar';
import { expect, test } from '../../support/fixtures/base';
import { performAdminLogin } from '../../utils/admin';
import { redirectToHomePage } from '../../utils/common';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import {
  clickUpdateButtonIfVisible,
  selectSortOrder,
  verifyEntitiesAreSorted,
} from '../../utils/explore';
import { waitForAggregation } from '../../utils/searchAggregation';
import { sidebarClick } from '../../utils/sidebar';

// Every type's leg now has a browser test and a Java IT, so the describe carries the tags.
const MIGRATED = migratedTo.split(
  'src/test/browser/explore/ExploreSort.browser.test.tsx',
  'ExploreQuickFilterIT#nameSortOrdersEachDataAssetTypeByDisplayName, ExploreQuickFilterIT#nameSortOrdersColumnsByDisplayName'
);

test.describe(
  'Explore Sort Order Filter',
  {
    tag: [PLAYWRIGHT_BASIC_TEST_TAG_OBJ.tag, ...MIGRATED.tag],
    annotation: MIGRATED.annotation,
  },
  () => {
    DATA_ASSETS_SORT.forEach(({ name, filter }) => {
      test(`${name}`, async ({ browser }) => {
        test.slow(true);

        const { page, afterAction } = await performAdminLogin(browser, {
          navigate: true,
        });

        await redirectToHomePage(page);
        await sidebarClick(page, SidebarItem.EXPLORE);

        await page.getByTestId('search-dropdown-Data Assets').click();
        await waitForAllLoadersToDisappear(page.getByTestId('drop-down-menu'));

        const dataAssetDropdownRequest = waitForAggregation(page, {
          field: 'entityType.keyword',
          value: filter.toLowerCase(),
        });
        await page
          .getByTestId('drop-down-menu')
          .getByTestId('search-input')
          .fill(filter.toLowerCase());
        await dataAssetDropdownRequest;
        const filterRow = page
          .getByTestId('drop-down-menu')
          .getByTestId(filter.toLowerCase());
        await filterRow.waitFor({ state: 'visible' });
        if ((await filterRow.getAttribute('aria-checked')) !== 'true') {
          await filterRow.click();
        }
        await clickUpdateButtonIfVisible(page);
        await page.keyboard.press('Escape');

        await selectSortOrder(page, 'Name');
        await verifyEntitiesAreSorted(page);

        const clearFilters = page.getByTestId('clear-all-chips');

        await expect(clearFilters).toBeVisible();

        await clearFilters.click();

        await afterAction();
      });
    });
  }
);
