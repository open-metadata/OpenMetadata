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
 * A table's Contract tab when its data product has an approved contract, from
 * playwright/e2e/Pages/DataContractInheritance.spec.ts: the inherited parts
 * are marked, editing an inherited contract creates the asset's own, an SLA
 * added over an inherited one is a JSON-patch `add`, an inherited contract
 * runs by entity and cannot be deleted, and deleting the asset's own contract
 * shows the inherited one again. Real page; only the network is mocked. What
 * the server answers is DataContractInheritanceIT.
 */
import { ToastProvider, toastQueue } from '@openmetadata/ui-core-components';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
    DataContract,
    EntityStatus
} from '../../../generated/entity/data/dataContract';
import { pickSelect } from '../advanced-search/queryBuilder';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import {
    ContractServer,
    CONTRACT_ID,
    serveDataContracts
} from '../fixtures/dataContracts';
import { ADMIN } from '../fixtures/personas';
import { makeTable, TABLE_FQN } from '../fixtures/table';
import { scaled, suiteTimeout } from '../timeouts';
import {
    editor,
    editorTab,
    fillContractName,
    openActions,
    openContractTab,
    pickAction,
    saveButton
} from './dataContract';
import { InheritanceServer, serveInheritedContract } from './inheritance';

const TABLE = {
  id: makeTable().id,
  type: 'table',
  fullyQualifiedName: TABLE_FQN,
};
const TERMS = 'Data Product terms of service';
const PRODUCT_RULE = 'Product rule';
const ASSET_RULE = 'Asset rule';
const RULE = '{"and":[{"!=":[{"var":"description"},null]}]}';

const PRODUCT_CONTRACT: DataContract = {
  id: '0a8f0c1e-0000-4000-8000-00000000c002',
  name: 'dp_contract',
  fullyQualifiedName: 'pw_product.dataContract_dp_contract',
  entity: {
    id: '0a8f0c1e-0000-4000-8000-00000000d001',
    type: 'dataProduct',
    fullyQualifiedName: 'pw_product',
  },
  entityStatus: EntityStatus.Approved,
  termsOfUse: { content: TERMS },
  sla: { refreshFrequency: { interval: 1, unit: 'hour' } },
  semantics: [
    {
      name: PRODUCT_RULE,
      description: 'From the product',
      enabled: true,
      rule: RULE,
    },
  ] as DataContract['semantics'],
} as DataContract;

const assetContract = (overrides: Partial<DataContract> = {}): DataContract =>
  ({
    id: CONTRACT_ID,
    name: 'asset_contract',
    fullyQualifiedName: `${TABLE_FQN}.dataContract_asset_contract`,
    entity: TABLE,
    entityStatus: EntityStatus.Draft,
    version: 0.1,
    deleted: false,
    ...overrides,
  } as DataContract);

const title = () => page.getByTestId('contract-title');
const headerIcon = () =>
  page.getByTestId('contract-header-container').getByCSS('.inherit-icon');
const termsCard = () =>
  page.getByCSS('.contract-card-items').filter({ hasText: 'Terms of Service' });
const slaCard = () => page.getByTestId('contract-sla-card');
const semanticsCard = () => page.getByTestId('semantics-card');

afterEach(() => {
  toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
});

describe(
  'Contract inherited from a data product',
  suiteTimeout(120_000),
  () => {
    let server: ContractServer;
    let inheritance: InheritanceServer;

    const mount = async (own?: DataContract) => {
      server = serveDataContracts(TABLE, own);
      inheritance = serveInheritedContract(server, TABLE, PRODUCT_CONTRACT);
      // The app's toast host (AppContainer) is outside the router renderApp mounts.
      await mountEntityPage(entityConfig('Table'), ADMIN, {
        wrap: (app) => (
          <>
            <ToastProvider />
            {app}
          </>
        ),
      });
      await openContractTab();

      await expect.element(title(), { timeout: scaled(30_000) }).toBeVisible();
    };

    /** From the actions menu, opens the editor on the contract shown. */
    const edit = async () => {
      await pickAction('contract-edit-button');

      await expect.element(editor()).toBeVisible();
    };

    test('marks every part of a contract inherited whole', async () => {
      await mount();

      await expect.element(title()).toHaveTextContent(PRODUCT_CONTRACT.name);
      await expect.element(headerIcon()).toBeVisible();
      await expect.element(termsCard().getByCSS('.inherit-icon')).toBeVisible();
      await expect.element(slaCard().getByCSS('.inherit-icon')).toBeVisible();
      await expect
        .element(semanticsCard().getByCSS('.inherit-icon'))
        .toBeVisible();
    });

    test('merges the asset contract with the parts it inherits', async () => {
      await mount(
        assetContract({
          semantics: [
            { name: ASSET_RULE, description: 'Own', enabled: true, rule: RULE },
          ] as DataContract['semantics'],
        })
      );

      await expect.element(title()).toHaveTextContent('asset_contract');
      await expect.element(headerIcon()).not.toBeInTheDocument();
      await expect.element(termsCard().getByCSS('.inherit-icon')).toBeVisible();
      await expect.element(slaCard().getByCSS('.inherit-icon')).toBeVisible();
      await expect
        .element(semanticsCard().getByText(ASSET_RULE, { exact: true }))
        .toBeVisible();
      await expect
        .element(semanticsCard().getByText(PRODUCT_RULE, { exact: true }))
        .toBeVisible();
      // Only the product's rule is marked.
      expect(semanticsCard().getByCSS('.inherit-icon').all()).toHaveLength(1);
    });

    test('editing an inherited contract creates the asset its own', async () => {
      await mount();
      await edit();

      // A new contract, not the product's.
      await expect
        .element(page.getByTestId('contract-name').getByRole('textbox'))
        .toHaveValue('');

      await fillContractName('new_asset_contract');
      await userEvent.click(saveButton());

      await expect.poll(() => server.creates.length).toBe(1);
      expect(server.creates[0]).toMatchObject({
        name: 'new_asset_contract',
        entity: { id: TABLE.id, type: 'table' },
      });
      expect(server.patches).toEqual([]);
      await expect.element(title()).toHaveTextContent('new_asset_contract');
      await expect.element(headerIcon()).not.toBeInTheDocument();
    });

    test('an SLA added over the inherited one is sent as an add', async () => {
      await mount();
      await edit();
      await fillContractName('asset_sla_contract');
      await userEvent.click(saveButton());

      await expect.poll(() => server.creates.length).toBe(1);
      // The new contract has no SLA of its own: the product's is still shown.
      await expect.element(slaCard().getByCSS('.inherit-icon')).toBeVisible();
      expect(server.creates[0].sla).toBeUndefined();

      await edit();
      await userEvent.click(editorTab('SLA'));
      await userEvent.fill(
        page.getByCSS('[data-testid="refresh-frequency-interval-input"] input'),
        '2'
      );
      await pickSelect(
        page.getByTestId('refresh-frequency-unit-select'),
        'Hour'
      );
      await userEvent.click(saveButton());

      await expect.poll(() => server.patches.length).toBe(1);

      const slaOps = server.patches[0].filter((op) =>
        op.path.startsWith('/sla')
      );

      expect(slaOps).toEqual([
        {
          op: 'add',
          path: '/sla',
          value: expect.objectContaining({
            refreshFrequency: { interval: 2, unit: 'hour' },
          }),
        },
      ]);
      await expect
        .element(slaCard())
        .toHaveTextContent(/updated within the last 2 hour/i);
      await expect
        .element(slaCard().getByCSS('.inherit-icon'))
        .not.toBeInTheDocument();
    });

    test('an inherited contract cannot be deleted', async () => {
      await mount();
      await openActions();

      await expect
        .element(page.getByTestId('delete-contract-button'))
        .toBeDisabled();
    });

    test('running an inherited contract validates it by its entity', async () => {
      await mount();
      await pickAction('contract-run-now-button');

      await expect
        .poll(() => inheritance.entityValidations)
        .toEqual([`table:${TABLE.id}`]);
      expect(server.validations).toEqual([]);
      await expect
        .element(page.getByText(/contract validation.*trigger.*successfully/i))
        .toBeVisible();
    });

    test('deleting the asset contract shows the inherited one again', async () => {
      await mount(assetContract());

      await expect.element(headerIcon()).not.toBeInTheDocument();

      await pickAction('delete-contract-button');
      await userEvent.click(page.getByTestId('confirm-button'));

      await expect.poll(() => server.deletes).toEqual([CONTRACT_ID]);
      await expect.element(title()).toHaveTextContent(PRODUCT_CONTRACT.name);
      await expect.element(headerIcon()).toBeVisible();
      await expect.element(termsCard()).toHaveTextContent(TERMS);
    });
  }
);
