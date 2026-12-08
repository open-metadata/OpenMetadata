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
import { APIRequestContext, APIResponse } from '@playwright/test';
import { DOMAIN_TAGS } from '../../../constant/config';
import { migratedTo } from '../../../constant/migration';
import { VIEW_ALL_RULE } from '../../../constant/permission';
import { PolicyClass } from '../../../support/access-control/PoliciesClass';
import { RolesClass } from '../../../support/access-control/RolesClass';
import { TableClass } from '../../../support/entity/TableClass';
import { expect, test } from '../../../support/fixtures/base';
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import { UserClass } from '../../../support/user/UserClass';
import { performAdminLogin } from '../../../utils/admin';
import { getApiContext } from '../../../utils/common';

/**
 * Broken-access-control regression for the glossary-term bulk asset endpoints
 * (GHSA-jmw6-578h-gw4r): PUT /v1/glossaryTerms/{id}/assets/add and /assets/remove
 * authorize each target asset as that asset's own PATCH. A view-only user's call
 * reports the asset as a failed row with the authorization message, the denied
 * calls must not mutate the asset, and an admin succeeds (positive control
 * proving the endpoint itself works).
 */
test.describe(
  'Glossary Term Bulk Asset Permissions',
  { tag: `${DOMAIN_TAGS.GOVERNANCE}:Glossary` },
  () => {
    // Serial so the tests share one beforeAll/worker and run in declaration order;
    // the admin test edits the shared table, so it must run after the deny tests.
    test.describe.configure({ mode: 'serial' });

    const glossary = new Glossary();
    const glossaryTerm = new GlossaryTerm(glossary);
    const table = new TableClass();
    // A second asset the term is never associated with, so a denied *add* has an
    // observable postcondition (re-adding to `table` would be idempotent).
    const unassociatedTable = new TableClass();
    const viewOnlyUser = new UserClass();
    const viewOnlyPolicy = new PolicyClass();
    const viewOnlyRole = new RolesClass();

    const assetsPayloadFor = (targetTable: TableClass) => ({
      assets: [
        {
          id: targetTable.entityResponseData?.id,
          type: 'table',
        },
      ],
      dryRun: false,
    });

    const assetsPayload = () => assetsPayloadFor(table);

    const tableHasGlossaryTerm = async (
      apiContext: APIRequestContext,
      targetTable: TableClass = table
    ) => {
      const response = await apiContext.get(
        `/api/v1/tables/${targetTable.entityResponseData?.id}?fields=tags`
      );
      const tableData = await response.json();

      return (tableData.tags ?? []).some(
        (tag: { tagFQN?: string; source?: string }) =>
          tag.tagFQN === glossaryTerm.responseData.fullyQualifiedName &&
          tag.source === 'Glossary'
      );
    };

    // The request itself is not refused: the result reports the asset the user
    // may not edit as a failed row carrying the authorization message.
    const expectAssetRefused = async (
      response: APIResponse,
      targetTable: TableClass
    ) => {
      expect(response.status(), await response.text()).toBe(200);

      const result = await response.json();

      expect(result.status).toBe('failure');
      expect(result.numberOfRowsFailed).toBe(1);
      expect(result.failedRequest[0].request.id).toBe(
        targetTable.entityResponseData?.id
      );
      expect(result.failedRequest[0].message).toContain(
        viewOnlyUser.getUserName()
      );
    };

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      try {
        await glossary.create(apiContext);
        await glossaryTerm.create(apiContext);
        await table.create(apiContext);
        await unassociatedTable.create(apiContext);

        // Positive control: an admin can associate the term via the bulk endpoint.
        const addResponse = await apiContext.put(
          `/api/v1/glossaryTerms/${glossaryTerm.responseData.id}/assets/add`,
          { data: assetsPayload() }
        );

        expect(addResponse.status(), await addResponse.text()).toBe(200);

        // View-only user: no default role, an explicit ViewAll-only policy.
        await viewOnlyUser.create(apiContext, false);
        const policyResponse = await viewOnlyPolicy.create(
          apiContext,
          VIEW_ALL_RULE
        );
        const roleResponse = await viewOnlyRole.create(apiContext, [
          policyResponse.fullyQualifiedName ?? policyResponse.name,
        ]);
        await viewOnlyUser.patch({
          apiContext,
          patchData: [
            {
              op: 'add',
              path: '/roles/0',
              value: {
                id: roleResponse.id,
                type: 'role',
                name: roleResponse.name,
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
        await glossary.delete(apiContext);
        await table.delete(apiContext);
        await unassociatedTable.delete(apiContext);
        await viewOnlyUser.delete(apiContext);
        await viewOnlyRole.delete(apiContext);
        await viewOnlyPolicy.delete(apiContext);
      } finally {
        await afterAction();
      }
    });

    test(
      'view-only user cannot bulk remove the term from an asset',
      migratedTo.javaIT(
        'GlossaryTermResourceIT#test_bulkRemoveGlossaryFromAssets_deniedUser_isRefused'
      ),
      async ({ browser }) => {
        const page = await browser.newPage();
        await viewOnlyUser.signIn(page);
        const { apiContext, afterAction } = await getApiContext(page);

        try {
          const response = await apiContext.put(
            `/api/v1/glossaryTerms/${glossaryTerm.responseData.id}/assets/remove`,
            { data: assetsPayload() }
          );

          await expectAssetRefused(response, table);
          // Postcondition checked immediately: the denied remove left the term in place.
          expect(await tableHasGlossaryTerm(apiContext)).toBe(true);
        } finally {
          await afterAction();
          await page.close();
        }
      }
    );

    test(
      'view-only user cannot bulk add the term to an asset',
      migratedTo.javaIT(
        'GlossaryTermResourceIT#test_bulkAddGlossaryToAssets_deniedUser_isRefused'
      ),
      async ({ browser }) => {
        const page = await browser.newPage();
        await viewOnlyUser.signIn(page);
        const { apiContext, afterAction } = await getApiContext(page);

        try {
          const response = await apiContext.put(
            `/api/v1/glossaryTerms/${glossaryTerm.responseData.id}/assets/add`,
            { data: assetsPayloadFor(unassociatedTable) }
          );

          await expectAssetRefused(response, unassociatedTable);
          // Denied add on an unassociated asset must leave it unassociated.
          expect(
            await tableHasGlossaryTerm(apiContext, unassociatedTable)
          ).toBe(false);
        } finally {
          await afterAction();
          await page.close();
        }
      }
    );

    test(
      'admin can bulk remove and re-add the term',
      migratedTo.javaIT(
        'GlossaryTermResourceIT#test_bulkRemoveGlossaryFromAssets_dryRunFalse_removes'
      ),
      async ({ browser }) => {
        const { apiContext, afterAction } = await performAdminLogin(browser);

        try {
          const removeResponse = await apiContext.put(
            `/api/v1/glossaryTerms/${glossaryTerm.responseData.id}/assets/remove`,
            { data: assetsPayload() }
          );

          expect(removeResponse.status(), await removeResponse.text()).toBe(
            200
          );
          expect(await tableHasGlossaryTerm(apiContext)).toBe(false);

          // Re-add so afterAll cleanup starts from the associated state.
          const reAddResponse = await apiContext.put(
            `/api/v1/glossaryTerms/${glossaryTerm.responseData.id}/assets/add`,
            { data: assetsPayload() }
          );

          expect(reAddResponse.status(), await reAddResponse.text()).toBe(200);
          expect(await tableHasGlossaryTerm(apiContext)).toBe(true);
        } finally {
          await afterAction();
        }
      }
    );
  }
);
