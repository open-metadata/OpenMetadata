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
 * The add and edit test case form (TestCaseFormDrawer), opened from a table's
 * Data Quality tab: for every seeded test definition, the fields it shows,
 * the parameter values the create POST sends and the values an edit PATCHes.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CreateTestCase } from '../../../../generated/api/tests/createTestCase';
import {
  DatabaseServiceType,
  DataType,
} from '../../../../generated/entity/data/table';
import {
  TestCase,
  TestCaseParameterValue,
} from '../../../../generated/tests/testCase';
import { TestDefinition } from '../../../../generated/tests/testDefinition';
import { replaceEditorText } from '../../entity-matrix/entityMatrix';
import {
  makeTestCase,
  serveDataQualityReport,
  serveTestCasePage,
  serveTestCases,
  serveTestCaseWrites,
  serveTestSuitePipelines,
  serveTestSuites,
} from '../../fixtures/dataQuality';
import { serveEntity } from '../../fixtures/entityPage';
import { serveSearch } from '../../fixtures/paging';
import {
  ADMIN,
  DATA_CONSUMER,
  DATA_STEWARD,
  Persona,
  servePersona,
} from '../../fixtures/personas';
import { makeColumn, makeTable } from '../../fixtures/table';
import {
  SEEDED_TEST_DEFINITIONS,
  serveTestDefinitions,
} from '../../fixtures/testDefinitions';
import { EMPTY_LIST, worker } from '../../msw';
import { networkIdle } from '../../network';
import { currentUrl, renderAiApp, renderApp } from '../../renderWithApp';
import { scaled, suiteTimeout } from '../../timeouts';
import {
  byId,
  byTestId,
  fillParams,
  openAddForm,
  openTableDataQuality,
  option,
  param,
  pick,
  SUITE,
  TABLE,
} from './testCaseForm';

/** The second table a Table Difference test compares with, found by search. */
const TABLE2 = makeTable({
  id: '8f6b4c2e-1d1a-4c55-9a43-2f4f0f2d9a12',
  name: 'customers',
  fullyQualifiedName: 'sample_data.ecommerce_db.shopify.customers',
  serviceType: DatabaseServiceType.BigQuery,
  columns: [
    makeColumn(11, { name: 'customer_id', dataType: DataType.Int }),
    makeColumn(12, { name: 'customer_name', dataType: DataType.Varchar }),
  ],
});

const valuesOf = (parameterValues: TestCaseParameterValue[] = []) =>
  Object.fromEntries(parameterValues.map(({ name, value }) => [name, value]));

const openEdit = async (name: string) => {
  await userEvent.click(byTestId(`action-dropdown-${name}`));
  await userEvent.click(byTestId(`edit-${name}`));

  await expect
    .element(byTestId('form-heading'))
    .toHaveTextContent(`Edit ${name}`);
  await expect.element(byId('root/name')).toHaveValue(name);
};

/** The Form Hint beside the form explains the field last focused. */
const expectHint = (heading: string) =>
  expect
    .element(
      page.getByRole('note', { includeHidden: true }).getByRole('heading', {
        name: heading,
        exact: true,
        includeHidden: true,
      })
    )
    .toBeVisible();

interface DefinitionRow {
  label: string;
  name: string;
  /** Column-level definitions run on this column. */
  column?: string;
  /** Parameter values typed on create, then on edit. */
  create?: Record<string, string>;
  update?: Record<string, string>;
  /** Steps beyond typing parameters (lists, selects, switches, other fields). */
  fillCreate?: () => Promise<void>;
  fillUpdate?: () => Promise<void>;
  /** Parameter values the POST sends, and that the test case holds after the PATCH. */
  sent: Record<string, string | boolean>;
  patched: Record<string, string | boolean>;
  /** Other fields the POST sends, and the test case holds after the PATCH. */
  createdFields?: Partial<CreateTestCase>;
  patchedFields?: Partial<TestCase>;
  /** Checks on the form reopened after the PATCH. */
  reopened?: () => Promise<void>;
}

const between = (
  label: string,
  name: string,
  column: string | undefined,
  [minName, maxName]: [string, string],
  create: [string, string],
  update: [string, string]
): DefinitionRow => ({
  label,
  name,
  column,
  create: { [minName]: create[0], [maxName]: create[1] },
  update: { [minName]: update[0], [maxName]: update[1] },
  sent: { [minName]: create[0], [maxName]: create[1] },
  patched: { [minName]: update[0], [maxName]: update[1] },
});

const single = (
  label: string,
  name: string,
  column: string | undefined,
  paramName: string,
  create: string,
  update: string
): DefinitionRow => ({
  label,
  name,
  column,
  create: { [paramName]: create },
  update: { [paramName]: update },
  sent: { [paramName]: create },
  patched: { [paramName]: update },
});

/** Escape would close the drawer, so the multi-select closes on an outside click. */
const pickDimension = async (column: string) => {
  await pick(byId('root/dimensionColumns'), column);
  await userEvent.click(byTestId('form-heading'));

  await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();
};

const renameTo = (displayName: string) => async () => {
  await userEvent.fill(byId('root/displayName'), displayName);
};

/** Fills the list rows of an array parameter, adding a row after the first. */
const fillList = async (name: string, values: string[], from = 0) => {
  for (const [i, value] of values.entries()) {
    if (from + i > 0) {
      await userEvent.click(byTestId(`add-${name}`));
    }
    await userEvent.fill(param(`${name}_${from + i}_value`), value);
  }
};

const toggle = async (name: string, checked: boolean) => {
  // The react-aria Toggle's label takes the click for its hidden input.
  await userEvent.click(byTestId(`parameter-${name}`));

  await (checked
    ? expect.element(param(name)).toBeChecked()
    : expect.element(param(name)).not.toBeChecked());
};

const COLUMN_DEFINITIONS: DefinitionRow[] = [
  {
    label: 'Column Values To Be Not Null',
    name: 'id_column_values_to_be_not_null',
    column: 'user_id',
    // Dimensions belong to the Dimension Level card when creating, and are
    // offered on edit so one can be added later.
    fillCreate: async () => {
      expect(byTestId('dimensionColumns').query()).toBeNull();
      expect(byTestId('topDimensions').query()).toBeNull();

      await replaceEditorText(
        byTestId('description').getByCSS(
          '.om-block-editor[contenteditable="true"]'
        ),
        'New table test case for columnValuesToBeNotNull'
      );
    },
    createdFields: {
      description: '<p>New table test case for columnValuesToBeNotNull</p>',
    },
    fillUpdate: async () => {
      await expect.element(byTestId('topDimensions')).toBeVisible();

      await pickDimension('shop_id');
      await renameTo('ID Column Values To Be Not Null')();
    },
    sent: {},
    patched: {},
    patchedFields: {
      displayName: 'ID Column Values To Be Not Null',
      dimensionColumns: ['shop_id'],
    },
  },
  between(
    'Column Values To Be Between',
    'column_values_between',
    'shop_id',
    ['minValue', 'maxValue'],
    ['0', '1000'],
    ['10', '2000']
  ),
  {
    label: 'Column Values To Be Unique',
    name: 'column_values_unique',
    column: 'user_id',
    fillUpdate: renameTo('Column Values Should Be Unique'),
    sent: {},
    patched: {},
    patchedFields: { displayName: 'Column Values Should Be Unique' },
  },
  {
    label: 'Column Values To Be In Set',
    name: 'column_values_in_set',
    column: 'shop_id',
    fillCreate: async () => {
      await fillList('allowedValues', ['active', 'inactive']);
      await toggle('matchEnum', true);
    },
    fillUpdate: async () => {
      await fillList('allowedValues', ['open'], 2);
      await toggle('matchEnum', false);
    },
    sent: { allowedValues: '["active","inactive"]', matchEnum: true },
    patched: {
      allowedValues: '["active","inactive","open"]',
      matchEnum: 'false',
    },
    // The switched-off matchEnum survives a reopen.
    reopened: () => expect.element(param('matchEnum')).not.toBeChecked(),
  },
  {
    label: 'Column Values To Be Not In Set',
    name: 'column_values_not_in_set',
    column: 'shop_id',
    fillCreate: () => fillList('forbiddenValues', ['-1', '-999']),
    fillUpdate: () => fillList('forbiddenValues', ['-9999'], 2),
    sent: { forbiddenValues: '["-1","-999"]' },
    patched: { forbiddenValues: '["-1","-999","-9999"]' },
  },
  single(
    'Column Values To Match Regex Pattern',
    'column_values_match_regex',
    'name',
    'regex',
    '^[0-9]+$',
    '^[0-9]{1,5}$'
  ),
  single(
    'Column Values To Not Match Regex',
    'column_values_not_match_regex',
    'name',
    'forbiddenRegex',
    '[a-zA-Z]',
    '[^0-9]'
  ),
  between(
    'Column Value Max. To Be Between',
    'column_max_between',
    'shop_id',
    ['minValueForMaxInCol', 'maxValueForMaxInCol'],
    ['0', '10000'],
    ['100', '20000']
  ),
  between(
    'Column Value Min. To Be Between',
    'column_min_between',
    'shop_id',
    ['minValueForMinInCol', 'maxValueForMinInCol'],
    ['0', '100'],
    ['10', '200']
  ),
  between(
    'Column Value Mean To Be Between',
    'column_mean_between',
    'shop_id',
    ['minValueForMeanInCol', 'maxValueForMeanInCol'],
    ['0', '500'],
    ['50', '1000']
  ),
  between(
    'Column Value Median To Be Between',
    'column_median_between',
    'shop_id',
    ['minValueForMedianInCol', 'maxValueForMedianInCol'],
    ['0', '400'],
    ['100', '800']
  ),
  between(
    'Column Value Std Dev To Be Between',
    'column_stddev_between',
    'shop_id',
    ['minValueForStdDevInCol', 'maxValueForStdDevInCol'],
    ['0', '100'],
    ['5', '200']
  ),
  between(
    'Column Values Sum To Be Between',
    'column_sum_between',
    'shop_id',
    ['minValueForColSum', 'maxValueForColSum'],
    ['0', '100000'],
    ['1000', '200000']
  ),
  between(
    'Column Value Lengths To Be Between',
    'column_length_between',
    'name',
    ['minLength', 'maxLength'],
    ['1', '50'],
    ['5', '100']
  ),
  single(
    'Column Values Missing Count',
    'column_missing_count_equal',
    'user_id',
    'missingCountValue',
    '0',
    '5'
  ),
  {
    label: 'Column Values To Be At Expected Location',
    name: 'column_value_at_location',
    column: 'shop_id',
    fillCreate: async () => {
      await pick(param('locationReferenceType'), 'POSTAL_CODE');
      await fillParams({
        longitudeColumnName: 'longitudeColumnName',
        latitudeColumnName: 'latitudeColumnName',
        radius: '1000',
      });
    },
    update: {
      longitudeColumnName: 'Edit',
      latitudeColumnName: 'Edit',
      radius: '500',
    },
    sent: {
      locationReferenceType: 'POSTAL_CODE',
      longitudeColumnName: 'longitudeColumnName',
      latitudeColumnName: 'latitudeColumnName',
      radius: '1000',
    },
    patched: {
      locationReferenceType: 'POSTAL_CODE',
      longitudeColumnName: 'Edit',
      latitudeColumnName: 'Edit',
      radius: '500',
    },
  },
];

const TABLE_DEFINITIONS: DefinitionRow[] = [
  between(
    'Table Row Count To Be Between',
    'orders_row_count_between',
    undefined,
    ['minValue', 'maxValue'],
    ['10', '1000'],
    ['20', '2000']
  ),
  single(
    'Table Row Count To Equal',
    'orders_row_count_equal',
    undefined,
    'value',
    '100',
    '200'
  ),
  between(
    'Table Column Count To Be Between',
    'orders_column_count_between',
    undefined,
    ['minColValue', 'maxColValue'],
    ['3', '10'],
    ['5', '15']
  ),
  single(
    'Table Column Count To Equal',
    'orders_column_count_equal',
    undefined,
    'columnCount',
    '4',
    '5'
  ),
  single(
    'Table Column Name To Exist',
    'orders_column_name_exist',
    undefined,
    'columnName',
    'user_id',
    'shop_id'
  ),
  {
    label: 'Table Column Names To Match Set',
    name: 'orders_column_match_set',
    create: { columnNames: 'user_id,shop_id' },
    fillUpdate: async () => {
      await fillParams({ columnNames: 'user_id,shop_id,name' });
      await toggle('ordered', true);
    },
    sent: { columnNames: 'user_id,shop_id' },
    patched: { columnNames: 'user_id,shop_id,name', ordered: 'true' },
  },
  {
    label: 'Table Row Inserted Count To be Between',
    name: 'orders_row_inserted_between',
    fillCreate: async () => {
      await fillParams({
        min: '5',
        max: '500',
        rangeType: 'DAY',
        rangeInterval: '1',
      });
      await pick(param('columnName'), 'created_at');
    },
    update: { min: '10', max: '1000' },
    sent: {
      min: '5',
      max: '500',
      columnName: 'created_at',
      rangeType: 'DAY',
      rangeInterval: '1',
    },
    patched: {
      min: '10',
      max: '1000',
      columnName: 'created_at',
      rangeType: 'DAY',
      rangeInterval: '1',
    },
  },
];

/** Opens the add form on the table and picks the level, column, name and type. */
const startCreate = async ({
  label,
  name,
  column,
}: Pick<DefinitionRow, 'label' | 'name' | 'column'>) => {
  await openAddForm();
  if (column) {
    await userEvent.click(
      byTestId('select-table-card').getByText('Column Level')
    );
    await pick(byId('root/column'), column);

    await expectHint('Select Column');
  }
  await userEvent.fill(byTestId('test-case-name').getByRole('textbox'), name);

  await expectHint('Name');

  await userEvent.fill(byId('root/testType'), label);
  await userEvent.click(option(label));

  await expectHint('Select Test Type');
};

/** Creates, then opens the table's Data Quality tab, where the new test is listed. */
const submitCreate = async (name: string) => {
  await userEvent.click(byTestId('create-btn'));

  await expect.element(byTestId('test-case-form-v1')).not.toBeInTheDocument();

  await userEvent.click(page.getByRole('tab', { name: 'Data Quality' }));

  await expect.element(byTestId(name)).toBeVisible();
};

const submitEdit = async (patches: unknown[]) => {
  await userEvent.click(byTestId('create-btn'));

  await expect.poll(() => patches).toHaveLength(1);
  await expect.element(byTestId('test-case-form-v1')).not.toBeInTheDocument();
};

const deleteTestCase = async (name: string, deletes: string[]) => {
  await userEvent.click(byTestId(`action-dropdown-${name}`));
  await userEvent.click(byTestId(`delete-${name}`));
  await userEvent.click(byTestId('confirm-button'));

  await expect.element(byTestId(name)).not.toBeInTheDocument();
  expect(deletes).toEqual(['?hardDelete=true&recursive=true']);
};

describe(
  'Test case form from the table Data Quality tab',
  suiteTimeout(120_000),
  () => {
    test.each([...COLUMN_DEFINITIONS, ...TABLE_DEFINITIONS])(
      '$label: the POST sends the parameters, an edit PATCHes them',
      async (row) => {
        const { server, testCases } = await openTableDataQuality();
        await startCreate(row);
        await fillParams(row.create ?? {});
        await row.fillCreate?.();
        await submitCreate(row.name);

        expect(server.created).toHaveLength(1);
        expect(valuesOf(server.created[0].parameterValues)).toEqual(row.sent);
        expect(server.created[0]).toMatchObject(row.createdFields ?? {});

        await openEdit(row.name);
        await fillParams(row.update ?? {});
        await row.fillUpdate?.();
        await submitEdit(server.patches);

        expect(valuesOf(testCases[0].parameterValues)).toEqual(row.patched);
        expect(testCases[0]).toMatchObject(row.patchedFields ?? {});

        if (row.reopened) {
          await openEdit(row.name);
          await row.reopened();
          await userEvent.click(byTestId('cancel-btn'));

          await expect
            .element(byTestId('test-case-form-v1'))
            .not.toBeInTheDocument();
        }

        await deleteTestCase(row.name, server.deletes);
      }
    );

    test('Table Difference: table2 from search, key and use columns; edit adds rows', async () => {
      const { server, testCases } = await openTableDataQuality();
      serveSearch('table', [TABLE, TABLE2]);
      const name = 'orders_table_diff';
      await startCreate({ label: 'Compare 2 tables for differences', name });
      const table2Keys = param('table2.keyColumns_0_value');

      await expect.element(table2Keys).toBeDisabled();

      await userEvent.fill(param('table2'), TABLE2.name);
      await userEvent.click(option(TABLE2.fullyQualifiedName ?? ''));
      await pick(param('keyColumns_0_value'), 'user_id');

      await expect.element(table2Keys).toBeEnabled();

      await pick(table2Keys, 'customer_id');
      await fillParams({ threshold: '23', where: 'test' });
      await userEvent.click(param('useColumns_0_value'));

      // A key column cannot also be a column to compare.
      await expect
        .element(option('user_id'))
        .toHaveAttribute('aria-disabled', 'true');

      await userEvent.click(option('shop_id'));
      await submitCreate(name);

      expect(valuesOf(server.created[0].parameterValues)).toEqual({
        keyColumns: '["user_id"]',
        table2: TABLE2.fullyQualifiedName,
        'table2.keyColumns': '["customer_id"]',
        threshold: '23',
        useColumns: '["shop_id"]',
        where: 'test',
      });

      await openEdit(name);

      await expect
        .element(byTestId('parameter-keyColumns-0'))
        .toHaveTextContent('user_id');
      await expect
        .element(byTestId('parameter-table2.keyColumns-0'))
        .toHaveTextContent('customer_id');
      await expect.element(param('keyColumns_0_value')).toBeEnabled();
      await expect.element(param('table2.keyColumns_0_value')).toBeEnabled();

      await userEvent.click(byTestId('add-keyColumns'));
      await pick(param('keyColumns_1_value'), 'email');

      // The closing listbox stays in the DOM during its exit animation, and
      // its 'name' option would match the next pick's.
      await expect
        .element(page.getByRole('listbox', { name: "Table 1's key columns" }))
        .not.toBeInTheDocument();

      await userEvent.click(byTestId('add-useColumns'));
      await pick(param('useColumns_1_value'), 'name');
      await submitEdit(server.patches);

      expect(valuesOf(testCases[0].parameterValues)).toEqual({
        keyColumns: '["user_id","email"]',
        table2: TABLE2.fullyQualifiedName,
        'table2.keyColumns': '["customer_id"]',
        threshold: '23',
        useColumns: '["shop_id","name"]',
        where: 'test',
      });

      await deleteTestCase(name, server.deletes);
    });

    test('Custom SQL Query: the query in the code editor and a strategy; edit restores both', async () => {
      const { server, testCases } = await openTableDataQuality();
      const name = 'orders_custom_sql';
      const sql = () => byTestId('code-mirror-container').getByRole('textbox');
      await startCreate({ label: 'Custom SQL Query', name });
      await userEvent.fill(sql(), 'SELECT * FROM orders');
      await pick(param('strategy'), 'count the rows the query returns');
      await fillParams({ threshold: '23' });
      await submitCreate(name);

      expect(valuesOf(server.created[0].parameterValues)).toEqual({
        sqlExpression: 'SELECT * FROM orders',
        strategy: 'ROWS',
        threshold: '23',
      });

      await openEdit(name);

      await expect.element(byId('root/name')).toHaveValue(name);
      await expect
        .element(byTestId('code-mirror-container'))
        .toHaveTextContent('SELECT * FROM orders');
      await expect
        .element(param('strategy'))
        .toHaveTextContent('count the rows the query returns');

      await userEvent.fill(
        byId('root/displayName'),
        'SQL Test Case Display Name'
      );
      await userEvent.fill(sql(), 'SELECT * FROM orders WHERE id > 0');
      await pick(param('strategy'), 'use the single number the query returns');
      await userEvent.fill(page.getByPlaceholder('Enter a Threshold'), '244');
      await submitEdit(server.patches);

      expect(valuesOf(testCases[0].parameterValues)).toEqual({
        sqlExpression: 'SELECT * FROM orders WHERE id > 0',
        strategy: 'COUNT',
        threshold: '244',
      });
      expect(testCases[0].displayName).toBe('SQL Test Case Display Name');

      await deleteTestCase(name, server.deletes);
    });

    test('Custom SQL operator and threshold unit read as sentences and are stored as enums', async () => {
      const { server } = await openTableDataQuality();
      const name = 'orders_threshold_sql';
      const preview = 'Pass when the query returns at least 10% of table rows.';
      await startCreate({ label: 'Custom SQL Query', name });
      await userEvent.fill(
        byTestId('code-mirror-container').getByRole('textbox'),
        'SELECT * FROM orders'
      );
      await userEvent.click(param('operator'));
      for (const label of [
        'at most',
        'fewer than',
        'at least',
        'more than',
        'exactly',
        'anything other than',
      ]) {
        await expect.element(option(label)).toBeVisible();
      }

      expect(
        page.getByRole('listbox', { name: 'Operator' }).element().textContent
      ).not.toMatch(/[<>]|==|!=/);

      await userEvent.click(option('at least'));

      await expect.element(param('operator')).toHaveTextContent('at least');
      await expect.element(param('operator')).not.toHaveTextContent('>=');

      await userEvent.click(param('thresholdUnit'));

      await expect.element(option('rows')).toBeVisible();
      expect(
        page.getByRole('listbox', { name: 'Threshold Unit' }).element()
          .textContent
      ).not.toMatch(/ABSOLUTE|PERCENTAGE/);

      await userEvent.click(option('% of table rows'));

      await expect
        .element(param('thresholdUnit'))
        .not.toHaveTextContent('PERCENTAGE');

      await fillParams({ threshold: '10' });

      await expect
        .element(byTestId('threshold-preview-sentence'))
        .toHaveTextContent(preview);

      await submitCreate(name);

      expect(valuesOf(server.created[0].parameterValues)).toMatchObject({
        operator: '>=',
        thresholdUnit: 'PERCENTAGE',
        threshold: '10',
      });

      await openEdit(name);

      await expect.element(param('operator')).toHaveTextContent('at least');
      await expect.element(param('operator')).not.toHaveTextContent('>=');
      await expect
        .element(param('thresholdUnit'))
        .toHaveTextContent('% of table rows');
      await expect.element(param('threshold')).toHaveValue(10);
      await expect
        .element(byTestId('threshold-preview-sentence'))
        .toHaveTextContent(preview);
    });

    test('a relative threshold on a column test reads as a sentence and is sent', async () => {
      const { server } = await openTableDataQuality();
      const name = 'not_null_relative';
      await startCreate({
        label: 'Column Values To Be Not Null',
        name,
        column: 'user_id',
      });
      await fillParams({ threshold: '5' });
      await pick(param('thresholdUnit'), '% of rows');

      await expect
        .element(byTestId('threshold-preview-sentence'))
        .toHaveTextContent(
          'Fail when more than 5% of rows in user_id fail this test.'
        );

      await submitCreate(name);

      expect(valuesOf(server.created[0].parameterValues)).toEqual({
        threshold: '5',
        thresholdUnit: 'PERCENTAGE',
      });
    });

    test('Dimension Level: the tested column is not a dimension; edit adds one and the test case page lists both', async () => {
      const { server, testCases } = await openTableDataQuality();
      const name = 'name_column_value_lengths_to_be_between';
      await openAddForm();
      await userEvent.click(
        byTestId('select-table-card').getByText('Dimension Level')
      );
      await pick(byId('root/column'), 'name');

      await expectHint('Select Column');

      await userEvent.click(byId('root/dimensionColumns'));

      await expectHint('Select Dimensions');

      await expect.element(option('email')).toBeVisible();
      expect(option('name').query()).toBeNull();

      await userEvent.click(option('email'));
      await userEvent.click(byTestId('form-heading'));
      await userEvent.fill(
        byTestId('test-case-name').getByRole('textbox'),
        name
      );
      await userEvent.fill(
        byId('root/testType'),
        'Column Value Lengths To Be Between'
      );
      await userEvent.click(option('Column Value Lengths To Be Between'));
      await submitCreate(name);

      expect(server.created[0]).toMatchObject({
        entityLink: `<#E::table::${TABLE.fullyQualifiedName}::columns::name>`,
        dimensionColumns: ['email'],
      });

      await openEdit(name);
      await userEvent.click(byId('root/dimensionColumns'));

      await expect.element(option('user_id')).toBeVisible();
      expect(option('name').query()).toBeNull();

      await userEvent.click(option('user_id'));
      await userEvent.click(byTestId('form-heading'));
      await submitEdit(server.patches);

      expect(testCases[0].dimensionColumns).toEqual(['email', 'user_id']);

      // The test case page offers each dimension, the added one included.
      serveTestCasePage(testCases[0]);
      worker.use(
        http.get('/api/v1/dataQuality/testCases/dimensionResults/:fqn', () =>
          HttpResponse.json(EMPTY_LIST)
        )
      );
      await userEvent.click(byTestId(`dimension-count-${name}`));
      await userEvent.click(byTestId('dimension-select'));

      await expect.element(option('email')).toBeVisible();
      await expect.element(option('user_id')).toBeVisible();
    });
  }
);

/** Opens the add form from the Data Quality page, where no table is chosen yet. */
const openDataQualityPageForm = async (persona: Persona = ADMIN) => {
  const testCases: TestCase[] = [];
  servePersona(persona);
  serveTestCases(testCases, persona);
  serveTestSuites([]);
  serveDataQualityReport();
  serveTestDefinitions(SEEDED_TEST_DEFINITIONS);
  const tableSearches = serveSearch('table', [TABLE]);
  serveSearch('tag', []);
  const pipelines = serveTestSuitePipelines([SUITE]);
  const server = serveTestCaseWrites(testCases, SEEDED_TEST_DEFINITIONS);
  // The summary of the picked table, shown beside the form.
  serveEntity('tables', TABLE);
  worker.use(
    http.get('/api/v1/lineage/getPaginationInfo', () =>
      HttpResponse.json({ upstreamDepthInfo: [], downstreamDepthInfo: [] })
    ),
    http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
      HttpResponse.json(EMPTY_LIST)
    ),
    http.get(`/api/v1/tables/${TABLE.id}/tableProfilerConfig`, () =>
      HttpResponse.json(TABLE)
    )
  );
  await renderApp('/data-quality/test-cases', persona.user);
  await userEvent.click(
    byTestId('add-test-case-btn'),
    // A worker's first mount also loads the page's lazy route chunks.
    { timeout: scaled(60_000) }
  );

  await expect.element(byTestId('test-case-form-v1')).toBeVisible();

  return { server, pipelines, tableSearches };
};

/**
 * The table field searches 500 ms after its text changes, and each result
 * resets the chosen column (TestCaseFormBody keys that reset on its table
 * cache). Typing searches once, and the pick, which clears the text, searches
 * again, so both searches land before the next field is touched.
 */
const selectTable = async (tableSearches: URL[]) => {
  await userEvent.fill(byId('root/table'), TABLE.name);

  await expect
    .poll(() => tableSearches.map((url) => url.searchParams.get('q')))
    .toContain(`*${TABLE.name}*`);

  const searched = tableSearches.length;
  await userEvent.click(option(TABLE.fullyQualifiedName ?? ''));

  await expect.element(byTestId('selected-table-summary')).toBeVisible();
  await expect.poll(() => tableSearches.length).toBeGreaterThan(searched);

  await networkIdle();
};

/**
 * After a create the page opens the new test case. Serve it only once the
 * form is filled: the page's handlers replace the form's definition list.
 */
const serveCreatedTestCasePage = (name: string, column?: string) =>
  serveTestCasePage(
    makeTestCase(1, {
      name,
      displayName: name,
      fullyQualifiedName: [TABLE.fullyQualifiedName, column, name]
        .filter(Boolean)
        .join('.'),
      column,
    })
  );

describe(
  'Test case form from the Data Quality page',
  suiteTimeout(120_000),
  () => {
    test('a name with ::, a quote or > is refused', async () => {
      const { tableSearches } = await openDataQualityPageForm();
      await selectTable(tableSearches);
      const nameInput = byTestId('test-case-name').getByRole('textbox');
      const error = byTestId('test-case-form-v1').getByText(
        'Name cannot contain double colons (::), quotes ("), or greater-than symbols (>).'
      );

      for (const name of ['test::case', 'test"case', 'test>case']) {
        await userEvent.fill(nameInput, name);

        await expect.element(error).toBeVisible();

        await userEvent.clear(nameInput);

        await expect.element(error).not.toBeInTheDocument();
      }
    });

    test('a min above a max of 0 is refused inline and never sent', async () => {
      const { server, tableSearches } = await openDataQualityPageForm();
      await selectTable(tableSearches);
      await userEvent.fill(
        byTestId('test-case-name').getByRole('textbox'),
        'tableRowCountToBeBetween_test_case'
      );
      await userEvent.fill(
        byId('root/testType'),
        'Table Row Count To Be Between'
      );
      await userEvent.click(option('Table Row Count To Be Between'));
      await fillParams({ minValue: '10', maxValue: '0' });
      await userEvent.click(byTestId('create-btn'));

      const form = byTestId('test-case-form-v1');

      await expect
        .element(
          form.getByText(
            'The minimum value should be smaller than the maximum value.'
          )
        )
        .toBeVisible();
      await expect
        .element(
          form.getByText(
            'The maximum value should be greater than the minimum value.'
          )
        )
        .toBeVisible();

      await networkIdle();

      expect(server.created).toEqual([]);
    });

    test('a table test with the pipeline switched off creates no pipeline', async () => {
      const name = 'tableRowCountToEqual_test_case';
      const { server, pipelines, tableSearches } =
        await openDataQualityPageForm();
      await selectTable(tableSearches);
      await userEvent.fill(
        byTestId('test-case-name').getByRole('textbox'),
        name
      );
      await userEvent.fill(byId('root/testType'), 'Table Row Count To Equal');
      await userEvent.click(option('Table Row Count To Equal'));
      await fillParams({ value: '10' });

      await expect.element(byTestId('scheduler-card')).toBeVisible();

      await userEvent.click(
        byTestId('create-pipeline').getByTestId('toggle-root')
      );

      await expect
        .element(byTestId('create-pipeline').getByRole('switch'))
        .not.toBeChecked();
      await expect.element(byTestId('pipeline-name')).not.toBeInTheDocument();

      serveCreatedTestCasePage(name);
      await userEvent.click(byTestId('create-btn'));

      await expect
        .element(byTestId('entity-header-name'))
        .toHaveTextContent(name);
      expect(server.created).toMatchObject([
        {
          name,
          entityLink: `<#E::table::${TABLE.fullyQualifiedName}>`,
          testDefinition: 'tableRowCountToEqual',
          parameterValues: [{ name: 'value', value: '10' }],
        },
      ]);

      await networkIdle();

      expect(pipelines.created).toEqual([]);
    });

    test('a column test on a table picked from search creates its pipeline', async () => {
      const name = 'columnValuesToBeUnique_test_case';
      const { server, pipelines, tableSearches } =
        await openDataQualityPageForm();
      await userEvent.click(
        byTestId('select-table-card').getByText('Column Level')
      );
      await selectTable(tableSearches);
      // The columns come from the table the search returned.
      await pick(byId('root/column'), 'user_id');
      await userEvent.fill(
        byTestId('test-case-name').getByRole('textbox'),
        name
      );
      await userEvent.fill(byId('root/testType'), 'Column Values To Be Unique');
      await userEvent.click(option('Column Values To Be Unique'));

      await expect.element(byTestId('scheduler-card')).toBeVisible();

      serveCreatedTestCasePage(name, 'user_id');
      await userEvent.click(byTestId('create-btn'));

      await expect
        .element(byTestId('entity-header-name'))
        .toHaveTextContent(name);
      expect(server.created).toMatchObject([
        {
          name,
          entityLink: `<#E::table::${TABLE.fullyQualifiedName}::columns::user_id>`,
          testDefinition: 'columnValuesToBeUnique',
        },
      ]);
      expect(pipelines.created).toHaveLength(1);
      expect(pipelines.created[0].service).toMatchObject({
        id: SUITE.id,
        type: 'testSuite',
      });
      // The pipeline runs every test of the suite, not only the new one.
      expect(pipelines.created[0].sourceConfig.config).not.toHaveProperty(
        'testCases'
      );
      expect(currentUrl()).toContain(`/test-case/${TABLE.fullyQualifiedName}`);
    });

    test.each([DATA_CONSUMER, DATA_STEWARD])(
      '$user.name cannot create a test case on a table it does not own',
      async (persona) => {
        const { server, tableSearches } = await openDataQualityPageForm(
          persona
        );
        await selectTable(tableSearches);
        await userEvent.click(byTestId('create-btn'));

        await expect
          .element(
            byTestId('test-case-form-v1').getByText(
              'You do not have the necessary permissions to create a test case on this table.'
            )
          )
          .toBeVisible();
        expect(server.created).toEqual([]);
      }
    );
  }
);

const MAX_IN_COLUMN = SEEDED_TEST_DEFINITIONS.find(
  ({ name }) => name === 'columnValueMaxToBeBetween'
) as TestDefinition;
const AI_TABLE = makeTable();
const AI_COLUMN = AI_TABLE.columns[2].name;
const COLUMN_TEST_CASE = makeTestCase(1, {
  column: AI_COLUMN,
  testDefinition: {
    id: MAX_IN_COLUMN.id ?? '',
    type: 'testDefinition',
    name: MAX_IN_COLUMN.name,
    fullyQualifiedName: MAX_IN_COLUMN.fullyQualifiedName,
  },
  parameterValues: [
    { name: 'minValueForMaxInCol', value: '50' },
    { name: 'maxValueForMaxInCol', value: '100' },
  ],
});

/**
 * The AI test case page opens the drawer without a `table` prop, so the
 * table's columns and the definition list arrive after the form mounts.
 */
const openAiTestCasePage = async () => {
  servePersona(ADMIN);
  serveTestCasePage(COLUMN_TEST_CASE, { testDefinition: MAX_IN_COLUMN });
  serveSearch('tag', []);
  serveSearch('table', [AI_TABLE]);
  worker.use(
    http.get(`/api/v1/tables/${AI_TABLE.id}/tableProfilerConfig`, () =>
      HttpResponse.json(AI_TABLE)
    )
  );
  await renderAiApp(
    `/observability/test-case/${COLUMN_TEST_CASE.fullyQualifiedName}/test-case-results`
  );

  await expect
    .element(byTestId('test-case-detail-page'), { timeout: scaled(60_000) })
    .toBeVisible();
};

const openAiEditDrawer = async () => {
  await userEvent.click(byTestId('manage-button'));
  await userEvent.click(byTestId('profiler-setting-button'));
};

describe(
  'Test case edit drawer on the AI test case page',
  suiteTimeout(120_000),
  () => {
    test('prefills the column and the parameters of a column-level test case', async () => {
      await openAiTestCasePage();
      await openAiEditDrawer();

      // The column Select gets its key before its options load.
      await expect
        .element(byTestId('selectedColumn').getByRole('button'))
        .toHaveTextContent(AI_COLUMN);
      await expect.element(param('minValueForMaxInCol')).toHaveValue(50);
      await expect.element(param('maxValueForMaxInCol')).toHaveValue(100);
    });

    test('renders the parameters while the test definition list is still loading', async () => {
      await openAiTestCasePage();
      let release = () => undefined as void;
      const held = new Promise<void>((resolve) => {
        release = resolve;
      });
      const listRequests: URL[] = [];
      // Holds the list, then falls through to serveTestCasePage's answer; the
      // definition by id the edit form reads stays immediate.
      worker.use(
        http.get('/api/v1/dataQuality/testDefinitions', async ({ request }) => {
          listRequests.push(new URL(request.url));
          await held;
        })
      );

      try {
        await openAiEditDrawer();

        await expect.poll(() => listRequests.length).toBeGreaterThan(0);
        await expect.element(param('maxValueForMaxInCol')).toHaveValue(100);
      } finally {
        release();
      }
    });
  }
);
