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
 * Exporting ODCS from the Contract tab of a table that has no contract of its
 * own and shows the one it inherits from its data product. The inherited
 * contract is a copy of the data product's with only `entity` re-pointed
 * (DataContractRepository.getEffectiveDataContract), so it still carries the
 * data product contract's id: an export keyed by that id downloads the data
 * product's contract instead of the table's. Real page, real modal; only the
 * network is mocked. What the export holds is the server's concern:
 * DataContractResourceIT#testODCSEffectiveExportOfInheritedOnlyTableDescribesTheTable.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  DataContract,
  EntityStatus,
} from '../../../generated/entity/data/dataContract';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import { ContractServer, serveDataContracts } from '../fixtures/dataContracts';
import { uid } from '../fixtures/entities';
import { ADMIN } from '../fixtures/personas';
import { makeTable, TABLE_FQN } from '../fixtures/table';
import { networkIdle } from '../network';
import { scaled, suiteTimeout } from '../timeouts';
import { openContractTab, pickAction, recordDownloads } from './dataContract';

const TABLE_ID = makeTable().id;
const DATA_PRODUCT_CONTRACT_ID = uid('0a8f0c1e', 1);
const DATA_PRODUCT_CONTRACT_NAME = 'Sales data product contract';

const tableRef = {
  id: TABLE_ID,
  type: 'table',
  fullyQualifiedName: TABLE_FQN,
};

const inheritedContract: DataContract = {
  id: DATA_PRODUCT_CONTRACT_ID,
  name: DATA_PRODUCT_CONTRACT_NAME,
  displayName: DATA_PRODUCT_CONTRACT_NAME,
  fullyQualifiedName: `Sales.dataContract_${DATA_PRODUCT_CONTRACT_NAME}`,
  entity: tableRef,
  entityStatus: EntityStatus.Draft,
  termsOfUse: { content: 'Terms the data product sets', inherited: true },
  inherited: true,
  version: 0.1,
  deleted: false,
};

describe('ODCS export of an inherited contract', suiteTimeout(120_000), () => {
  let server: ContractServer;

  beforeEach(async () => {
    server = serveDataContracts(tableRef, inheritedContract);
    await mountEntityPage(entityConfig('Table'), ADMIN);
    await openContractTab();

    // The tab's first open also loads the lazy contract view; cold, that can
    // pass the 10 s default.
    await expect
      .element(page.getByTestId('contract-title'), { timeout: scaled(30_000) })
      .toHaveTextContent(DATA_PRODUCT_CONTRACT_NAME);
  }, scaled(90_000));

  test('exports the contract enforced on the table, not the data product contract it inherits', async () => {
    expect(DATA_PRODUCT_CONTRACT_ID).not.toBe(TABLE_ID);

    await expect
      .element(
        page.getByTestId('contract-header-container').getByCSS('.inherit-icon')
      )
      .toBeVisible();

    const downloads = recordDownloads();
    await pickAction('export-odcs-contract-button');
    const modal = page.getByTestId('odcs-export-modal');
    await userEvent.click(modal.getByTestId('confirm-odcs-export'));

    await expect
      .poll(() => downloads.files)
      .toEqual([`${DATA_PRODUCT_CONTRACT_NAME}.odcs.yaml`]);
    await expect.element(modal).not.toBeInTheDocument();

    // A second, by-id request would only be final once the page is quiet.
    await networkIdle();
    downloads.stop();

    expect(server.exports.map((exported) => exported.path)).toEqual([
      '/api/v1/dataContracts/entity/odcs/yaml',
    ]);
    expect(Object.fromEntries(server.exports[0].params)).toEqual({
      entityId: TABLE_ID,
      entityType: 'table',
      odcsVersion: 'v3.1.0',
    });
  });
});
