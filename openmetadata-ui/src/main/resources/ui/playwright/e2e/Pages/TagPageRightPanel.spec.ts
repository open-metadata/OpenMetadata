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
import { Domain } from '../../support/domain/Domain';
import { TableClass } from '../../support/entity/TableClass';
import { expect, test } from '../../support/fixtures/userPages';
import { Glossary } from '../../support/glossary/Glossary';
import { GlossaryTerm } from '../../support/glossary/GlossaryTerm';
import { ClassificationClass } from '../../support/tag/ClassificationClass';
import { TagClass } from '../../support/tag/TagClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { uuid } from '../../utils/common';
import { getEntityFqn } from '../../utils/entityPanel';
import { navigateToTagAssetsAndOpenPanel } from '../../utils/rightPanelNavigation';
import { OverviewPageObject } from '../PageObject/Explore/OverviewPageObject';
import { RightPanelPageObject } from '../PageObject/Explore/RightPanelPageObject';

const tableEntity = new TableClass();
const testClassification = new ClassificationClass();
const testTag = new TagClass({
  classification: testClassification.data.name,
});
const testGlossary = new Glossary();
const testGlossaryTerm = new GlossaryTerm(testGlossary);
const domainEntity = new Domain();
const ownerUser = new UserClass();

test.describe.configure({ mode: 'serial' });

test.describe('Tag Page Assets - Right Panel', () => {
  test.beforeAll(async ({ browser }) => {
    test.setTimeout(test.info().timeout * 3);
    const { apiContext, afterAction } = await performAdminLogin(browser);
    try {
      await testClassification.create(apiContext);
      await testTag.create(apiContext);
      await tableEntity.create(apiContext);
      await testGlossary.create(apiContext);
      await testGlossaryTerm.create(apiContext);
      await domainEntity.create(apiContext);
      await ownerUser.create(apiContext);

      // Tag the table with the classification tag so it appears on the tag's assets page
      await tableEntity.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/tags/-',
            value: {
              tagFQN: testTag.responseData.fullyQualifiedName,
              labelType: 'Manual',
              state: 'Confirmed',
              source: 'Classification',
            },
          },
        ],
      });
    } finally {
      await afterAction();
    }
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);
    try {
      await tableEntity.delete(apiContext);
      await testTag.delete(apiContext);
      await testClassification.delete(apiContext);
      await testGlossaryTerm.delete(apiContext);
      await testGlossary.delete(apiContext);
      await domainEntity.delete(apiContext);
      await ownerUser.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test(
    'Should open right panel when clicking asset in tag assets page',
    migratedTo.browser('src/test/browser/tags/TagAssetsPanel.browser.test.tsx'),
    async ({ adminPage }) => {
      test.slow();
      const fqn = getEntityFqn(tableEntity);
      await navigateToTagAssetsAndOpenPanel(adminPage, testTag, fqn!);

      const rightPanel = new RightPanelPageObject(adminPage, tableEntity);
      await rightPanel.waitForPanelLoaded();

      await expect(rightPanel.getSummaryPanel()).toBeVisible();
    }
  );

  test(
    'Should display correct tabs for table entity in tag assets page context',
    migratedTo.browser('src/test/browser/tags/TagAssetsPanel.browser.test.tsx'),
    async ({ adminPage }) => {
      test.slow();
      const fqn = getEntityFqn(tableEntity);
      await navigateToTagAssetsAndOpenPanel(adminPage, testTag, fqn!);

      const rightPanel = new RightPanelPageObject(adminPage, tableEntity);
      rightPanel.setEntityConfig(tableEntity);
      await rightPanel.waitForPanelLoaded();

      const expectedTabs = rightPanel.getExpectedTabsForEntityType('Table');
      await rightPanel.assertExpectedTabsVisible(expectedTabs);
    }
  );

  test(
    'Should edit description from tag assets page context',
    migratedTo.browser('src/test/browser/tags/TagAssetsPanel.browser.test.tsx'),
    async ({ adminPage }) => {
      test.slow();
      const fqn = getEntityFqn(tableEntity);
      await navigateToTagAssetsAndOpenPanel(adminPage, testTag, fqn!);

      const rightPanel = new RightPanelPageObject(adminPage, tableEntity);
      const overview = new OverviewPageObject(rightPanel);
      await rightPanel.waitForPanelLoaded();

      await overview.navigateToOverviewTab();
      await overview.shouldShowDescriptionSection();

      const description = `Tag assets description - ${uuid()}`;
      await overview.editDescription(description);
      await overview.shouldShowDescriptionWithText(description);
    }
  );

  test(
    'Should display entity name link in panel header in tag assets page context',
    migratedTo.browser('src/test/browser/tags/TagAssetsPanel.browser.test.tsx'),
    async ({ adminPage }) => {
      test.slow();
      const fqn = getEntityFqn(tableEntity);
      await navigateToTagAssetsAndOpenPanel(adminPage, testTag, fqn!);

      const rightPanel = new RightPanelPageObject(adminPage, tableEntity);
      await rightPanel.waitForPanelLoaded();

      await expect(
        rightPanel
          .getSummaryPanel()
          .getByTestId('entity-link')
          .filter({ visible: true })
      ).not.toHaveCount(0);
    }
  );

  test(
    'Should display overview tab content in tag assets page context',
    migratedTo.browser('src/test/browser/tags/TagAssetsPanel.browser.test.tsx'),
    async ({ adminPage }) => {
      test.slow();
      const fqn = getEntityFqn(tableEntity);
      await navigateToTagAssetsAndOpenPanel(adminPage, testTag, fqn!);

      const rightPanel = new RightPanelPageObject(adminPage, tableEntity);
      const overview = new OverviewPageObject(rightPanel);
      await rightPanel.waitForPanelLoaded();

      await overview.navigateToOverviewTab();
      await overview.shouldBeVisible();
      await overview.shouldShowDescriptionSection();
    }
  );

  test(
    'Panel should not be visible before any asset is selected',
    migratedTo.browser('src/test/browser/tags/TagAssetsPanel.browser.test.tsx'),
    async ({ adminPage }) => {
      test.slow();
      await adminPage.goto(
        `/tag/${encodeURIComponent(testTag.responseData.fullyQualifiedName)}`,
        { waitUntil: 'domcontentloaded' }
      );

      const panelLocator = adminPage.locator('.entity-summary-panel-container');

      await expect(panelLocator).not.toBeVisible();
    }
  );

  test(
    'Should edit tags from tag assets page context',
    migratedTo.browser('src/test/browser/tags/TagAssetsPanel.browser.test.tsx'),
    async ({ adminPage }) => {
      test.slow();
      const fqn = getEntityFqn(tableEntity);
      await navigateToTagAssetsAndOpenPanel(adminPage, testTag, fqn!);

      const rightPanel = new RightPanelPageObject(adminPage, tableEntity);
      const overview = new OverviewPageObject(rightPanel);
      await rightPanel.waitForPanelLoaded();

      await overview.navigateToOverviewTab();
      const tagDisplayName =
        testTag.responseData?.displayName ?? testTag.data.displayName;
      await overview.editTags(tagDisplayName);
      await overview.shouldShowTag(tagDisplayName);
    }
  );

  test(
    'Should assign tier from tag assets page context',
    migratedTo.browser('src/test/browser/tags/TagAssetsPanel.browser.test.tsx'),
    async ({ adminPage }) => {
      test.slow();
      const fqn = getEntityFqn(tableEntity);
      await navigateToTagAssetsAndOpenPanel(adminPage, testTag, fqn!);

      const rightPanel = new RightPanelPageObject(adminPage, tableEntity);
      const overview = new OverviewPageObject(rightPanel);
      await rightPanel.waitForPanelLoaded();

      await overview.navigateToOverviewTab();
      await overview.assignTier('Tier1');
      await overview.shouldShowTier('Tier1');
    }
  );

  test(
    'Should edit owners from tag assets page context',
    migratedTo.browser('src/test/browser/tags/TagAssetsPanel.browser.test.tsx'),
    async ({ adminPage }) => {
      test.slow();
      const fqn = getEntityFqn(tableEntity);
      await navigateToTagAssetsAndOpenPanel(adminPage, testTag, fqn!);

      const rightPanel = new RightPanelPageObject(adminPage, tableEntity);
      const overview = new OverviewPageObject(rightPanel);
      await rightPanel.waitForPanelLoaded();

      await overview.navigateToOverviewTab();
      await overview.addOwnerWithoutValidation(ownerUser.getUserDisplayName());
      await overview.shouldShowOwner(ownerUser.getUserDisplayName());
    }
  );

  test(
    'Should edit domain from tag assets page context',
    migratedTo.browser('src/test/browser/tags/TagAssetsPanel.browser.test.tsx'),
    async ({ adminPage }) => {
      test.slow();
      const fqn = getEntityFqn(tableEntity);
      await navigateToTagAssetsAndOpenPanel(adminPage, testTag, fqn!);

      const rightPanel = new RightPanelPageObject(adminPage, tableEntity);
      const overview = new OverviewPageObject(rightPanel);
      await rightPanel.waitForPanelLoaded();

      await overview.navigateToOverviewTab();
      const domainDisplayName =
        domainEntity.responseData?.displayName ?? domainEntity.data.displayName;
      await overview.editDomain(domainDisplayName);
      await overview.shouldShowDomain(domainDisplayName);
    }
  );

  test(
    'Should edit glossary terms from tag assets page context',
    migratedTo.browser('src/test/browser/tags/TagAssetsPanel.browser.test.tsx'),
    async ({ adminPage }) => {
      test.slow();
      const fqn = getEntityFqn(tableEntity);
      await navigateToTagAssetsAndOpenPanel(adminPage, testTag, fqn!);

      const rightPanel = new RightPanelPageObject(adminPage, tableEntity);
      const overview = new OverviewPageObject(rightPanel);
      await rightPanel.waitForPanelLoaded();

      await overview.navigateToOverviewTab();
      const termDisplayName =
        testGlossaryTerm.responseData?.displayName ??
        testGlossaryTerm.data.displayName;
      await overview.editGlossaryTerms(termDisplayName);
      await overview.shouldShowGlossaryTermsSection();
    }
  );
});
