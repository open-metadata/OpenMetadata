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
import test, { expect, Page } from '@playwright/test';
import { GLOSSARY_PATCH_PAYLOAD } from '../../constant/version';
import { EntityTypeEndpoint } from '../../support/entity/Entity.interface';
import { Glossary } from '../../support/glossary/Glossary';
import { UserClass } from '../../support/user/UserClass';
import {
  createNewPage,
  getApiContext,
  redirectToHomePage,
} from '../../utils/common';
import {
  addMultiOwner,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { setupGlossaryAndTerms } from '../../utils/glossary';

// use the admin user to login
test.use({ storageState: 'playwright/.auth/admin.json' });
test.describe.configure({ mode: 'serial' });

const user = new UserClass();
const reviewer = new UserClass();

// Edits are consolidated into a version or bump it depending on the session,
// so the version to open is read from the save response, not hard-coded.
const waitForSavedVersion = (page: Page, entityPath: string) => {
  const saveResponse = page.waitForResponse(
    (res) =>
      res.url().includes(entityPath) && res.request().method() === 'PATCH'
  );

  return saveResponse.then(async (response) => {
    expect(response.status()).toBe(200);

    return (await response.json()).version as number;
  });
};

const waitForVersionResponse = (
  page: Page,
  entityPath: string,
  version: number
) =>
  page.waitForResponse((res) => {
    const match = res.url().match(/\/versions\/([\d.]+)/);

    return (
      res.url().includes(`${entityPath}/versions/`) &&
      Number(match?.[1]) === version
    );
  });

test.beforeAll(async ({ browser }) => {
  const { afterAction, apiContext } = await createNewPage(browser);
  await user.create(apiContext);
  await reviewer.create(apiContext);
  await afterAction();
});

test.beforeEach(async ({ page }) => {
  await redirectToHomePage(page);
});

test('Glossary', async ({ page }) => {
  test.slow(true);

  const glossary = new Glossary();
  const { afterAction, apiContext } = await getApiContext(page);
  await glossary.create(apiContext);
  await glossary.patch(apiContext, GLOSSARY_PATCH_PAYLOAD);

  try {
    await test.step('Version changes', async () => {
      await glossary.visitPage(page);

      await page.click('[data-testid="version-button"]');

      await expect(
        page
          .getByTestId('asset-description-container')
          .getByTestId('markdown-parser')
          .locator('span')
          .filter({ hasText: 'Description' })
      ).toBeVisible();

      await expect(
        page.locator('[data-testid="tag-PersonalData.SpecialCategory"]')
      ).toBeVisible();

      await expect(
        page.locator('[data-testid="tag-PII.Sensitive"]')
      ).toBeVisible();
    });

    await test.step('Should display the owner & reviewer changes', async () => {
      await glossary.visitPage(page);

      await expect(page.getByTestId('version-button')).toHaveText(/0.2/);

      const glossaryPath = `/api/v1/glossaries/${glossary.responseData.id}`;
      const ownerVersion = waitForSavedVersion(page, glossaryPath);
      await addMultiOwner({
        page,
        ownerNames: [user.getUserDisplayName()],
        activatorBtnDataTestId: 'add-owner',
        resultTestId: 'glossary-right-panel-owner-link',
        endpoint: EntityTypeEndpoint.Glossary,
        isSelectableInsideForm: true,
        type: 'Users',
      });

      await page.reload({ waitUntil: 'domcontentloaded' });
      const versionPageResponse = waitForVersionResponse(
        page,
        glossaryPath,
        await ownerVersion
      );
      await page.click('[data-testid="version-button"]');
      await versionPageResponse;
      await waitForAllLoadersToDisappear(page);

      await expect(
        page.locator(
          '[data-testid="glossary-right-panel-owner-link"] [data-testid="diff-added"]'
        )
      ).toBeVisible();

      const glossaryRes = page.waitForResponse(
        'api/v1/glossaryTerms?directChildrenOf=*'
      );
      await page.click('[data-testid="version-button"]');
      await glossaryRes;
      await waitForAllLoadersToDisappear(page);

      const reviewerVersion = waitForSavedVersion(page, glossaryPath);
      await addMultiOwner({
        page,
        ownerNames: [reviewer.getUserDisplayName()],
        activatorBtnDataTestId: 'Add',
        resultTestId: 'glossary-reviewer-name',
        endpoint: EntityTypeEndpoint.Glossary,
        type: 'Users',
      });

      await page.reload({ waitUntil: 'domcontentloaded' });
      const versionPageResponse2 = waitForVersionResponse(
        page,
        glossaryPath,
        await reviewerVersion
      );
      await page.click('[data-testid="version-button"]');
      await versionPageResponse2;

      await expect(
        page.locator(
          '[data-testid="glossary-reviewer"] [data-testid="diff-added"]'
        )
      ).toBeVisible();
    });
  } finally {
    try {
      await glossary.delete(apiContext);
    } finally {
      await afterAction();
    }
  }
});

test('GlossaryTerm', async ({ page }) => {
  test.slow(true);

  const { term1, term2, cleanup } = await setupGlossaryAndTerms(page);

  try {
    await test.step('Version changes', async () => {
      await term2.visitPage(page);

      await page.click('[data-testid="version-button"]');

      await expect(
        page
          .getByTestId('asset-description-container')
          .getByTestId('markdown-parser')
          .locator('span')
          .filter({ hasText: 'Description' })
      ).toBeVisible();

      await expect(
        page.locator('[data-testid="tag-PersonalData.SpecialCategory"]')
      ).toBeVisible();

      await expect(
        page.locator('[data-testid="tag-PII.Sensitive"]')
      ).toBeVisible();

      await expect(
        page.locator('[data-testid="test-synonym"][data-diff="added"]')
      ).toBeVisible();

      await expect(
        page.locator(`[data-testid="${term1.data.displayName}"].diff-added`)
      ).toBeVisible();

      await expect(
        page.locator(
          '[data-testid="reference-link-reference1"][data-diff="added"]'
        )
      ).toBeVisible();
    });

    await test.step('Should display the owner & reviewer changes', async () => {
      await term2.visitPage(page);

      await expect(page.getByTestId('version-button')).toHaveText(/0.2/);

      const termPath = `/api/v1/glossaryTerms/${term2.responseData.id}`;
      const ownerVersion = waitForSavedVersion(page, termPath);
      await addMultiOwner({
        page,
        ownerNames: [user.getUserDisplayName()],
        activatorBtnDataTestId: 'add-owner',
        resultTestId: 'glossary-right-panel-owner-link',
        endpoint: EntityTypeEndpoint.Glossary,
        isSelectableInsideForm: true,
        type: 'Users',
      });

      await page.reload({ waitUntil: 'domcontentloaded' });
      const versionPageResponse = waitForVersionResponse(
        page,
        termPath,
        await ownerVersion
      );
      await page.click('[data-testid="version-button"]');
      await versionPageResponse;

      await expect(
        page.locator(
          '[data-testid="glossary-right-panel-owner-link"] [data-testid="diff-added"]'
        )
      ).toBeVisible();

      const glossaryTermsRes = page.waitForResponse(
        '/api/v1/glossaryTerms/name/**'
      );
      await page
        .getByTestId('versions-list-container')
        .getByRole('button', { name: 'Close' })
        .click();
      await glossaryTermsRes;

      await waitForAllLoadersToDisappear(page);

      const reviewerVersion = waitForSavedVersion(page, termPath);
      await addMultiOwner({
        page,
        ownerNames: [reviewer.getUserDisplayName()],
        activatorBtnDataTestId: 'Add',
        resultTestId: 'glossary-reviewer-name',
        endpoint: EntityTypeEndpoint.GlossaryTerm,
        type: 'Users',
      });

      await page.reload({ waitUntil: 'domcontentloaded' });
      await waitForAllLoadersToDisappear(page);
      // Verify the reviewer was actually added before checking version diff
      await expect(
        page
          .locator('[data-testid="glossary-reviewer-name"]')
          .getByTestId(reviewer.getUserDisplayName())
      ).toBeVisible();

      await reviewerVersion;
      // The reviewer PATCH returns the consolidated version (0.2), but the term
      // is at 0.3 by the reload, so wait for whichever version the page opens.
      const reviewerVersionResponse = page.waitForResponse((res) =>
        res.url().includes(`${termPath}/versions/`)
      );
      await page.click('[data-testid="version-button"]');
      await reviewerVersionResponse;

      // Wait for the version dialog to be fully loaded
      await page.locator('[role="dialog"]').waitFor({ state: 'visible' });

      await expect(
        page.locator('[data-testid="glossary-reviewer"]')
      ).toBeVisible();

      // Verify the reviewer is present in the version view
      await expect(
        page.getByTestId('glossary-reviewer-name').getByTestId('owner-link')
      ).toBeVisible();
    });
  } finally {
    await cleanup();
  }
});

test.afterAll(async ({ browser }) => {
  const { afterAction, apiContext } = await createNewPage(browser);

  await user.delete(apiContext);
  await reviewer.delete(apiContext);
  await afterAction();
});
