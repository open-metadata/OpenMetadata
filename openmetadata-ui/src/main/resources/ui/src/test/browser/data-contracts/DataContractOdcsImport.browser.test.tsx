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
 * Importing an ODCS document over an existing contract, from
 * playwright/e2e/Pages/DataContracts.spec.ts: the modal warns that a contract
 * exists, defaults to merge, and sends the mode the user picks. Real page,
 * real modal; only the network is mocked. What merge and replace keep is the
 * server's concern:
 * DataContractOdcsImportIT#testODCSYamlMergeKeepsWhatTheUpdateOmits and
 * #testODCSReplaceModeClearsPassthrough.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { RefreshFrequencyUnit } from '../../../generated/entity/data/dataContract';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import {
  ContractServer,
  CONTRACT_ID,
  serveDataContracts,
} from '../fixtures/dataContracts';
import { ADMIN } from '../fixtures/personas';
import { makeTable, TABLE_FQN } from '../fixtures/table';
import { scaled, suiteTimeout } from '../timeouts';
import { openActions, openContractTab } from './dataContract';

const UPDATE = `apiVersion: v3.1.0
kind: DataContract
id: merge-update
name: Updated via Import
version: "2.0.0"
status: active
description:
  purpose: Updated description
`;

const slaCard = () => page.getByTestId('contract-sla-card');

/** Opens the ODCS import modal over the existing contract and loads `yaml`. */
const openImport = async (yaml: string) => {
  await openActions();
  await userEvent.click(page.getByTestId('import-odcs-contract-button'));
  await userEvent.upload(
    page.getByTestId('file-upload-input'),
    new File([yaml], 'update.yaml', { type: 'application/yaml' })
  );

  await expect
    .element(page.getByTestId('existing-contract-warning'))
    .toBeVisible();
};

describe('ODCS import over an existing contract', suiteTimeout(120_000), () => {
  let server: ContractServer;

  beforeEach(async () => {
    const table = { id: makeTable().id, type: 'table' };
    server = serveDataContracts(
      { ...table, fullyQualifiedName: TABLE_FQN },
      // What the spec's first ODCS import (with an SLA) leaves stored.
      {
        id: CONTRACT_ID,
        name: 'ODCS Contract with SLA',
        fullyQualifiedName: `${TABLE_FQN}.dataContract_ODCS Contract with SLA`,
        entity: table,
        sla: {
          refreshFrequency: { interval: 24, unit: RefreshFrequencyUnit.Hour },
        },
      }
    );
    await mountEntityPage(entityConfig('Table'), ADMIN);
    await openContractTab();

    await expect.element(slaCard()).toBeVisible();
  }, scaled(90_000));

  test('ODCS Import Modal with Merge Mode should preserve existing contract ID', async () => {
    await openImport(UPDATE);

    await expect.element(page.getByTestId('import-mode-merge')).toBeVisible();
    await expect
      .element(page.getByCSS('input[type="radio"][value="merge"]'))
      .toBeChecked();

    await userEvent.click(page.getByTestId('import-button'));

    await expect.poll(() => server.imports.length).toBe(1);
    expect(server.imports[0].params.get('mode')).toBe('merge');
    expect(server.imports[0].body).toBe(UPDATE);
    expect(server.current()?.id).toBe(CONTRACT_ID);
    await expect.element(page.getByText('Updated description')).toBeVisible();
    await expect.element(slaCard()).toBeVisible();
  });

  test('ODCS Import Modal with Replace Mode should overwrite all fields', async () => {
    await openImport(UPDATE);
    await userEvent.click(page.getByTestId('import-mode-replace'));
    await userEvent.click(page.getByTestId('import-button'));

    await expect.poll(() => server.imports.length).toBe(1);
    expect(server.imports[0].params.get('mode')).toBe('replace');
    await expect.element(page.getByText('Updated description')).toBeVisible();
    await expect.element(slaCard()).not.toBeInTheDocument();
  });
});
