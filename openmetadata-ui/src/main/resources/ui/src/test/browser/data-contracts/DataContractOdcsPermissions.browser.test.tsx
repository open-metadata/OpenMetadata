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
 * The page side of playwright/e2e/Pages/ODCSImportExportPermissions.spec.ts:
 * which import and export actions a table's Contract tab offers each persona.
 * Over a contract, the imports need EditAll on that contract; on an empty tab
 * they need Create on dataContract (ContractTab). Both exports are offered to
 * everyone who can see the contract. Each persona serves the permissions its
 * seeded or spec-created policy produces.
 */
import { afterEach, beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DataContract } from '../../../generated/entity/data/dataContract';
import { Operation } from '../../../generated/entity/policies/policy';
import { queryClient } from '../../../queryClient';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import {
  ContractServer,
  CONTRACT_ID,
  serveDataContracts,
} from '../fixtures/dataContracts';
import {
  ADMIN,
  DATA_CONSUMER,
  DATA_STEWARD,
  Persona,
} from '../fixtures/personas';
import { makeTable, TABLE_FQN } from '../fixtures/table';
import { withToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import { openActions, openContractTab, recordDownloads } from './dataContract';

/** The spec's DATA_CONTRACT_EDIT_RULES: EditAll and Create on dataContract, ViewAll on all. */
const CONTRACT_EDITOR: Persona = {
  user: DATA_CONSUMER.user,
  allowed: [Operation.ViewAll],
  allowedOn: {
    dataContract: [
      Operation.ViewAll,
      Operation.ViewBasic,
      Operation.EditAll,
      Operation.Create,
      Operation.Delete,
    ],
  },
};

/** The spec's DATA_CONTRACT_VIEW_ONLY_RULES: view dataContract, ViewAll on all. */
const CONTRACT_VIEWER: Persona = {
  user: DATA_CONSUMER.user,
  allowed: [Operation.ViewAll],
  allowedOn: { dataContract: [Operation.ViewAll, Operation.ViewBasic] },
};

const PERSONAS: Array<[string, Persona, boolean]> = [
  ['an admin', ADMIN, true],
  ['a Data Consumer', DATA_CONSUMER, false],
  ['a Data Steward', DATA_STEWARD, false],
  ['a user with EditAll on data contracts', CONTRACT_EDITOR, true],
  ['a user who can only view data contracts', CONTRACT_VIEWER, false],
];

const TABLE = {
  id: makeTable().id,
  type: 'table',
  fullyQualifiedName: TABLE_FQN,
};

const STORED: DataContract = {
  id: CONTRACT_ID,
  name: 'Permission Contract',
  fullyQualifiedName: `${TABLE_FQN}.dataContract_Permission Contract`,
  entity: { id: TABLE.id, type: 'table' },
  description: 'Test contract for permission testing',
  updatedAt: 1_767_225_600_000,
  updatedBy: 'admin',
};

const BASIC_YAML = `apiVersion: v3.1.0
kind: DataContract
id: basic-contract
name: Orders Basic Contract
version: "1.0.0"
status: active
`;

const IMPORTS = [
  'import-odcs-contract-button',
  'import-openmetadata-contract-button',
];
const EXPORTS = ['export-odcs-contract-button', 'export-contract-button'];

let server: ContractServer;

/**
 * Mounts the table's Contract tab as `persona`. The tab shows a loader until
 * the permission lookup answers, so once the contract or the placeholder is
 * shown its controls are the persona's.
 */
const mount = async (persona: Persona, stored?: DataContract) => {
  // Permissions are cached on the app's client across a file's tests.
  queryClient.clear();
  server = serveDataContracts(TABLE, stored);
  await mountEntityPage(entityConfig('Table'), persona, withToasts());
  await openContractTab();

  await expect
    .element(
      page
        .getByTestId(stored ? 'contract-title' : 'no-data-placeholder')
        .first()
    )
    .toBeVisible();
};

describe('ODCS import and export permissions', suiteTimeout(120_000), () => {
  describe.each(PERSONAS)('%s, over a contract', (_who, persona, canImport) => {
    let downloads: ReturnType<typeof recordDownloads>;

    beforeEach(async () => {
      downloads = recordDownloads();
      await mount(persona, STORED);
    }, scaled(90_000));

    afterEach(() => {
      downloads.stop();
    });

    test(`the actions menu offers both exports${
      canImport ? ' and both imports' : ', and no import'
    }`, async () => {
      await openActions();

      for (const action of EXPORTS) {
        await expect.element(page.getByTestId(action)).toBeVisible();
      }
      for (const action of IMPORTS) {
        if (canImport) {
          await expect.element(page.getByTestId(action)).toBeVisible();
        } else {
          await expect
            .element(page.getByTestId(action))
            .not.toBeInTheDocument();
        }
      }
    });

    test('ODCS export asks the server for the YAML and downloads it', async () => {
      await openActions();
      await userEvent.click(page.getByTestId('export-odcs-contract-button'));
      await userEvent.click(
        page.getByTestId('odcs-export-modal').getByTestId('confirm-odcs-export')
      );

      await expect
        .poll(() => server.exports.map((e) => e.path))
        .toEqual([`/api/v1/dataContracts/${CONTRACT_ID}/odcs/yaml`]);
      await expect.poll(() => downloads.files).toHaveLength(1);

      expect(downloads.files[0]).toMatch(/\.yaml$/);
      await expect
        .element(page.getByText('ODCS Contract exported successfully'))
        .toBeVisible();
    });
  });

  describe.each(PERSONAS.filter(([, , canImport]) => canImport))(
    '%s, on a table with no contract',
    (_who, persona) => {
      beforeEach(async () => {
        await mount(persona);
      }, scaled(90_000));

      test('imports an ODCS document and the tab shows the stored contract', async () => {
        await userEvent.click(page.getByTestId('add-contract-button'));
        await userEvent.click(page.getByTestId('import-odcs-contract-button'));
        await userEvent.upload(
          page.getByTestId('file-upload-input'),
          new File([BASIC_YAML], 'import.yaml', { type: 'application/yaml' })
        );

        await expect.element(page.getByTestId('import-button')).toBeEnabled();

        await userEvent.click(page.getByTestId('import-button'));

        await expect.poll(() => server.imports.length).toBe(1);

        expect(server.imports[0].path).toBe('/api/v1/dataContracts/odcs/yaml');
        expect(server.imports[0].body).toBe(BASIC_YAML);
        await expect
          .element(page.getByTestId('contract-title'))
          .toHaveTextContent(/Orders Basic Contract/);
      });
    }
  );

  describe.each(PERSONAS.filter(([, , canImport]) => !canImport))(
    '%s, on a table with no contract',
    (_who, persona) => {
      beforeEach(async () => {
        await mount(persona);
      }, scaled(90_000));

      test('the empty tab offers no way to add or import a contract', async () => {
        await expect
          .element(page.getByTestId('add-contract-button'))
          .not.toBeInTheDocument();
        await expect
          .element(page.getByTestId('import-odcs-contract-button'))
          .not.toBeInTheDocument();
      });
    }
  );
});
