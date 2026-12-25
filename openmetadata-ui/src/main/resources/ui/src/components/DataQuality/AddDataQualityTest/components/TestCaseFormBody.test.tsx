/*
 *  Copyright 2025 Collate.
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
import {
  FieldTypes,
  FormItemLayout,
  HookForm,
} from '@openmetadata/ui-core-components';
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useForm, UseFormReturn } from 'react-hook-form';
import { Table } from '../../../../generated/entity/data/table';
import { TestDefinition } from '../../../../generated/tests/testDefinition';
import testCaseClassBase from '../../../../pages/IncidentManager/IncidentManagerDetailPage/TestCaseClassBase';
import { getIngestionPipelines } from '../../../../rest/ingestionPipelineAPI';
import { searchQuery } from '../../../../rest/searchAPI';
import {
  getTableDetailsByFQN,
  getTableProfilerConfig,
} from '../../../../rest/tableAPI';
import {
  getListTestCaseBySearch,
  getListTestDefinitions,
} from '../../../../rest/testAPI';
import TestCaseFormBody from './TestCaseFormBody';
import { FormValues, TestLevel } from './TestCaseFormV1.interface';

jest.mock('../../../common/RichTextEditor/RichTextEditor', () => ({
  __esModule: true,
  default: jest
    .fn()
    .mockImplementation(() => <div data-testid="rich-text-editor" />),
}));

jest.mock('../../../../rest/searchAPI', () => ({
  searchQuery: jest.fn(),
}));

jest.mock('../../../../rest/tableAPI', () => ({
  getTableDetailsByFQN: jest.fn(),
  getTableProfilerConfig: jest.fn().mockResolvedValue({}),
}));

jest.mock('../../../../rest/testAPI', () => ({
  getListTestDefinitions: jest.fn(),
  getListTestCaseBySearch: jest.fn(),
}));

jest.mock('../../../../rest/dataQualityDimensionAPI', () => ({
  getDataQualityDimensions: jest.fn().mockResolvedValue({
    data: [
      { id: 'dim-1', name: 'Accuracy', displayName: 'Accuracy' },
      { id: 'dim-2', name: 'Timeliness', displayName: 'Timeliness' },
    ],
    paging: { total: 2 },
  }),
}));

jest.mock('../../../../rest/ingestionPipelineAPI', () => ({
  getIngestionPipelines: jest.fn(),
}));

jest.mock('../../../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: () => ({
    permissions: {
      ingestionPipeline: {
        Create: true,
      },
    },
  }),
}));

jest.mock('../../../../context/LimitsProvider/useLimitsStore', () => ({
  useLimitStore: jest.fn().mockReturnValue({
    config: {
      limits: {
        config: {
          featureLimits: [
            {
              name: 'dataQuality',
              pipelineSchedules: [
                { displayName: 'Daily', cron: '0 0 * * *' },
                { displayName: 'Weekly', cron: '0 0 * * 0' },
              ],
            },
          ],
        },
      },
    },
  }),
}));

jest.mock(
  '../../../Settings/Services/AddIngestion/Steps/ScheduleInterval',
  () =>
    jest.fn().mockImplementation(({ onChange }) => (
      <div data-testid="schedule-interval">
        <button
          data-testid="schedule-change-btn"
          onClick={() => onChange?.('0 0 * * *')}>
          change
        </button>
      </div>
    ))
);

jest.mock('../../AddTestCaseList/AddTestCaseList.component', () => ({
  AddTestCaseList: jest.fn().mockImplementation(({ onChange }) => (
    <div data-testid="add-test-case-list">
      <button
        data-testid="add-test-case-btn"
        onClick={() =>
          onChange?.({
            selectAll: false,
            includeIds: ['test-case-1'],
            excludeIds: [],
            testCases: [{ id: 'test-case-1', name: 'tc1', type: 'testCase' }],
          })
        }>
        add
      </button>
    </div>
  )),
}));

const mockSearchQuery = searchQuery as jest.MockedFunction<typeof searchQuery>;
const mockGetTableDetailsByFQN = getTableDetailsByFQN as jest.MockedFunction<
  typeof getTableDetailsByFQN
>;
const mockGetTableProfilerConfig =
  getTableProfilerConfig as jest.MockedFunction<typeof getTableProfilerConfig>;
const mockGetListTestDefinitions =
  getListTestDefinitions as jest.MockedFunction<typeof getListTestDefinitions>;
const mockGetListTestCaseBySearch =
  getListTestCaseBySearch as jest.MockedFunction<
    typeof getListTestCaseBySearch
  >;
const mockGetIngestionPipelines = getIngestionPipelines as jest.MockedFunction<
  typeof getIngestionPipelines
>;

const TEST_DEFINITION_FQN = 'columnValuesToBeBetween';

const TEST_DEFINITION = {
  id: 'def-1',
  name: 'columnValuesToBeBetween',
  fullyQualifiedName: TEST_DEFINITION_FQN,
  displayName: 'Column Values To Be Between',
  description: 'Validate column values lie within a range',
  parameterDefinition: [
    {
      name: 'minValue',
      displayName: 'Min',
      dataType: 'INT',
      required: true,
    },
  ],
} as unknown as TestDefinition;

const DYNAMIC_DEFINITION = {
  ...TEST_DEFINITION,
  supportsDynamicAssertion: true,
} as unknown as TestDefinition;

const ROW_LEVEL_DEFINITION = {
  ...TEST_DEFINITION,
  supportsRowLevelPassedFailed: true,
} as unknown as TestDefinition;

const TABLE_FQN = 'service.db.schema.customers';
const TABLE_ITEM = { id: TABLE_FQN, label: TABLE_FQN };

const SEARCH_RESPONSE = {
  hits: {
    total: { value: 1 },
    hits: [
      {
        _source: {
          name: 'customers',
          fullyQualifiedName: TABLE_FQN,
        },
      },
    ],
  },
};

const SELECTED_TABLE = {
  id: 'table-id',
  name: 'customers',
  fullyQualifiedName: TABLE_FQN,
  columns: [
    { name: 'id', dataType: 'BIGINT' },
    { name: 'email', dataType: 'VARCHAR' },
  ],
} as Table;

const SELECTED_TABLE_WITH_SUITE = {
  ...SELECTED_TABLE,
  testSuite: {
    id: 'test-suite-id',
    fullyQualifiedName: `${TABLE_FQN}.testSuite`,
  },
} as Table;

let formRef: UseFormReturn<FormValues> | undefined;

const renderBody = (
  props: Partial<Parameters<typeof TestCaseFormBody>[0]> = {},
  defaultValues: Partial<FormValues> = {
    testLevel: TestLevel.TABLE,
    createPipeline: true,
  }
) => {
  const Wrapper = () => {
    const form = useForm<FormValues>({
      defaultValues: defaultValues as FormValues,
    });
    formRef = form;

    return (
      <HookForm form={form} onSubmit={jest.fn()}>
        <TestCaseFormBody form={form} {...props} />
      </HookForm>
    );
  };

  return render(<Wrapper />);
};

describe('TestCaseFormBody', () => {
  beforeEach(() => {
    formRef = undefined;
    mockSearchQuery.mockResolvedValue(SEARCH_RESPONSE as never);
    mockGetTableDetailsByFQN.mockResolvedValue(SELECTED_TABLE as never);
    mockGetTableProfilerConfig.mockResolvedValue({} as never);
    mockGetListTestDefinitions.mockResolvedValue({
      data: [TEST_DEFINITION],
      paging: { total: 1 },
    } as never);
    mockGetListTestCaseBySearch.mockResolvedValue({
      data: [],
      paging: { total: 0 },
    } as never);
    mockGetIngestionPipelines.mockResolvedValue({
      data: [],
      paging: { total: 0 },
    } as never);
  });

  afterEach(() => {
    jest.restoreAllMocks();
  });

  it('renders the three test level cards', async () => {
    await act(async () => {
      renderBody();
    });

    expect(screen.getByText('label.table-level')).toBeInTheDocument();
    expect(screen.getByText('label.column-level')).toBeInTheDocument();
    expect(screen.getByText('label.dimension-level')).toBeInTheDocument();
  });

  it('renders the table async select', async () => {
    await act(async () => {
      renderBody();
    });

    expect(await screen.findByTestId('selectedTable')).toBeInTheDocument();
  });

  it('reports the active field for a click on the table select and keyboard focus on a test level card', async () => {
    const onActiveFieldChange = jest.fn();
    const Wrapper = () => {
      const form = useForm<FormValues>({
        defaultValues: { testLevel: TestLevel.TABLE } as FormValues,
      });

      return (
        <HookForm showFieldDocs form={form} onSubmit={jest.fn()}>
          <TestCaseFormBody
            form={form}
            onActiveFieldChange={onActiveFieldChange}
          />
        </HookForm>
      );
    };

    await act(async () => {
      render(<Wrapper />);
    });

    // A select holding a value takes no focus on click.
    await act(async () => {
      fireEvent.pointerDown(await screen.findByTestId('selectedTable'));
    });

    expect(onActiveFieldChange).toHaveBeenLastCalledWith('root/table');

    await act(async () => {
      screen.getAllByRole('radio')[0].focus();
    });

    expect(onActiveFieldChange).toHaveBeenLastCalledWith('root/testLevel');
  });

  it('labels the table field Selected Table once a table is picked', async () => {
    await act(async () => {
      renderBody();
    });

    expect(screen.queryByText('label.selected-entity')).not.toBeInTheDocument();

    await act(async () => {
      formRef?.setValue('selectedTable', TABLE_ITEM);
    });

    expect(
      await screen.findByText('label.selected-entity')
    ).toBeInTheDocument();
  });

  it('does not render the column select at table level', async () => {
    await act(async () => {
      renderBody();
    });

    expect(screen.queryByTestId('selectedColumn')).not.toBeInTheDocument();
  });

  it('reveals the column select when test level is column', async () => {
    await act(async () => {
      renderBody();
    });

    await act(async () => {
      formRef?.setValue('testLevel', TestLevel.COLUMN);
    });

    expect(await screen.findByTestId('selectedColumn')).toBeInTheDocument();
  });

  it('keeps a picked column when a table search lands after it', async () => {
    mockSearchQuery.mockResolvedValue({
      hits: {
        total: { value: 1 },
        hits: [{ _source: SELECTED_TABLE }],
      },
    } as never);
    await act(async () => {
      renderBody({}, {
        testLevel: TestLevel.COLUMN,
        createPipeline: true,
      } as FormValues);
    });
    await act(async () => {
      formRef?.setValue('selectedTable', TABLE_ITEM);
    });
    await act(async () => {
      formRef?.setValue('selectedColumn', 'email' as never);
    });
    await waitFor(() =>
      expect(mockGetListTestDefinitions).toHaveBeenLastCalledWith(
        expect.objectContaining({ supportedDataType: 'VARCHAR' })
      )
    );
    const searchCalls = mockSearchQuery.mock.calls.length;

    // Picking a table clears the combobox filter, which runs a debounced search
    // that refreshes the table cache after the user may already have picked a column.
    await act(async () => {
      fireEvent.change(
        document.getElementById('root/table') as HTMLInputElement,
        { target: { value: 'cust' } }
      );
    });
    await waitFor(
      () => expect(mockSearchQuery.mock.calls.length).toBe(searchCalls + 1),
      { timeout: 2000 }
    );

    expect(formRef?.getValues('selectedColumn')).toBe('email');
    expect(mockGetListTestDefinitions).toHaveBeenLastCalledWith(
      expect.objectContaining({ supportedDataType: 'VARCHAR' })
    );
  });

  it('shows loading instead of the previous tables from the keystroke until the search answers', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    await act(async () => {
      renderBody();
    });
    const input = document.getElementById('root/table') as HTMLInputElement;
    await user.type(input, 'cust');
    await act(async () => {
      jest.advanceTimersByTime(500);
    });

    expect(
      await screen.findByRole('option', { name: TABLE_FQN })
    ).toBeInTheDocument();

    let answerSearch: () => void = () => undefined;
    mockSearchQuery.mockReturnValueOnce(
      new Promise((resolve) => {
        answerSearch = () =>
          resolve({
            hits: {
              total: { value: 1 },
              hits: [
                {
                  _source: {
                    name: 'orders',
                    fullyQualifiedName: 'svc.db.sc.orders',
                  },
                },
              ],
            },
          } as never);
      }) as never
    );
    await user.clear(input);
    await user.type(input, 'ord');

    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(
      screen.queryByRole('option', { name: TABLE_FQN })
    ).not.toBeInTheDocument();

    await act(async () => {
      jest.advanceTimersByTime(500);
    });
    await act(async () => answerSearch());

    expect(
      await screen.findByRole('option', { name: 'svc.db.sc.orders' })
    ).toBeInTheDocument();
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });

  it('disables column select and dimension columns select when no table is selected', async () => {
    await act(async () => {
      renderBody();
    });

    await act(async () => {
      formRef?.setValue('testLevel', TestLevel.COLUMN);
    });

    const columnSelect = await screen.findByTestId('selectedColumn');
    const columnButton = columnSelect.querySelector('button');

    expect(columnButton).toBeDisabled();

    await act(async () => {
      formRef?.setValue('testLevel', TestLevel.COLUMN_DIMENSION);
    });

    const dimensionSelect = await screen.findByTestId('dimensionColumns');
    const dimensionInput = dimensionSelect.querySelector('input');

    expect(dimensionInput).toBeDisabled();
  });

  it('reveals dimension columns and top dimensions when test level is column-dimension', async () => {
    await act(async () => {
      renderBody();
    });

    await act(async () => {
      formRef?.setValue('testLevel', TestLevel.COLUMN_DIMENSION);
    });

    expect(await screen.findByTestId('dimensionColumns')).toBeInTheDocument();
    expect(await screen.findByTestId('topDimensions')).toBeInTheDocument();
  });

  it('reveals dimension columns and top dimensions in edit mode for a plain column test so dimensions can be added later', async () => {
    await act(async () => {
      renderBody({ isEditMode: true }, { testLevel: TestLevel.COLUMN });
    });

    expect(await screen.findByTestId('dimensionColumns')).toBeInTheDocument();
    expect(await screen.findByTestId('topDimensions')).toBeInTheDocument();
  });

  it('does not reveal dimension columns for a plain column test in create mode', async () => {
    await act(async () => {
      renderBody();
    });

    await act(async () => {
      formRef?.setValue('testLevel', TestLevel.COLUMN);
    });

    expect(await screen.findByTestId('selectedColumn')).toBeInTheDocument();
    expect(screen.queryByTestId('dimensionColumns')).not.toBeInTheDocument();
    expect(screen.queryByTestId('topDimensions')).not.toBeInTheDocument();
  });

  it('renders the inline error alert and dismisses it', async () => {
    const onErrorDismiss = jest.fn();
    await act(async () => {
      renderBody({ errorMessage: 'Something went wrong', onErrorDismiss });
    });

    expect(screen.getByText('Something went wrong')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('alert-close-button'));

    await waitFor(() => {
      expect(onErrorDismiss).toHaveBeenCalled();
    });
  });

  it('disables the table select and defaults the value when table prop is provided', async () => {
    await act(async () => {
      renderBody({ table: SELECTED_TABLE });
    });

    const tableSelect = await screen.findByTestId('selectedTable');

    expect(formRef?.getValues('selectedTable')).toBeDefined();

    const input = tableSelect.querySelector('input');

    expect(input).toBeDisabled();
  });

  it('renders the parameter fields once a test type is selected', async () => {
    await act(async () => {
      renderBody({ table: SELECTED_TABLE });
    });

    await waitFor(() => {
      expect(mockGetListTestDefinitions).toHaveBeenCalled();
    });

    await act(async () => {
      formRef?.setValue('testTypeId', {
        id: TEST_DEFINITION_FQN,
        label: 'Column Values To Be Between',
      } as never);
    });

    expect(await screen.findByTestId('parameter-minValue')).toBeInTheDocument();
  });

  it('keeps a test type picked before the selected table details finish loading', async () => {
    // A table missing from the search cache loads through getTableDetailsByFQN.
    mockSearchQuery.mockResolvedValue({
      hits: { total: { value: 0 }, hits: [] },
    } as never);
    let resolveTable: (table: Table) => void = jest.fn();
    mockGetTableDetailsByFQN.mockReturnValue(
      new Promise((resolve) => {
        resolveTable = resolve;
      }) as never
    );

    await act(async () => {
      renderBody();
    });

    await act(async () => {
      formRef?.setValue('selectedTable', TABLE_ITEM);
    });
    await act(async () => {
      formRef?.setValue('testTypeId', {
        id: TEST_DEFINITION_FQN,
        label: 'Column Values To Be Between',
      } as never);
    });

    expect(await screen.findByTestId('parameter-minValue')).toBeInTheDocument();

    await act(async () => {
      resolveTable(SELECTED_TABLE);
    });

    expect(screen.getByTestId('parameter-minValue')).toBeInTheDocument();
    expect(formRef?.getValues('testTypeId')).toEqual(
      expect.objectContaining({ id: TEST_DEFINITION_FQN })
    );
  });

  it('defaults the data quality dimension to the selected test definition one', async () => {
    mockGetListTestDefinitions.mockResolvedValue({
      data: [{ ...TEST_DEFINITION, dataQualityDimension: 'Accuracy' }],
      paging: { total: 1 },
    } as never);

    await act(async () => {
      renderBody({ table: SELECTED_TABLE });
    });

    await waitFor(() => {
      expect(mockGetListTestDefinitions).toHaveBeenCalled();
    });

    expect(
      await screen.findByTestId('data-quality-dimension')
    ).toBeInTheDocument();

    await act(async () => {
      formRef?.setValue('testTypeId', {
        id: TEST_DEFINITION_FQN,
        label: 'Column Values To Be Between',
      } as never);
    });

    await waitFor(() => {
      expect(formRef?.getValues('dataQualityDimension')).toEqual({
        id: 'Accuracy',
        label: 'Accuracy',
      });
    });
  });

  it('does not expose distribution-only fields from a schema capability alone', async () => {
    mockGetListTestDefinitions.mockResolvedValue({
      data: [DYNAMIC_DEFINITION],
      paging: { total: 1 },
    } as never);

    await act(async () => {
      renderBody({ table: SELECTED_TABLE });
    });

    await waitFor(() => {
      expect(mockGetListTestDefinitions).toHaveBeenCalled();
    });

    await act(async () => {
      formRef?.setValue('testTypeId', {
        id: TEST_DEFINITION_FQN,
        label: 'Column Values To Be Between',
      } as never);
    });

    expect(await screen.findByTestId('parameter-minValue')).toBeInTheDocument();
    expect(
      screen.queryByTestId('use-dynamic-assertion')
    ).not.toBeInTheDocument();
  });

  it('renders distribution-specific fields supplied by the class base', async () => {
    jest
      .spyOn(testCaseClassBase, 'createFormAdditionalFields')
      .mockReturnValue([
        {
          name: 'useDynamicAssertion',
          label: 'Dynamic Assertion',
          type: FieldTypes.SWITCH,
          id: 'root/useDynamicAssertion',
          formItemLayout: FormItemLayout.HORIZONTAL,
          props: {
            'data-testid': 'use-dynamic-assertion',
          },
        },
      ]);
    mockGetListTestDefinitions.mockResolvedValue({
      data: [DYNAMIC_DEFINITION],
      paging: { total: 1 },
    } as never);

    await act(async () => {
      renderBody({ table: SELECTED_TABLE });
    });

    await waitFor(() => {
      expect(mockGetListTestDefinitions).toHaveBeenCalled();
    });

    await act(async () => {
      formRef?.setValue('testTypeId', {
        id: TEST_DEFINITION_FQN,
        label: 'Column Values To Be Between',
      } as never);
    });

    expect(
      await screen.findByTestId('use-dynamic-assertion')
    ).toBeInTheDocument();

    expect(testCaseClassBase.createFormAdditionalFields).toHaveBeenCalledWith(
      true
    );

    expect(await screen.findByTestId('parameter-minValue')).toBeInTheDocument();

    await act(async () => {
      formRef?.setValue('useDynamicAssertion', true);
    });

    await waitFor(() => {
      expect(
        screen.queryByTestId('parameter-minValue')
      ).not.toBeInTheDocument();
    });
  });

  describe('dimension failure policy with a dynamic assertion', () => {
    const DYNAMIC_DIMENSIONAL_DEFINITION = {
      ...DYNAMIC_DEFINITION,
      parameterDefinition: [
        ...(DYNAMIC_DEFINITION.parameterDefinition ?? []),
        {
          name: 'dimensionFailurePolicy',
          displayName: 'Dimension Failure Policy',
          dataType: 'STRING',
          optionValues: ['OVERALL_ONLY', 'ANY_DIMENSION'],
        },
      ],
    } as unknown as TestDefinition;

    const renderWithDynamicAssertion = async (testLevel: TestLevel) => {
      mockGetListTestDefinitions.mockResolvedValue({
        data: [DYNAMIC_DIMENSIONAL_DEFINITION],
        paging: { total: 1 },
      } as never);

      await act(async () => {
        renderBody({ table: SELECTED_TABLE }, { testLevel });
      });

      await waitFor(() => {
        expect(mockGetListTestDefinitions).toHaveBeenCalled();
      });

      await act(async () => {
        formRef?.setValue('testTypeId', {
          id: TEST_DEFINITION_FQN,
          label: 'Column Values To Be Between',
        } as never);
      });

      expect(
        await screen.findByTestId('parameter-minValue')
      ).toBeInTheDocument();

      await act(async () => {
        formRef?.setValue('useDynamicAssertion', true);
      });

      await waitFor(() => {
        expect(
          screen.queryByTestId('parameter-minValue')
        ).not.toBeInTheDocument();
      });
    };

    it('keeps the policy on a dimension-level test once the bounds are learned', async () => {
      await renderWithDynamicAssertion(TestLevel.COLUMN_DIMENSION);

      expect(
        screen.getByTestId('parameter-dimensionFailurePolicy')
      ).toBeInTheDocument();
    });

    it('still hides the policy on a column-level test', async () => {
      await renderWithDynamicAssertion(TestLevel.COLUMN);

      expect(
        screen.queryByTestId('parameter-dimensionFailurePolicy')
      ).not.toBeInTheDocument();
    });
  });

  describe('failure threshold with a dynamic assertion', () => {
    // threshold/thresholdUnit are not learned bounds — ingestion widens the
    // bound they configure downstream of bound resolution, so they must stay
    // editable when the assertion is dynamic.
    const DYNAMIC_THRESHOLD_DEFINITION = {
      ...DYNAMIC_DEFINITION,
      parameterDefinition: [
        ...(DYNAMIC_DEFINITION.parameterDefinition ?? []),
        {
          name: 'threshold',
          displayName: 'Failure Threshold',
          dataType: 'NUMBER',
          required: false,
        },
        {
          name: 'thresholdUnit',
          displayName: 'Threshold Unit',
          dataType: 'STRING',
          required: false,
          optionValues: ['ABSOLUTE', 'PERCENTAGE'],
        },
      ],
    } as unknown as TestDefinition;

    const renderWithDynamicAssertion = async () => {
      mockGetListTestDefinitions.mockResolvedValue({
        data: [DYNAMIC_THRESHOLD_DEFINITION],
        paging: { total: 1 },
      } as never);

      await act(async () => {
        renderBody({ table: SELECTED_TABLE });
      });

      await waitFor(() => {
        expect(mockGetListTestDefinitions).toHaveBeenCalled();
      });

      await act(async () => {
        formRef?.setValue('testTypeId', {
          id: TEST_DEFINITION_FQN,
          label: 'Column Values To Be Between',
        } as never);
      });

      expect(
        await screen.findByTestId('parameter-minValue')
      ).toBeInTheDocument();

      await act(async () => {
        formRef?.setValue('useDynamicAssertion', true);
      });

      await waitFor(() => {
        expect(
          screen.queryByTestId('parameter-minValue')
        ).not.toBeInTheDocument();
      });
    };

    it('keeps the threshold editable once the bounds are learned', async () => {
      await renderWithDynamicAssertion();

      expect(screen.getByTestId('threshold-row')).toBeInTheDocument();
      expect(screen.getByTestId('parameter-threshold')).toBeInTheDocument();
      expect(screen.getByTestId('parameter-thresholdUnit')).toBeInTheDocument();
    });
  });

  it('shows the compute-row-count switch only when the definition supports it', async () => {
    mockGetListTestDefinitions.mockResolvedValue({
      data: [ROW_LEVEL_DEFINITION],
      paging: { total: 1 },
    } as never);

    await act(async () => {
      renderBody({ table: SELECTED_TABLE });
    });

    await waitFor(() => {
      expect(mockGetListTestDefinitions).toHaveBeenCalled();
    });

    expect(
      screen.queryByTestId('compute-passed-failed-row-count')
    ).not.toBeInTheDocument();

    await act(async () => {
      formRef?.setValue('testTypeId', {
        id: TEST_DEFINITION_FQN,
        label: 'Column Values To Be Between',
      } as never);
    });

    expect(
      await screen.findByTestId('compute-passed-failed-row-count')
    ).toBeInTheDocument();
  });

  it('renders the test details fields (name, description, tags, glossary)', async () => {
    await act(async () => {
      renderBody({ table: SELECTED_TABLE });
    });

    expect(await screen.findByTestId('test-case-name')).toBeInTheDocument();
    expect(await screen.findByTestId('description')).toBeInTheDocument();
    expect(await screen.findByTestId('tags-selector')).toBeInTheDocument();
    expect(
      await screen.findByTestId('glossary-terms-selector')
    ).toBeInTheDocument();
  });

  it('auto-generates the test name when definition, table and level are set', async () => {
    await act(async () => {
      renderBody({ table: SELECTED_TABLE });
    });

    await waitFor(() => {
      expect(mockGetListTestDefinitions).toHaveBeenCalled();
    });

    await act(async () => {
      formRef?.setValue('testTypeId', {
        id: TEST_DEFINITION_FQN,
        label: 'Column Values To Be Between',
      } as never);
    });

    await waitFor(() => {
      expect(formRef?.getValues('testName')).toBeTruthy();
    });

    expect(formRef?.getValues('testName')).toContain('customers');
  });

  it('does not override the test name once the user has edited it', async () => {
    await act(async () => {
      renderBody({ table: SELECTED_TABLE });
    });

    await waitFor(() => {
      expect(mockGetListTestDefinitions).toHaveBeenCalled();
    });

    const nameField = await screen.findByTestId('test-case-name');
    const nameInput = nameField.querySelector('input') as HTMLInputElement;

    await act(async () => {
      fireEvent.change(nameInput, { target: { value: 'my_custom_name' } });
    });

    await act(async () => {
      formRef?.setValue('testTypeId', {
        id: TEST_DEFINITION_FQN,
        label: 'Column Values To Be Between',
      } as never);
    });

    await waitFor(() => {
      expect(mockGetListTestDefinitions).toHaveBeenCalled();
    });

    expect(formRef?.getValues('testName')).toBe('my_custom_name');
  });

  it('renders the scheduler section when a table is selected and a pipeline can be created', async () => {
    await act(async () => {
      renderBody({ table: SELECTED_TABLE });
    });

    expect(await screen.findByTestId('pipeline-name')).toBeInTheDocument();
    expect(await screen.findByTestId('schedule-interval')).toBeInTheDocument();
    expect(await screen.findByTestId('enable-debug-log')).toBeInTheDocument();
    expect(await screen.findByTestId('raise-on-error')).toBeInTheDocument();
  });

  it('hides the pipeline settings and the pipeline notice when create pipeline is switched off', async () => {
    await act(async () => {
      renderBody({ table: SELECTED_TABLE });
    });

    expect(await screen.findByTestId('pipeline-name')).toBeInTheDocument();
    expect(screen.getByRole('alert')).toBeInTheDocument();

    await act(async () => {
      fireEvent.click(
        screen.getByRole('switch', { name: 'label.create-entity' })
      );
    });

    expect(formRef?.getValues('createPipeline')).toBe(false);
    expect(screen.queryByTestId('pipeline-name')).not.toBeInTheDocument();
    expect(screen.queryByTestId('schedule-interval')).not.toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('does not render the scheduler section when a pipeline already exists', async () => {
    mockGetIngestionPipelines.mockResolvedValue({
      data: [{ id: 'pipeline-1' }],
      paging: { total: 1 },
    } as never);

    await act(async () => {
      renderBody({ table: SELECTED_TABLE_WITH_SUITE });
    });

    await waitFor(() => {
      expect(mockGetIngestionPipelines).toHaveBeenCalled();
    });

    expect(screen.queryByTestId('pipeline-name')).not.toBeInTheDocument();
  });

  it('renders the select-all switch and AddTestCaseList when table has a test suite', async () => {
    await act(async () => {
      renderBody({ table: SELECTED_TABLE_WITH_SUITE });
    });

    expect(
      await screen.findByTestId('select-all-test-cases')
    ).toBeInTheDocument();
    expect(await screen.findByTestId('add-test-case-list')).toBeInTheDocument();

    await act(async () => {
      fireEvent.click(screen.getByTestId('add-test-case-btn'));
    });

    await waitFor(() => {
      // The picker's onChange now stores the raw AddTestCaseListChangePayload
      // (preserving selectAll/includeIds/excludeIds) rather than collapsing
      // it to an EntityReference[] — see TestCaseSchedulerSection.tsx.
      expect(formRef?.getValues('testCases')).toEqual(
        expect.objectContaining({
          selectAll: false,
          includeIds: ['test-case-1'],
        })
      );
    });
  });

  it('toggles the custom-query section at table level', async () => {
    await act(async () => {
      renderBody({ table: SELECTED_TABLE });
    });

    await waitFor(() => {
      expect(mockGetListTestDefinitions).toHaveBeenCalled();
    });

    expect(await screen.findByTestId('test-type')).toBeInTheDocument();

    await act(async () => {
      fireEvent.click(screen.getByTestId('custom-query'));
    });

    await waitFor(() => {
      expect(screen.queryByTestId('test-type')).not.toBeInTheDocument();
    });

    expect(formRef?.getValues('testTypeId')).toEqual({
      id: 'tableCustomSQLQuery',
      label: 'tableCustomSQLQuery',
    });

    await act(async () => {
      fireEvent.click(screen.getByTestId('test-type-btn'));
    });

    expect(await screen.findByTestId('test-type')).toBeInTheDocument();
    expect(formRef?.getValues('testTypeId')).toBeUndefined();
  });

  it('invokes onContextChange with the current selection context', async () => {
    const onContextChange = jest.fn();
    await act(async () => {
      renderBody({ table: SELECTED_TABLE, onContextChange });
    });

    await waitFor(() => {
      expect(onContextChange).toHaveBeenCalled();
    });

    const lastCall =
      onContextChange.mock.calls[onContextChange.mock.calls.length - 1][0];

    expect(lastCall.selectedTestLevel).toBe(TestLevel.TABLE);
    expect(typeof lastCall.generateName).toBe('function');
    expect(lastCall.canCreatePipeline).toBe(true);
  });

  describe('isEditMode', () => {
    it('does not render the test-level cards in edit mode', async () => {
      await act(async () => {
        renderBody({ table: SELECTED_TABLE, isEditMode: true });
      });

      expect(screen.queryByText('label.table-level')).not.toBeInTheDocument();
      expect(screen.queryByText('label.column-level')).not.toBeInTheDocument();
      expect(
        screen.queryByText('label.dimension-level')
      ).not.toBeInTheDocument();
    });

    it('disables the table select in edit mode', async () => {
      await act(async () => {
        renderBody({ table: SELECTED_TABLE, isEditMode: true });
      });

      const tableSelect = await screen.findByTestId('selectedTable');
      const input = tableSelect.querySelector('input');

      expect(input).toBeDisabled();
    });

    it('disables the column select in edit mode', async () => {
      await act(async () => {
        renderBody({ table: SELECTED_TABLE, isEditMode: true });
      });

      await act(async () => {
        formRef?.setValue('testLevel', TestLevel.COLUMN);
      });

      const columnSelect = await screen.findByTestId('selectedColumn');
      const columnButton = columnSelect.querySelector('button');

      expect(columnButton).toBeDisabled();
    });

    it('disables the test type select in edit mode', async () => {
      await act(async () => {
        renderBody({ table: SELECTED_TABLE, isEditMode: true });
      });

      await waitFor(() => {
        expect(mockGetListTestDefinitions).toHaveBeenCalled();
      });

      const testTypeSelect = await screen.findByTestId('test-type');
      const testTypeInput = testTypeSelect.querySelector('input');

      expect(testTypeInput).toBeDisabled();
    });

    it('disables the name field in edit mode', async () => {
      await act(async () => {
        renderBody({ table: SELECTED_TABLE, isEditMode: true });
      });

      const nameField = await screen.findByTestId('test-case-name');
      const nameInput = nameField.querySelector('input');

      expect(nameInput).toBeDisabled();
    });

    it('does not render the custom-query toggle in edit mode', async () => {
      await act(async () => {
        renderBody({ table: SELECTED_TABLE, isEditMode: true });
      });

      await waitFor(() => {
        expect(mockGetListTestDefinitions).toHaveBeenCalled();
      });

      expect(screen.queryByTestId('custom-query')).not.toBeInTheDocument();
    });

    it('does not render the scheduler section in edit mode', async () => {
      await act(async () => {
        renderBody({ table: SELECTED_TABLE, isEditMode: true });
      });

      await waitFor(() => {
        expect(mockGetListTestDefinitions).toHaveBeenCalled();
      });

      expect(screen.queryByTestId('pipeline-name')).not.toBeInTheDocument();
    });

    it('renders the display name field in edit mode', async () => {
      await act(async () => {
        renderBody({ table: SELECTED_TABLE, isEditMode: true });
      });

      expect(await screen.findByTestId('display-name')).toBeInTheDocument();
    });

    it('does not render the display name field in create mode', async () => {
      await act(async () => {
        renderBody({ table: SELECTED_TABLE });
      });

      expect(screen.queryByTestId('display-name')).not.toBeInTheDocument();
    });

    it('does not auto-generate the test name in edit mode', async () => {
      await act(async () => {
        renderBody({ table: SELECTED_TABLE, isEditMode: true });
      });

      await waitFor(() => {
        expect(mockGetListTestDefinitions).toHaveBeenCalled();
      });

      await act(async () => {
        formRef?.setValue('testTypeId', {
          id: TEST_DEFINITION_FQN,
          label: 'Column Values To Be Between',
        } as never);
      });

      await waitFor(() => {
        expect(mockGetListTestDefinitions).toHaveBeenCalled();
      });

      expect(formRef?.getValues('testName')).toBeFalsy();
    });

    it('keeps the prefilled test type and column when the source fields already carry edit values', async () => {
      await act(async () => {
        renderBody(
          { table: SELECTED_TABLE, isEditMode: true },
          {
            testLevel: TestLevel.COLUMN,
            selectedTable: TABLE_ITEM,
            selectedColumn: 'email',
            testTypeId: {
              id: TEST_DEFINITION_FQN,
              label: 'Column Values To Be Between',
            } as never,
          }
        );
      });

      await waitFor(() => {
        expect(mockGetListTestDefinitions).toHaveBeenCalled();
      });

      expect(formRef?.getValues('selectedColumn')).toBe('email');
      expect(formRef?.getValues('testTypeId')).toEqual({
        id: TEST_DEFINITION_FQN,
        label: 'Column Values To Be Between',
      });
    });

    it('keeps the prefilled dimension columns and top dimensions on a column-dimension edit', async () => {
      await act(async () => {
        renderBody(
          { table: SELECTED_TABLE, isEditMode: true },
          {
            testLevel: TestLevel.COLUMN_DIMENSION,
            selectedTable: TABLE_ITEM,
            selectedColumn: 'email',
            dimensionColumns: [{ id: 'id', label: 'id' }],
            topDimensions: 5,
          }
        );
      });

      await waitFor(() => {
        expect(mockGetListTestDefinitions).toHaveBeenCalled();
      });

      expect(formRef?.getValues('selectedColumn')).toBe('email');
      expect(formRef?.getValues('dimensionColumns')).toEqual([
        { id: 'id', label: 'id' },
      ]);
      expect(formRef?.getValues('topDimensions')).toBe(5);
    });

    it('keeps the prefilled custom dimension instead of the test definition one', async () => {
      mockGetListTestDefinitions.mockResolvedValue({
        data: [{ ...TEST_DEFINITION, dataQualityDimension: 'Accuracy' }],
        paging: { total: 1 },
      } as never);

      await act(async () => {
        renderBody(
          { table: SELECTED_TABLE, isEditMode: true },
          {
            testLevel: TestLevel.TABLE,
            selectedTable: TABLE_ITEM,
            dataQualityDimension: { id: 'Timeliness', label: 'Timeliness' },
          }
        );
      });

      await waitFor(() => {
        expect(mockGetListTestDefinitions).toHaveBeenCalled();
      });

      expect(formRef?.getValues('dataQualityDimension')).toEqual({
        id: 'Timeliness',
        label: 'Timeliness',
      });
    });
  });

  describe('showOnlyParameter', () => {
    it('renders only the test-type card and hides other sections', async () => {
      await act(async () => {
        renderBody({ table: SELECTED_TABLE, showOnlyParameter: true });
      });

      expect(screen.getByTestId('test-type-card')).toBeInTheDocument();
      expect(screen.queryByTestId('select-table-card')).not.toBeInTheDocument();
      expect(screen.queryByTestId('test-details-card')).not.toBeInTheDocument();
      expect(screen.queryByTestId('pipeline-name')).not.toBeInTheDocument();
    });

    it('keeps the dimension field, it is edited from the parameter box', async () => {
      await act(async () => {
        renderBody({ table: SELECTED_TABLE, showOnlyParameter: true });
      });

      expect(
        await screen.findByTestId('data-quality-dimension')
      ).toBeInTheDocument();
    });
  });

  describe('threshold preview', () => {
    const THRESHOLD_DEFINITION = {
      ...TEST_DEFINITION,
      name: 'columnValuesToBeNotNull',
      fullyQualifiedName: 'columnValuesToBeNotNull',
      displayName: 'Column Values To Be Not Null',
      parameterDefinition: [
        {
          name: 'threshold',
          displayName: 'Failure Threshold',
          dataType: 'NUMBER',
        },
        {
          name: 'thresholdUnit',
          displayName: 'Threshold Unit',
          dataType: 'STRING',
          optionValues: ['ABSOLUTE', 'PERCENTAGE'],
        },
      ],
    } as unknown as TestDefinition;

    const selectThresholdTest = async () => {
      mockGetListTestDefinitions.mockResolvedValue({
        data: [THRESHOLD_DEFINITION],
        paging: { total: 1 },
      } as never);

      await act(async () => {
        renderBody({ table: SELECTED_TABLE });
      });

      await waitFor(() => {
        expect(mockGetListTestDefinitions).toHaveBeenCalled();
      });

      await act(async () => {
        formRef?.setValue('testTypeId', {
          id: 'columnValuesToBeNotNull',
          label: 'Column Values To Be Not Null',
        } as never);
        formRef?.setValue('params.threshold', 50 as never);
      });
    };

    it('notes the sample the threshold is measured on, read from the real response shape', async () => {
      // GET /tables/{id}/tableProfilerConfig nests the sample under
      // `profileSampleConfig.config` — reading it off the config root silently
      // dropped the note even though the request succeeded.
      mockGetTableProfilerConfig.mockResolvedValue({
        tableProfilerConfig: {
          profileSampleConfig: {
            sampleConfigType: 'STATIC',
            config: {
              profileSample: 10,
              profileSampleType: 'PERCENTAGE',
            },
          },
        },
      } as never);

      await selectThresholdTest();

      expect(
        await screen.findByTestId('threshold-sampling-warning')
      ).toBeInTheDocument();
      expect(mockGetTableProfilerConfig).toHaveBeenCalledWith('table-id');
    });

    it('omits the note when the table is profiled in full', async () => {
      mockGetTableProfilerConfig.mockResolvedValue({
        tableProfilerConfig: { computeColumnMetrics: true },
      } as never);

      await selectThresholdTest();

      expect(
        await screen.findByTestId('threshold-preview')
      ).toBeInTheDocument();
      expect(
        screen.queryByTestId('threshold-sampling-warning')
      ).not.toBeInTheDocument();
    });

    it('does not ask for the profiler config of a test without a threshold', async () => {
      await act(async () => {
        renderBody({ table: SELECTED_TABLE });
      });

      await act(async () => {
        formRef?.setValue('testTypeId', {
          id: TEST_DEFINITION_FQN,
          label: 'Column Values To Be Between',
        } as never);
      });

      expect(mockGetTableProfilerConfig).not.toHaveBeenCalled();
    });
  });
});
