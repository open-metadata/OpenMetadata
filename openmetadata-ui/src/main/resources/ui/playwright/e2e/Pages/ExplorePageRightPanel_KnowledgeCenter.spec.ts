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
import { KnowledgeCenterClass } from '../../support/entity/KnowledgeCenterClass';
import { expect, test as baseTest } from '../../support/fixtures/userPages';
import { Glossary } from '../../support/glossary/Glossary';
import { GlossaryTerm } from '../../support/glossary/GlossaryTerm';
import { ClassificationClass } from '../../support/tag/ClassificationClass';
import { TagClass } from '../../support/tag/TagClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { uuid } from '../../utils/common';
import {
  getEntityDisplayName,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { waitForOwnerIndexed, waitForSearchIndexed } from '../../utils/polling';
import { OverviewPageObject } from '../PageObject/Explore/OverviewPageObject';
import { RightPanelPageObject } from '../PageObject/Explore/RightPanelPageObject';
import {
  addOwnerInKCPanel,
  navigateToKCEntity,
} from '../Utils/ExplorePageRightPanelUtils';

// Test data setup
export const knowledgeCenter = new KnowledgeCenterClass();
const user1 = new UserClass();
export const testClassification = new ClassificationClass();
export const testTag = new TagClass({
  classification: testClassification.data.name,
});
export const testGlossary = new Glossary();
const testGlossaryTerm = new GlossaryTerm(testGlossary);
const testClassification2 = new ClassificationClass();
const testTag2 = new TagClass({
  classification: testClassification2.data.name,
});

const glossaryTermToUpdate =
  testGlossaryTerm.responseData?.displayName ??
  testGlossaryTerm.data.displayName;
const tagToUpdate =
  testTag.responseData?.displayName ?? testTag.data.displayName;

// Extend base test with right panel fixtures
export const test = baseTest.extend<{
  rightPanel: RightPanelPageObject;
  overview: OverviewPageObject;
}>({
  rightPanel: async ({ adminPage }, use) => {
    await use(new RightPanelPageObject(adminPage));
  },
  overview: async ({ rightPanel }, use) => {
    await use(new OverviewPageObject(rightPanel));
  },
});

/**
 * Wait for the search index to carry the owner (the panel renders owners from
 * the search document), then re-open the entity and assert the chip.
 */
async function expectOwnerInPanel(
  page: Page,
  entityName: string,
  owner: UserClass
) {
  await waitForOwnerIndexed(
    page,
    knowledgeCenter.responseData.fullyQualifiedName,
    'page',
    owner.responseData.id,
    true,
    { timeout: 90_000 }
  );
  await navigateToKCEntity(page, entityName);

  const ownerChip = page
    .locator('[data-testid="entity-summary-panel-container"]')
    .getByTestId(owner.getUserDisplayName());
  await expect(ownerChip).toBeVisible();
}

test.describe('Knowledge Center Right Panel Test Suite', () => {
  test.beforeAll(async ({ browser }) => {
    test.setTimeout(test.info().timeout * 3);
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await knowledgeCenter.create(apiContext);
      await testClassification.create(apiContext);
      await testTag.create(apiContext);
      await testGlossary.create(apiContext);
      await testGlossaryTerm.create(apiContext);
      await testClassification2.create(apiContext);
      await testTag2.create(apiContext);
      await user1.create(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await performAdminLogin(browser);

    try {
      await knowledgeCenter.delete(apiContext);
      await testTag.delete(apiContext);
      await testClassification.delete(apiContext);
      await testTag2.delete(apiContext);
      await testClassification2.delete(apiContext);
      await testGlossaryTerm.delete(apiContext);
      await testGlossary.delete(apiContext);
      await user1.delete(apiContext);
    } finally {
      await afterAction();
    }
  });

  test.describe('Explore page right panel tests', () => {
    test.describe('Overview panel CRUD operations', () => {
      test('Should update description for knowledgeCenter', async ({
        adminPage,
        rightPanel,
        overview,
      }) => {
        await navigateToKCEntity(
          adminPage,
          getEntityDisplayName(knowledgeCenter.responseData)
        );
        await rightPanel.waitForPanelVisible();
        rightPanel.setEntityConfigByType('knowledgeCenter');

        await overview.navigateToOverviewTab();
        await overview.shouldBeVisible();
        await overview.shouldShowDescriptionSection();

        const descriptionToUpdate = `knowledgeCenter Test description - ${uuid()}`;
        await overview.editDescription(descriptionToUpdate);
        await overview.shouldShowDescriptionWithText(descriptionToUpdate);
      });

      test('Should update/edit tags for knowledgeCenter', async ({
        adminPage,
        rightPanel,
        overview,
      }) => {
        await navigateToKCEntity(
          adminPage,
          getEntityDisplayName(knowledgeCenter.responseData)
        );
        await rightPanel.waitForPanelVisible();
        rightPanel.setEntityConfigByType('knowledgeCenter');

        await overview.editTags(tagToUpdate);
        await overview.shouldShowTagsSection();
        await overview.shouldShowTag(tagToUpdate);
      });

      test('Should update/edit glossary terms for knowledgeCenter', async ({
        adminPage,
        rightPanel,
        overview,
      }) => {
        await navigateToKCEntity(
          adminPage,
          getEntityDisplayName(knowledgeCenter.responseData)
        );
        await rightPanel.waitForPanelVisible();
        rightPanel.setEntityConfigByType('knowledgeCenter');

        await overview.editGlossaryTerms(glossaryTermToUpdate);
        await overview.shouldShowGlossaryTermsSection();
      });

      test('Should update owners for knowledgeCenter', async ({
        adminPage,
        rightPanel,
      }) => {
        await navigateToKCEntity(
          adminPage,
          getEntityDisplayName(knowledgeCenter.responseData)
        );
        await rightPanel.waitForPanelLoaded();
        await rightPanel.waitForPanelVisible();
        rightPanel.setEntityConfigByType('knowledgeCenter');

        await addOwnerInKCPanel(adminPage, user1.getUserDisplayName());
        await expectOwnerInPanel(
          adminPage,
          getEntityDisplayName(knowledgeCenter.responseData),
          user1
        );
      });
    });

    test.describe('Overview panel - Removal operations', () => {
      test('Should remove tag for knowledgeCenter', async ({
        adminPage,
        rightPanel,
        overview,
      }) => {
        await navigateToKCEntity(
          adminPage,
          getEntityDisplayName(knowledgeCenter.responseData)
        );
        await rightPanel.waitForPanelVisible();
        rightPanel.setEntityConfigByType('knowledgeCenter');

        await overview.editTags(tagToUpdate);
        await overview.shouldShowTagsSection();
        await overview.shouldShowTag(tagToUpdate);

        await overview.removeTag([tagToUpdate]);
        await waitForAllLoadersToDisappear(adminPage);

        await navigateToKCEntity(
          adminPage,
          getEntityDisplayName(knowledgeCenter.responseData)
        );
        // Wait for the reopened panel's tags section, or the absence check passes while it loads.
        await rightPanel.waitForPanelVisible();
        await overview.shouldShowTagsSection();
        const tagElement = adminPage.getByTestId(
          `tag-${testClassification.data.name}.${testTag.data.name}`
        );
        await expect(tagElement).not.toBeVisible();
      });

      test('Should remove glossary term for knowledgeCenter', async ({
        adminPage,
        rightPanel,
        overview,
      }) => {
        await navigateToKCEntity(
          adminPage,
          getEntityDisplayName(knowledgeCenter.responseData)
        );
        await rightPanel.waitForPanelVisible();
        rightPanel.setEntityConfigByType('knowledgeCenter');

        await overview.editGlossaryTerms(glossaryTermToUpdate);
        await overview.shouldShowGlossaryTermsSection();

        await overview.removeGlossaryTerm([glossaryTermToUpdate]);
        await waitForAllLoadersToDisappear(adminPage);

        await navigateToKCEntity(
          adminPage,
          getEntityDisplayName(knowledgeCenter.responseData)
        );
        await rightPanel.waitForPanelVisible();
        await overview.shouldShowGlossaryTermsSection();
        const glossarySection = adminPage.locator('.glossary-terms-section');
        await expect(
          glossarySection.getByText(glossaryTermToUpdate)
        ).not.toBeVisible();
      });

      test('Should remove user owner for knowledgeCenter', async ({
        adminPage,
        rightPanel,
        overview,
      }) => {
        await navigateToKCEntity(
          adminPage,
          getEntityDisplayName(knowledgeCenter.responseData)
        );
        await rightPanel.waitForPanelLoaded();
        rightPanel.setEntityConfigByType('knowledgeCenter');

        await addOwnerInKCPanel(adminPage, user1.getUserDisplayName());
        await expectOwnerInPanel(
          adminPage,
          getEntityDisplayName(knowledgeCenter.responseData),
          user1
        );

        await overview.removeOwner([user1.getUserDisplayName()], 'Users');
        await waitForAllLoadersToDisappear(adminPage);

        await waitForOwnerIndexed(
          adminPage,
          knowledgeCenter.responseData.fullyQualifiedName,
          'page',
          user1.responseData.id,
          false,
          { timeout: 90_000 }
        );
        await navigateToKCEntity(
          adminPage,
          getEntityDisplayName(knowledgeCenter.responseData)
        );
        const ownersSection = adminPage.locator(
          '[data-testid="entity-summary-panel-container"] .owners-section'
        );
        await expect(ownersSection).toBeVisible();
        await expect(
          ownersSection.getByTestId(user1.getUserDisplayName())
        ).toHaveCount(0);
      });
    });

    test.describe('Data Steward User - Permission Verification', () => {
      test('Should allow Data Steward to edit description for knowledgeCenter', async ({
        dataStewardPage,
      }) => {
        await navigateToKCEntity(
          dataStewardPage,
          getEntityDisplayName(knowledgeCenter.responseData)
        );
        await dataStewardPage
          .locator('[data-testid="entity-summary-panel-container"]')
          .waitFor({ state: 'visible' });

        const rightPanelDS = new RightPanelPageObject(dataStewardPage);
        rightPanelDS.setEntityConfigByType('knowledgeCenter');
        rightPanelDS.setRolePermissions('DataSteward');

        const overviewDS = new OverviewPageObject(rightPanelDS);
        await overviewDS.navigateToOverviewTab();

        const descriptionToUpdate = `DataSteward description - ${uuid()}`;
        await overviewDS.editDescription(descriptionToUpdate);
        await overviewDS.shouldShowDescriptionWithText(descriptionToUpdate);
      });
    });

    test.describe('Data Consumer User - Permission Verification', () => {
      test('Should allow Data Consumer to edit description for knowledgeCenter', async ({
        dataConsumerPage,
      }) => {
        await navigateToKCEntity(
          dataConsumerPage,
          getEntityDisplayName(knowledgeCenter.responseData)
        );
        await dataConsumerPage
          .locator('[data-testid="entity-summary-panel-container"]')
          .waitFor({ state: 'visible' });

        const rightPanelDC = new RightPanelPageObject(dataConsumerPage);
        rightPanelDC.setEntityConfigByType('knowledgeCenter');
        rightPanelDC.setRolePermissions('DataConsumer');

        const overviewDC = new OverviewPageObject(rightPanelDC);
        await overviewDC.navigateToOverviewTab();

        const descriptionToUpdate = `DataConsumer description - ${uuid()}`;
        await overviewDC.editDescription(descriptionToUpdate);
        await overviewDC.shouldShowDescriptionWithText(descriptionToUpdate);
      });
    });

    test.describe('Overview panel - Description removal', () => {
      test('Should clear description for knowledgeCenter', async ({
        adminPage,
      }) => {
        const {
          page: authenticatedPage,
          apiContext,
          afterAction,
        } = await performAdminLogin(adminPage.context().browser()!, {
          navigate: true,
        });
        const rightPanel = new RightPanelPageObject(authenticatedPage);
        const localOverview = new OverviewPageObject(rightPanel);

        try {
          await navigateToKCEntity(
            authenticatedPage,
            getEntityDisplayName(knowledgeCenter.responseData)
          );
          await rightPanel.waitForPanelVisible();
          rightPanel.setEntityConfigByType('knowledgeCenter');

          const descriptionText = `Description to remove - ${uuid()}`;
          await localOverview.editDescription(descriptionText);
          await waitForSearchIndexed(
            apiContext,
            knowledgeCenter.responseData.fullyQualifiedName,
            'page',
            {
              timeout: 90_000,
              queryFilter: JSON.stringify({
                query: { match_phrase: { description: descriptionText } },
              }),
            }
          );
          await localOverview.shouldShowDescriptionWithText(descriptionText);

          await localOverview.editDescription('');

          await waitForSearchIndexed(
            apiContext,
            knowledgeCenter.responseData.fullyQualifiedName,
            'page',
            {
              timeout: 90_000,
              queryFilter: JSON.stringify({
                query: {
                  bool: {
                    must_not: [{ match: { description: descriptionText } }],
                  },
                },
              }),
            }
          );

          await navigateToKCEntity(
            authenticatedPage,
            getEntityDisplayName(knowledgeCenter.responseData)
          );
          await rightPanel.waitForPanelVisible();

          await localOverview.shouldShowEmptyDescription();
        } finally {
          await afterAction();
        }
      });
    });

    test.describe('Overview panel - Multi-tag operations', () => {
      test('Should add multiple tags simultaneously for knowledgeCenter', async ({
        adminPage,
      }) => {
        const { page: authenticatedPage, afterAction } =
          await performAdminLogin(adminPage.context().browser()!, {
            navigate: true,
          });
        const rightPanel = new RightPanelPageObject(authenticatedPage);
        const localOverview = new OverviewPageObject(rightPanel);

        try {
          await navigateToKCEntity(
            authenticatedPage,
            getEntityDisplayName(knowledgeCenter.responseData)
          );
          await rightPanel.waitForPanelVisible();
          rightPanel.setEntityConfigByType('knowledgeCenter');

          // Add first tag
          await localOverview.editTags(tagToUpdate);
          await localOverview.shouldShowTag(tagToUpdate);

          // Add second tag (via edit)
          const secondTag =
            testTag2.responseData?.displayName ?? testTag2.data.displayName;
          await localOverview.editTags(secondTag);
          await localOverview.shouldShowTag(secondTag);

          // Both tags should be visible
          await localOverview.shouldShowTag(tagToUpdate);
          await localOverview.shouldShowTag(secondTag);

          // Cleanup: remove both tags
          await localOverview.removeTag([secondTag]);
          await localOverview.removeTag([tagToUpdate]);
        } finally {
          await afterAction();
        }
      });
    });
  });
});
