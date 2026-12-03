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
import { APIRequestContext } from '@playwright/test';
import { DataProduct } from '../../../support/domain/DataProduct';
import { Domain } from '../../../support/domain/Domain';
import { TableClass } from '../../../support/entity/TableClass';
import { DatabaseServiceClass } from '../../../support/entity/service/DatabaseServiceClass';
import { performAdminLogin } from '../../../utils/admin';
import { okJson } from '../../../utils/apiResponse';
import { getApiContext, redirectToHomePage, uuid } from '../../../utils/common';
import { checkAssetsCount } from '../../../utils/domain';
import { expect, test } from '../../fixtures/pages';

const settingsPath = '/api/v1/system/settings/entityRulesSettings';
const approvalSetting = 'requireDataProductMembershipApproval';

const setApproval = async (
  apiContext: APIRequestContext,
  enabled: boolean | undefined
) => {
  const operation =
    enabled === undefined
      ? { op: 'remove', path: `/${approvalSetting}` }
      : { op: 'add', path: `/${approvalSetting}`, value: enabled };

  await expect(
    await apiContext.patch(settingsPath, {
      data: [operation],
      headers: { 'Content-Type': 'application/json-patch+json' },
    })
  ).toBeOK();
};

const cleanupFixtures = async (cleanups: (() => Promise<unknown>)[]) => {
  // Keep cleanup going if any fixture fails to delete.
  const errors = [];
  for (const cleanup of cleanups) {
    try {
      await cleanup();
    } catch (error) {
      errors.push(error);
    }
  }
  if (errors.length) {
    throw new AggregateError(
      errors,
      'Membership approval fixture cleanup failed'
    );
  }
};

test('a requested asset appears in the data product after its owner approves', async ({
  page,
  browser,
  ownerPage,
}) => {
  test.slow();
  const { apiContext, afterAction } = await performAdminLogin(browser);
  const domain = new Domain();
  const product = new DataProduct([domain], `pw_membership_${uuid()}`);
  // The GlobalSettings lane seeds auth, but does not pre-seed shared entities.
  const table = new TableClass({ service: new DatabaseServiceClass() });
  const cleanups: (() => Promise<unknown>)[] = [];

  try {
    await test.step('Seed an asset with an owner who is not the requester', async () => {
      await domain.create(apiContext);
      cleanups.unshift(() => domain.delete(apiContext));
      await product.create(apiContext);
      cleanups.unshift(() => product.delete(apiContext));
      await table.create(apiContext);
      cleanups.unshift(() => table.delete(apiContext));
      await redirectToHomePage(ownerPage);
      const ownerSession = await getApiContext(ownerPage);
      try {
        const owner = await okJson<{ id: string }>(
          await ownerSession.apiContext.get('/api/v1/users/loggedInUser'),
          'Read the seeded owner'
        );
        await table.setOwner(apiContext, { id: owner.id, type: 'user' });
      } finally {
        await ownerSession.afterAction();
      }
      await table.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/domains',
            value: [{ id: domain.responseData.id, type: 'domain' }],
          },
        ],
      });

      const settings = await okJson<{
        config_value: { requireDataProductMembershipApproval?: boolean };
      }>(await apiContext.get(settingsPath), 'Read data asset rules');
      const original = settings.config_value[approvalSetting];
      if (original !== true) {
        await setApproval(apiContext, true);
        cleanups.unshift(() => setApproval(apiContext, original));
      }
    });

    const productPath = `/dataProduct/${encodeURIComponent(
      product.responseData.fullyQualifiedName
    )}/assets`;
    const assetCard = page.getByTestId(
      `table-data-card_${table.entityResponseData.fullyQualifiedName}`
    );
    const assetName =
      table.entityResponseData.displayName ?? table.entityResponseData.name;
    const membership = page.getByTestId('data-product-membership-requests');
    const drawer = page.getByRole('dialog', { name: 'Membership requests' });

    const taskPath =
      await test.step('Requester asks to add the asset and sees it held', async () => {
        await page.goto(productPath);
        await checkAssetsCount(page, 0);
        await page.getByTestId('data-product-details-add-button').click();
        await page.getByTestId('searchbar').fill(table.entityResponseData.name);
        await assetCard.getByTestId('asset-checkbox').click();
        const saved = page.waitForResponse('/api/v1/dataProducts/*/assets/add');
        await page.getByTestId('save-btn').click();
        expect((await saved).ok()).toBe(true);
        await expect(membership).toContainText('1 pending');
        await checkAssetsCount(page, 0);

        await membership.click();
        const pendingRow = drawer
          .getByRole('listitem')
          .filter({ hasText: assetName });
        const request = pendingRow.getByRole('link', { name: 'View request' });
        await expect(request).toHaveAttribute('href', /^\/tasks\/[^/]+$/);

        return (await request.getAttribute('href'))!;
      });

    await test.step('The asset owner opens the request and approves it', async () => {
      await ownerPage.goto(taskPath);
      const task = ownerPage.getByTestId('task-detail-panel');
      await expect(task.getByRole('heading', { level: 2 })).toHaveText(
        `Approve adding ${assetName} to the data product ${product.responseData.displayName}?`
      );
      const resolved = ownerPage.waitForResponse(
        (response) =>
          response.request().method() === 'POST' &&
          /\/api\/v1\/tasks\/[^/]+\/resolve$/.test(
            new URL(response.url()).pathname
          )
      );
      await task.getByRole('button', { name: 'Approve', exact: true }).click();
      expect((await resolved).ok()).toBe(true);
    });

    await test.step('Requester sees the published asset and the applied request', async () => {
      // Membership is applied asynchronously; a fresh load observes the saved state.
      await expect(async () => {
        await page.goto(productPath);
        await expect(
          page.getByTestId('assets').getByTestId('count')
        ).toHaveText('1', { timeout: 5000 });
      }).toPass({ timeout: 30000 });
      await expect(assetCard).toBeVisible();

      await membership.click();
      await expect(drawer.getByText('No pending requests')).toBeVisible();
      await drawer.getByRole('tab', { name: 'History' }).click();
      await expect(
        drawer
          .getByRole('listitem')
          .filter({ hasText: assetName })
          .getByText('Applied', { exact: true })
      ).toBeVisible();
    });
  } finally {
    try {
      await cleanupFixtures(cleanups);
    } finally {
      await afterAction();
    }
  }
});
