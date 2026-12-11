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

/**
 * The Contract tab header carries the APPROVED stamp only for an approved
 * contract; a draft, in-review or rejected one shows just its status badge.
 */
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import {
    DataContract,
    EntityStatus
} from '../../../generated/entity/data/dataContract';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import { CONTRACT_ID, serveDataContracts } from '../fixtures/dataContracts';
import { ADMIN } from '../fixtures/personas';
import { makeTable, TABLE_FQN } from '../fixtures/table';
import { scaled, suiteTimeout } from '../timeouts';
import { openContractTab } from './dataContract';

const TABLE = {
  id: makeTable().id,
  type: 'table',
  fullyQualifiedName: TABLE_FQN,
};

const contract = (entityStatus: EntityStatus): DataContract =>
  ({
    id: CONTRACT_ID,
    name: 'stamp_contract',
    fullyQualifiedName: `${TABLE_FQN}.dataContract_stamp_contract`,
    entity: TABLE,
    entityStatus,
    version: 0.1,
    deleted: false,
  } as DataContract);

const mount = async (entityStatus: EntityStatus) => {
  serveDataContracts(TABLE, contract(entityStatus));
  await mountEntityPage(entityConfig('Table'), ADMIN);
  await openContractTab();

  await expect
    .element(page.getByTestId('contract-title'), { timeout: scaled(30_000) })
    .toHaveTextContent('stamp_contract');
};

const stamp = () => page.getByTestId('contract-approved-stamp');

describe('Contract header approval stamp', suiteTimeout(120_000), () => {
  test('an approved contract shows the APPROVED stamp', async () => {
    await mount(EntityStatus.Approved);

    await expect.element(stamp()).toBeVisible();
  });

  for (const status of [
    EntityStatus.Draft,
    EntityStatus.InReview,
    EntityStatus.Rejected,
  ]) {
    test(`a ${status} contract shows its status without the stamp`, async () => {
      await mount(status);

      await expect
        .element(page.getByTestId('contract-header-container'))
        .toHaveTextContent(status);
      await expect.element(stamp()).not.toBeInTheDocument();
    });
  }
});
