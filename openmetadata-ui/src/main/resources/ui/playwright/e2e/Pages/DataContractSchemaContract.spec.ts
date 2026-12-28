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
import { APIRequestContext, expect } from '@playwright/test';
import { DOMAIN_TAGS } from '../../constant/config';
import { DatabaseServiceClass } from '../../support/entity/service/DatabaseServiceClass';
import { TableClass } from '../../support/entity/TableClass';
import { performAdminLogin } from '../../utils/admin';
import { deleteFixtureEntity, okJson } from '../../utils/apiResponse';
import { uuid } from '../../utils/common';
import {
  getEncodedFqn,
  waitForAllLoadersToDisappear,
} from '../../utils/entity';
import { test } from '../fixtures/pages';

interface Contract {
  id: string;
  name: string;
  fullyQualifiedName: string;
}

const createContract = async (
  apiContext: APIRequestContext,
  entity: { id: string; type: string },
  entityStatus: 'Draft' | 'Approved'
) =>
  okJson<Contract>(
    await apiContext.post('/api/v1/dataContracts', {
      data: { name: `pw-contract-${uuid()}`, entity, entityStatus },
    }),
    'Create data contract'
  );

test.describe(
  'Data contract on a database schema',
  { tag: [DOMAIN_TAGS.GOVERNANCE] },
  () => {
    // The table gets its own service, so the contract set on its schema
    // cannot leak into the shared schema other specs' tables live in.
    let approvedSchemaTable: TableClass;
    let approvedSchemaContract: Contract;

    test.beforeAll(async ({ browser }) => {
      approvedSchemaTable = new TableClass({
        service: new DatabaseServiceClass(),
      });
      const { apiContext, afterAction } = await performAdminLogin(browser);
      try {
        await approvedSchemaTable.create(apiContext);
        approvedSchemaContract = await createContract(
          apiContext,
          {
            id: approvedSchemaTable.schemaResponseData.id ?? '',
            type: 'databaseSchema',
          },
          'Approved'
        );
      } finally {
        await afterAction();
      }
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      try {
        if (approvedSchemaContract) {
          await deleteFixtureEntity(
            apiContext,
            `/api/v1/dataContracts/${approvedSchemaContract.id}?hardDelete=true`
          );
        }
        await approvedSchemaTable.delete(apiContext);
      } finally {
        await afterAction();
      }
    });

    // Real inheritance: the server copies the schema's contract onto the table
    // without its execution state, which a mocked response cannot prove.
    test('a table with an inherited contract that has not run shows it in Asset Health', async ({
      page,
    }) => {
      await page.goto(
        `/table/${getEncodedFqn(
          approvedSchemaTable.entityResponseData.fullyQualifiedName ?? ''
        )}`
      );
      await waitForAllLoadersToDisappear(page);
      const contractRow = page.getByTestId('asset-health-row-contract');

      await expect(contractRow).toContainText('Not run yet');
      await expect(contractRow).not.toContainText('No contract');
      await expect(page.getByTestId('asset-health-cta-contract')).toBeHidden();
    });
  }
);
