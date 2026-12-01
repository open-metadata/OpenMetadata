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
 * The Schema tab of the contract editor, from playwright/e2e/Pages/DataContracts.spec.ts:
 * selecting columns across pages and keeping the selection through saves,
 * nested columns that cannot be selected, and a contract whose columns the
 * table renamed. Real page, real editor; only the network is mocked. Whether
 * a renamed column fails the contract is the server's concern:
 * DataContractSemanticsRuleIT#schemaFailsForRenamedColumnsUntilTheContractFollowsThem.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DataContract } from '../../../generated/entity/data/dataContract';
import { Column, DataType } from '../../../generated/entity/data/table';
import {
  ContractExecutionStatus,
  DataContractResult,
} from '../../../generated/entity/datacontract/dataContractResult';
import { entityConfig, mountEntityPage } from '../entity-matrix/entityMatrix';
import { UNTOUCHED } from '../fixtures/dataAssets';
import {
  contractResult,
  ContractServer,
  CONTRACT_ID,
  serveDataContracts,
} from '../fixtures/dataContracts';
import { ADMIN } from '../fixtures/personas';
import {
  ALL_COLUMNS,
  makeColumn,
  makeTable,
  serveColumns,
  TABLE_FQN,
} from '../fixtures/table';
import { EMPTY_LIST, worker } from '../msw';
import { scaled, suiteTimeout } from '../timeouts';
import {
  editorTab,
  fillContractName,
  openContractTab,
  pickAction,
  saveButton,
  selectAll,
  setPageSelected,
  startNewContract,
} from './dataContract';

const TABLE_REF = {
  id: makeTable().id,
  type: 'table',
  fullyQualifiedName: TABLE_FQN,
};
const CONTRACT_FQN = `${TABLE_FQN}.dataContract_schema_contract`;

/**
 * Mounts the table page with `columns`, then opens its Contract tab. The
 * contract's latest result is seeded first: the tab reads it once, as it
 * renders.
 */
const mountTable = async (
  columns: Column[],
  contract?: DataContract,
  latest?: DataContractResult
) => {
  const server = serveDataContracts(TABLE_REF, contract);
  server.setLatestResult(latest);
  await mountEntityPage(
    {
      ...entityConfig('Table'),
      make: () => makeTable({ ...UNTOUCHED, columns }),
      serveExtras: () => {
        worker.use(
          http.get('/api/v1/queries', () => HttpResponse.json(EMPTY_LIST))
        );
        serveColumns('tables', columns);
      },
    },
    ADMIN
  );
  await openContractTab();

  return server;
};

const row = (fqn: string) => page.getByCSS(`[data-row-key="${fqn}"]`);
const toggleRow = (fqn: string) =>
  userEvent.click(row(fqn).getByCSS('label[slot="selection"]'));
const fqnsOf = (columns?: { fullyQualifiedName?: string }[]) =>
  (columns ?? []).map((c) => c.fullyQualifiedName);

const openSchemaTab = async () => {
  await userEvent.click(editorTab('Schema'));

  await expect.element(selectAll()).toBeVisible();
};

describe('Contract schema', suiteTimeout(120_000), () => {
  describe('across pages', () => {
    let server: ContractServer;

    beforeEach(async () => {
      server = await mountTable(ALL_COLUMNS);
    }, scaled(90_000));

    test('Pagination in Schema Tab with Selection Persistent', async () => {
      await startNewContract();
      await fillContractName('schema_contract');
      await openSchemaTab();

      // The schema tab pages its columns 15 at a time.
      const shown = () =>
        page
          .getByCSS('[data-row-key]')
          .elements()
          .map((el) => el.getAttribute('data-row-key'));
      const [page1, page2, page3] = [0, 1, 2].map((n) =>
        fqnsOf(ALL_COLUMNS.slice(n * 15, n * 15 + 15))
      );

      await expect.poll(shown).toEqual(page1);

      await setPageSelected(true);
      await userEvent.click(page.getByTestId('next'));

      await expect.poll(shown).toEqual(page2);

      await setPageSelected(true);
      await userEvent.click(page.getByTestId('next'));

      await expect.poll(shown).toEqual(page3);

      await setPageSelected(true);
      await setPageSelected(false);

      await expect.element(page.getByTestId('pagination')).toBeVisible();

      await userEvent.click(saveButton());

      await expect.poll(() => server.creates.length).toBe(1);
      expect(fqnsOf(server.creates[0].schema)).toEqual([...page1, ...page2]);

      // Reopened, the first page shows as selected; deselecting it keeps page 2.
      await pickAction('contract-edit-button');
      await openSchemaTab();

      await expect
        .poll(() => (selectAll().element() as HTMLInputElement).checked)
        .toBe(true);

      await setPageSelected(false);
      await userEvent.click(saveButton());

      await expect.poll(() => server.patches.length).toBe(1);
      expect(fqnsOf(server.current()?.schema)).toEqual(page2);

      // Five rows picked again on page 1 stay selected once saved.
      await pickAction('contract-edit-button');
      await openSchemaTab();
      const five = page1.slice(0, 5) as string[];
      for (const fqn of five) {
        await toggleRow(fqn);
      }
      await userEvent.click(saveButton());

      await expect.poll(() => server.patches.length).toBe(2);
      expect(fqnsOf(server.current()?.schema)).toEqual(
        expect.arrayContaining(five)
      );

      await pickAction('contract-edit-button');
      await openSchemaTab();

      for (const fqn of five) {
        await expect.element(row(fqn)).toHaveAttribute('aria-selected', 'true');
      }
    });
  });

  describe('nested columns', () => {
    const struct = makeColumn(1, {
      dataType: DataType.Struct,
      children: [
        makeColumn(2, {
          fullyQualifiedName: `${TABLE_FQN}.order_col_001.order_col_002`,
          dataType: DataType.Struct,
          children: [
            makeColumn(3, {
              fullyQualifiedName: `${TABLE_FQN}.order_col_001.order_col_002.order_col_003`,
            }),
          ],
        }),
      ],
    });
    const flat = makeColumn(4);

    beforeEach(async () => {
      await mountTable([flat, struct]);
    }, scaled(90_000));

    test('Nested Column should not be selectable', async () => {
      await startNewContract();
      await fillContractName('schema_contract');
      await openSchemaTab();
      await toggleRow(flat.fullyQualifiedName ?? '');

      await expect
        .element(row(flat.fullyQualifiedName ?? ''))
        .toHaveAttribute('aria-selected', 'true');

      const nested = struct.children?.[0];
      const deepest = nested?.children?.[0];

      await expect
        .element(row(nested?.fullyQualifiedName ?? ''))
        .not.toBeInTheDocument();

      // The rows are react-aria pressables: a pointer click on the expand
      // icon would press (select) the row too, so fire the icon's own click.
      const expand = (fqn?: string) =>
        (
          row(fqn ?? '')
            .getByTestId('expand-icon')
            .element() as HTMLElement
        ).click();
      expand(struct.fullyQualifiedName);

      await expect.element(row(nested?.fullyQualifiedName ?? '')).toBeVisible();

      expand(nested?.fullyQualifiedName);

      for (const child of [nested, deepest]) {
        await expect
          .element(
            row(child?.fullyQualifiedName ?? '').getByCSS(
              'input[type="checkbox"]'
            )
          )
          .toBeDisabled();
      }
    });
  });

  describe('columns the table renamed', () => {
    const [kept, old0, old1] = [3, 1, 2].map((n) => makeColumn(n));
    const renamed = [0, 1].map((n) =>
      makeColumn(10 + n, {
        name: `new_column_${n}`,
        fullyQualifiedName: `${TABLE_FQN}.new_column_${n}`,
      })
    );
    let server: ContractServer;

    beforeEach(async () => {
      server = await mountTable(
        [...renamed, kept],
        {
          id: CONTRACT_ID,
          name: 'schema_contract',
          fullyQualifiedName: CONTRACT_FQN,
          entity: TABLE_REF,
          schema: [old0, old1, kept],
          latestResult: {
            resultId: '0a8f0c1e-0000-4000-8000-00000000c101',
            status: ContractExecutionStatus.Failed,
            timestamp: 1_767_225_600_000,
          },
        },
        {
          ...contractResult(CONTRACT_FQN, ContractExecutionStatus.Failed),
          schemaValidation: {
            total: 3,
            passed: 1,
            failed: 2,
            failedFields: [old0.name, old1.name],
          },
        }
      );
    }, scaled(90_000));

    test('Operation on Old Schema Columns Contract', async () => {
      await expect
        .element(page.getByTestId('contract-status-card-item-schema-status'))
        .toHaveTextContent('Failed');

      for (const { name } of [old0, old1]) {
        await expect
          .element(page.getByTestId(`schema-column-${name}-failed`))
          .toBeVisible();
      }

      await pickAction('contract-edit-button');
      await openSchemaTab();
      for (const column of [old0, old1, ...renamed]) {
        await toggleRow(column.fullyQualifiedName ?? '');
      }
      await userEvent.click(saveButton());

      await expect.poll(() => server.patches.length).toBe(1);
      expect(fqnsOf(server.current()?.schema).sort()).toEqual(
        fqnsOf([kept, ...renamed]).sort()
      );
    });
  });
});
