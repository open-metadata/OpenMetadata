/*
 *  Copyright 2022 Collate.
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

import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { DefaultColumnOrder } from '../../../generated/api/configuration/appConfiguration';
import { Column } from '../../../generated/entity/data/container';
import { Table } from '../../../generated/entity/data/table';
import { usePersistentStorage } from '../../../hooks/currentUserStore/useCurrentUserStore';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { MOCK_TABLE } from '../../../mocks/TableData.mock';
import { getTypeByFQN } from '../../../rest/metadataTypeAPI';
import {
  getTableColumnsByFQN,
  searchTableColumnsByFQN,
  updateTableColumn,
} from '../../../rest/tableAPI';
import { getTestCaseExecutionSummary } from '../../../rest/testAPI';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import { getAllTags } from '../../../utils/TableTags/TableTags.utils';
import { showErrorToast } from '../../../utils/ToastUtils';
import { useGenericContext } from '../../Customization/GenericProvider/GenericContext';
import SchemaTable from './SchemaTable.component';

const mockTableConstraints = [
  {
    constraintType: 'PRIMARY_KEY',
    columns: ['address_id', 'shop_id'],
  },
] as Table['tableConstraints'];
const mockColumns = [
  {
    name: 'comments',
    dataType: 'STRING',
    dataLength: 1,
    dataTypeDisplay: 'string',
    fullyQualifiedName:
      'bigquery_gcp.ecommerce.shopify.raw_product_catalog.comments',
    tags: [],
    constraint: 'NULL',
    ordinalPosition: 1,
  },
  {
    name: 'products',
    dataType: 'ARRAY',
    arrayDataType: 'STRUCT',
    dataLength: 1,
    dataTypeDisplay:
      'array<struct<product_id:character varying(24),price:int,onsale:boolean,tax:int,weight:int,others:int,vendor:character varying(64), stock:int>>',
    fullyQualifiedName:
      'bigquery_gcp.ecommerce.shopify.raw_product_catalog.products',
    tags: [],
    constraint: 'NULL',
    ordinalPosition: 2,
  },
  {
    name: 'platform',
    dataType: 'STRING',
    dataLength: 1,
    dataTypeDisplay: 'string',
    fullyQualifiedName:
      'bigquery_gcp.ecommerce.shopify.raw_product_catalog.platform',
    tags: [],
    constraint: 'NULL',
    ordinalPosition: 3,
  },
] as Column[];

const mockColumnsWithNested = [
  {
    name: 'comments',
    dataType: 'STRING',
    dataLength: 1,
    dataTypeDisplay: 'string',
    fullyQualifiedName:
      'bigquery_gcp.ecommerce.shopify.raw_product_catalog.comments',
    tags: [],
    constraint: 'NULL',
    ordinalPosition: 1,
  },
  {
    name: 'products',
    dataType: 'ARRAY',
    arrayDataType: 'STRUCT',
    dataLength: 1,
    dataTypeDisplay:
      'array<struct<product_id:character varying(24),price:int,onsale:boolean>>',
    fullyQualifiedName:
      'bigquery_gcp.ecommerce.shopify.raw_product_catalog.products',
    tags: [],
    constraint: 'NULL',
    ordinalPosition: 2,
    children: [
      {
        name: 'product_id',
        dataType: 'VARCHAR',
        dataLength: 24,
        dataTypeDisplay: 'character varying(24)',
        fullyQualifiedName:
          'bigquery_gcp.ecommerce.shopify.raw_product_catalog.products.product_id',
        tags: [],
        description: 'Original product ID description',
        ordinalPosition: 1,
      },
      {
        name: 'price',
        dataType: 'INT',
        dataTypeDisplay: 'int',
        fullyQualifiedName:
          'bigquery_gcp.ecommerce.shopify.raw_product_catalog.products.price',
        tags: [],
        ordinalPosition: 2,
      },
      {
        name: 'onsale',
        dataType: 'BOOLEAN',
        dataTypeDisplay: 'boolean',
        fullyQualifiedName:
          'bigquery_gcp.ecommerce.shopify.raw_product_catalog.products.onsale',
        tags: [],
        ordinalPosition: 3,
      },
    ],
  },
] as Column[];

const mockGenericContextProps = {
  data: {
    ...MOCK_TABLE,
    columns: mockColumns,
    tableConstraints: mockTableConstraints,
  } as Table,
  permissions: DEFAULT_ENTITY_PERMISSION,
  type: 'table',
  setDisplayedColumns: jest.fn(),
};

jest.mock('../../Customization/GenericProvider/GenericContext', () => ({
  useGenericContext: jest
    .fn()
    .mockImplementation(() => mockGenericContextProps),
}));

jest.mock('../../../rest/tableAPI', () => ({
  getTableColumnsByFQN: jest.fn().mockImplementation(() =>
    Promise.resolve({
      data: mockColumns,
      paging: { total: mockColumns.length },
    })
  ),
  searchTableColumnsByFQN: jest.fn().mockImplementation(() =>
    Promise.resolve({
      data: mockColumns,
      paging: { total: mockColumns.length },
    })
  ),
  updateTableColumn: jest.fn(),
}));

const mockColumnCustomProperties = [
  {
    name: 'businessOwner',
    displayName: 'Business Owner',
    description: 'Who owns this column from a business perspective.',
    propertyType: {
      id: 'string-type-id',
      type: 'type',
      name: 'string',
      fullyQualifiedName: 'string',
    },
  },
  {
    name: 'piiCategory',
    description: 'PII classification.',
    propertyType: {
      id: 'string-type-id',
      type: 'type',
      name: 'string',
      fullyQualifiedName: 'string',
    },
  },
];

jest.mock('../../../rest/metadataTypeAPI', () => ({
  getTypeByFQN: jest.fn().mockImplementation(() =>
    Promise.resolve({
      name: 'tableColumn',
      customProperties: mockColumnCustomProperties,
    })
  ),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  ...jest.requireActual('../../../utils/ToastUtils'),
  showErrorToast: jest.fn(),
}));

jest.mock('./ColumnCustomPropertyCell', () => ({
  ColumnCustomPropertyCell: jest
    .fn()
    .mockImplementation(
      ({ property, record, hasEditPermissions, onExtensionUpdate }) => (
        <div data-testid={`property-value-${property.name}`}>
          <span data-testid="property-cell-value">
            {String(record.extension?.[property.name] ?? '')}
          </span>
          {hasEditPermissions && (
            <>
              <button
                data-testid={`property-cell-save-${property.name}`}
                onClick={() =>
                  onExtensionUpdate(record, {
                    ...record.extension,
                    [property.name]: 'updated',
                  })
                }>
                save
              </button>
              <button
                data-testid={`property-cell-clear-${property.name}`}
                onClick={() => onExtensionUpdate(record, undefined)}>
                clear
              </button>
            </>
          )}
        </div>
      )
    ),
}));

jest.mock('../../../utils/FqnUtils', () => ({
  getPartialNameFromTableFQN: jest.fn().mockImplementation((value) => value),
}));

jest.mock('../../../utils/TableUtils', () => {
  const actual = jest.requireActual('../../../utils/TableUtils');
  const flattenColumnsMock = (items: Column[]): Column[] => {
    if (!items || items.length === 0) {
      return [];
    }
    const result: Column[] = [];
    items.forEach((item) => {
      result.push(item);
      if (item.children && item.children.length > 0) {
        result.push(...flattenColumnsMock(item.children));
      }
    });

    return result;
  };

  return {
    ...actual,
    getAllRowKeysByKeyName: jest.fn(),
    pruneEmptyChildren: jest.fn().mockImplementation((value) => value),
    makeData: jest.fn().mockImplementation((value) => value),
    prepareConstraintIcon: jest.fn(),
    updateFieldTags: jest.fn(),
    flattenColumns: jest.fn().mockImplementation(flattenColumnsMock),
    getTableExpandableConfig: jest.fn().mockImplementation(() => ({
      expandIcon: jest.fn(({ onExpand, expandable, record }) =>
        expandable ? (
          <button
            data-testid="expand-icon"
            onClick={(e) => onExpand(record, e)}>
            ExpandIcon
          </button>
        ) : null
      ),
    })),
    getTableColumnConfigSelections: jest
      .fn()
      .mockReturnValue([
        'name',
        'description',
        'dataTypeDisplay',
        'tags',
        'glossary',
      ]),
    updateColumnInNestedStructure: actual.updateColumnInNestedStructure,
  };
});

jest.mock(
  '../../common/EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider',
  () => ({
    EntityAttachmentProvider: jest
      .fn()
      .mockImplementation(({ children }) => <div>{children}</div>),
  })
);

jest.mock('../../../hooks/useFqn', () => ({
  useFqn: jest.fn().mockReturnValue({
    fqn: MOCK_TABLE.fullyQualifiedName,
    entityFqn: MOCK_TABLE.fullyQualifiedName,
    columnFqn: '',
  }),
}));

const columnsWithDisplayName = [
  {
    name: 'comments',
    displayName: 'Comments',
    dataType: 'STRING',
    dataLength: 1,
    dataTypeDisplay: 'string',
    fullyQualifiedName:
      'bigquery_gcp.ecommerce.shopify.raw_product_catalog.comments',
    tags: [],
    constraint: 'NULL',
    ordinalPosition: 1,
  },
  {
    name: 'products',
    dataType: 'ARRAY',
    arrayDataType: 'STRUCT',
    dataLength: 1,
    dataTypeDisplay:
      'array<struct<product_id:character varying(24),price:int,onsale:boolean,tax:int,weight:int,others:int,vendor:character varying(64), stock:int>>',
    fullyQualifiedName:
      'bigquery_gcp.ecommerce.shopify.raw_product_catalog.products',
    tags: [],
    constraint: 'NULL',
    ordinalPosition: 2,
  },
  {
    name: 'platform',
    dataType: 'STRING',
    dataLength: 1,
    dataTypeDisplay: 'string',
    fullyQualifiedName:
      'bigquery_gcp.ecommerce.shopify.raw_product_catalog.platform',
    tags: [],
    constraint: 'NULL',
    ordinalPosition: 3,
  },
] as Column[];

jest.mock('../../../hooks/authHooks', () => {
  return {
    useAuth: jest.fn().mockReturnValue({
      userPermissions: jest.fn().mockReturnValue(true),
      isAdminUser: true,
    }),
  };
});

jest.mock('../../common/RichTextEditor/RichTextEditorPreviewerV1', () => {
  return jest.fn().mockReturnValue(<p>RichTextEditorPreviewer</p>);
});

jest.mock(
  '../../Modals/ModalWithMarkdownEditor/ModalWithMarkdownEditor',
  () => ({
    ModalWithMarkdownEditor: jest.fn().mockReturnValue(<p>EditorModal</p>),
  })
);

jest.mock('../../Modals/EntityNameModal/EntityNameModal.component', () => {
  return jest.fn().mockReturnValue(<p>EntityNameModal</p>);
});

jest.mock('../../../utils/TagsUtils', () => ({
  getAllTagsList: jest.fn(() => Promise.resolve([])),
  getTagsHierarchy: jest.fn().mockReturnValue([]),
}));

jest.mock('../../../utils/GlossaryUtils', () => ({
  getGlossaryTermsList: jest.fn(() => Promise.resolve([])),
  getGlossaryTermHierarchy: jest.fn().mockReturnValue([]),
}));

jest.mock('../TableTags/TableTags.component', () => {
  return jest.fn().mockReturnValue(<p>TableTags</p>);
});

jest.mock('../../../utils/TableTags/TableTags.utils', () => ({
  getAllTags: jest.fn(),
  getFilteredTagsData: jest.fn((data) => data),
}));

jest.mock('../TableDescription/TableDescription.component', () => {
  return jest.fn().mockReturnValue(<p>TableDescription</p>);
});

const mockTableScrollValue = jest.fn();

jest.mock('../../../constants/Table.constants', () => ({
  get TABLE_SCROLL_VALUE() {
    return mockTableScrollValue();
  },
}));

jest.mock('../../../rest/testAPI', () => ({
  getTestCaseExecutionSummary: jest.fn().mockResolvedValue({}),
}));

jest.mock('../../../utils/RichTextStringUtils', () => ({
  stringToHTML: jest.fn((text) => text),
}));

jest.mock('../../../utils/FeedUtilsPure', () => ({
  getEntityColumnFQN: jest.fn(),
}));

jest.mock('../../../utils/RouterUtils', () => ({
  getEntityDetailsPath: jest
    .fn()
    .mockImplementation((_entityType, fqn) => `/table/${fqn}`),
  getEntityDetailsUrl: jest
    .fn()
    .mockImplementation((_entityType, fqn) => `http://localhost/table/${fqn}`),
}));

jest.mock('../../../utils/TableColumn.util', () => ({
  columnFilterIcon: jest.fn().mockReturnValue(<p>ColumnFilterIcon</p>),
  descriptionTableObject: jest.fn().mockReturnValue([]),
  ownerTableObject: jest.fn().mockReturnValue([]),
  domainTableObject: jest.fn().mockReturnValue([]),
  dataProductTableObject: jest.fn().mockReturnValue([]),
}));

jest.mock('../../../utils/EntityUtilClassBase', () => ({
  getEntityByFqn: jest.fn(),
  getFqnParts: jest
    .fn()
    .mockImplementation((fqn) => ({ entityFqn: fqn, columnFqn: '' })),
}));

jest.mock('../../../utils/EntityPureUtils', () => ({
  getEntityBulkEditPath: jest.fn(),
}));
jest.mock('../../../utils/EntityNameUtils', () => ({
  getColumnDisplayName: jest.requireActual('../../../utils/EntityNameUtils')
    .getColumnDisplayName,
  getReadableColumnName: jest.requireActual('../../../utils/EntityNameUtils')
    .getReadableColumnName,
  hasDistinctDisplayName: jest.requireActual('../../../utils/EntityNameUtils')
    .hasDistinctDisplayName,
  getEntityName: jest
    .fn()
    .mockImplementation(({ displayName, name }) => displayName || name || ''),
}));
jest.mock('../../../utils/EntityColumnUtils', () => ({
  getFrequentlyJoinedColumns: jest.fn(),
}));
jest.mock('../../../utils/EntitySearchUtils', () => ({
  highlightSearchArrayElement: jest.fn(),
  highlightSearchText: jest.fn().mockImplementation((value) => value),
  renderHighlightedText: jest.fn().mockImplementation((value) => value ?? ''),
}));

jest.mock('../../../constants/Table.constants', () => ({
  COLUMN_CONSTRAINT_TYPE_OPTIONS: [
    { label: 'label.primary-key', value: 'PRIMARY_KEY' },
    { label: 'label.foreign-key', value: 'FOREIGN_KEY' },
    { label: 'label.unique', value: 'UNIQUE' },
  ],
}));

describe('Test EntityTable Component', () => {
  it('starts in source order when that is the tenant default', async () => {
    (getTableColumnsByFQN as jest.Mock).mockClear();
    useApplicationStore.getState().setAppPreferences({
      defaultColumnOrder: DefaultColumnOrder.SourceOrder,
    });

    try {
      await act(async () => {
        renderWithQueryClient(
          <MemoryRouter>
            <SchemaTable />
          </MemoryRouter>
        );
      });

      expect(getTableColumnsByFQN).toHaveBeenCalledWith(
        MOCK_TABLE.fullyQualifiedName,
        expect.objectContaining({ sortBy: 'ordinalPosition', sortOrder: 'asc' })
      );
      expect(getTableColumnsByFQN).not.toHaveBeenCalledWith(
        MOCK_TABLE.fullyQualifiedName,
        expect.objectContaining({ sortBy: 'displayName' })
      );
    } finally {
      useApplicationStore
        .getState()
        .setAppPreferences({ defaultColumnOrder: undefined });
    }
  });

  it('Initially, Table should load', async () => {
    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <SchemaTable />
        </MemoryRouter>
      );
    });

    expect(getTableColumnsByFQN).toHaveBeenCalledWith(
      MOCK_TABLE.fullyQualifiedName,
      {
        fields: 'tags,customMetrics,extension',
        limit: 15,
        offset: 0,
        sortBy: 'displayName',
        sortOrder: 'asc',
      }
    );

    const entityTable = await screen.findByTestId('entity-table');

    screen.debug(entityTable);

    expect(entityTable).toBeInTheDocument();
  });

  it('Should render tags and description components', async () => {
    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <SchemaTable />
        </MemoryRouter>
      );
    });

    expect(getTableColumnsByFQN).toHaveBeenCalledWith(
      MOCK_TABLE.fullyQualifiedName,
      {
        fields: 'tags,customMetrics,extension',
        limit: 15,
        offset: 0,
        sortBy: 'displayName',
        sortOrder: 'asc',
      }
    );

    const tableTags = await screen.findAllByText('TableTags');

    expect(tableTags).toHaveLength(6);

    const tableDescription = screen.getAllByText('TableDescription');

    expect(tableDescription).toHaveLength(3);
  });

  it('should source column tag filter options from the full table columns, not the loaded page', async () => {
    (getTableColumnsByFQN as jest.Mock).mockResolvedValueOnce({
      data: [mockColumns[0]],
      paging: { total: mockColumns.length },
    });

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <SchemaTable />
        </MemoryRouter>
      );
    });

    expect(getAllTags).toHaveBeenCalledWith(mockColumns);
    expect(searchTableColumnsByFQN).not.toHaveBeenCalled();
  });

  it('Table should load empty when no data present', async () => {
    (getTableColumnsByFQN as jest.Mock).mockResolvedValueOnce({
      data: [],
      paging: { total: 0 },
    });

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <SchemaTable />
        </MemoryRouter>
      );
    });

    const entityTable = await screen.findByTestId('entity-table');

    expect(entityTable).toBeInTheDocument();

    const emptyPlaceholder = screen.getByTestId(
      /(no-data|permission-error|search-error|create-error|assign-error)-placeholder/
    );

    expect(emptyPlaceholder).toBeInTheDocument();
  });

  it('should show a column name stored with reserved keywords as the source shows it', async () => {
    (getTableColumnsByFQN as jest.Mock).mockResolvedValue({
      data: [
        {
          ...mockColumns[0],
          name: 'Order Total__reserved__x0b__USD',
          fullyQualifiedName:
            'service.db.schema.table."Order Total__reserved__x0b__USD"',
        },
      ],
      paging: { total: 1 },
    });

    renderWithQueryClient(
      <MemoryRouter>
        <SchemaTable />
      </MemoryRouter>
    );

    const [columnName] = await screen.findAllByTestId('column-name');

    expect(columnName).toHaveTextContent('Order Total USD');
    expect(columnName).not.toHaveTextContent('__reserved__');
    expect(screen.queryByTestId('column-display-name')).not.toBeInTheDocument();
  });

  it('should show a reserved-keyword column name readably under its display name', async () => {
    (getTableColumnsByFQN as jest.Mock).mockResolvedValue({
      data: [
        {
          ...mockColumns[0],
          name: 'Order Total__reserved__x0b__USD',
          displayName: 'Order Total',
          fullyQualifiedName:
            'service.db.schema.table."Order Total__reserved__x0b__USD"',
        },
      ],
      paging: { total: 1 },
    });

    renderWithQueryClient(
      <MemoryRouter>
        <SchemaTable />
      </MemoryRouter>
    );

    expect(await screen.findByTestId('column-display-name')).toHaveTextContent(
      'Order Total'
    );

    const [columnName] = screen.getAllByTestId('column-name');

    expect(columnName).toHaveTextContent('Order Total USD');
    expect(columnName).not.toHaveTextContent('__reserved__');
  });

  it('should show a reserved-keyword column once when its display name is its readable name', async () => {
    (getTableColumnsByFQN as jest.Mock).mockResolvedValue({
      data: [
        {
          ...mockColumns[0],
          name: 'Order Total__reserved__x0b__USD',
          displayName: 'Order Total USD',
          fullyQualifiedName:
            'service.db.schema.table."Order Total__reserved__x0b__USD"',
        },
      ],
      paging: { total: 1 },
    });

    renderWithQueryClient(
      <MemoryRouter>
        <SchemaTable />
      </MemoryRouter>
    );

    const [columnName] = await screen.findAllByTestId('column-name');

    expect(columnName).toHaveTextContent('Order Total USD');
    expect(screen.queryByTestId('column-display-name')).not.toBeInTheDocument();
  });

  it('should not re-merge the loaded page when table columns are unchanged', async () => {
    (getTableColumnsByFQN as jest.Mock).mockResolvedValue({
      data: mockColumns,
      paging: { total: mockColumns.length },
    });
    const setDisplayedColumns = mockGenericContextProps.setDisplayedColumns;
    setDisplayedColumns.mockClear();

    renderWithQueryClient(
      <MemoryRouter>
        <SchemaTable />
      </MemoryRouter>
    );

    expect(await screen.findAllByTestId('column-name')).toHaveLength(3);

    // setDisplayedColumns mirrors every tableColumns update. A mount-time merge or a
    // deep-compare sync would publish a second, re-merged page here.
    const loadedPageUpdates = setDisplayedColumns.mock.calls.filter(
      ([columns]: [Column[]]) => columns.length > 0
    );

    expect(loadedPageUpdates).toHaveLength(1);
  });

  it('should apply column edits from the table context to the loaded page', async () => {
    (getTableColumnsByFQN as jest.Mock).mockResolvedValue({
      data: mockColumns,
      paging: { total: mockColumns.length },
    });
    const { rerender } = renderWithQueryClient(
      <MemoryRouter>
        <SchemaTable />
      </MemoryRouter>
    );

    expect(await screen.findAllByTestId('column-name')).toHaveLength(3);
    expect(screen.queryByTestId('column-display-name')).not.toBeInTheDocument();

    // Built once so the reference stays stable across renders, like the React Query cache.
    const editedContext = {
      ...mockGenericContextProps,
      data: {
        ...mockGenericContextProps.data,
        columns: mockColumns.map((col) =>
          col.name === 'comments'
            ? { ...col, displayName: 'Edited Comments' }
            : col
        ),
      },
    };
    (useGenericContext as jest.Mock).mockImplementation(() => editedContext);

    try {
      rerender(
        <MemoryRouter>
          <SchemaTable />
        </MemoryRouter>
      );

      expect(
        await screen.findByTestId('column-display-name')
      ).toHaveTextContent('Edited Comments');
    } finally {
      (useGenericContext as jest.Mock).mockImplementation(
        () => mockGenericContextProps
      );
    }
  });

  describe('column test summary', () => {
    const renderWithTable = async (table: Table) => {
      (useGenericContext as jest.Mock).mockImplementation(() => ({
        ...mockGenericContextProps,
        data: table,
      }));
      await act(async () => {
        renderWithQueryClient(
          <MemoryRouter>
            <SchemaTable />
          </MemoryRouter>
        );
      });

      expect(await screen.findByTestId('entity-table')).toBeInTheDocument();
    };

    afterEach(() => {
      (useGenericContext as jest.Mock).mockImplementation(
        () => mockGenericContextProps
      );
    });

    it('should not request a summary when the table has no test suite', async () => {
      const { testSuite: _testSuite, ...tableWithoutSuite } =
        mockGenericContextProps.data;

      await renderWithTable(tableWithoutSuite as Table);

      expect(getTestCaseExecutionSummary).not.toHaveBeenCalled();
    });

    it("should request the summary of the table's own test suite", async () => {
      await renderWithTable({
        ...mockGenericContextProps.data,
        testSuite: { id: 'table-suite-id', type: 'testSuite' },
      });

      expect(getTestCaseExecutionSummary).toHaveBeenCalledWith(
        'table-suite-id'
      );
    });

    it('should request the new summary when the table switches test suite', async () => {
      const withSuite = (id: string) => ({
        ...mockGenericContextProps,
        data: {
          ...mockGenericContextProps.data,
          testSuite: { id, type: 'testSuite' },
        },
      });
      (useGenericContext as jest.Mock).mockImplementation(() =>
        withSuite('first-suite-id')
      );
      const { rerender } = renderWithQueryClient(
        <MemoryRouter>
          <SchemaTable />
        </MemoryRouter>
      );

      expect(await screen.findByTestId('entity-table')).toBeInTheDocument();

      (useGenericContext as jest.Mock).mockImplementation(() =>
        withSuite('second-suite-id')
      );
      await act(async () => {
        rerender(
          <MemoryRouter>
            <SchemaTable />
          </MemoryRouter>
        );
      });

      expect(getTestCaseExecutionSummary).toHaveBeenNthCalledWith(
        1,
        'first-suite-id'
      );
      expect(getTestCaseExecutionSummary).toHaveBeenLastCalledWith(
        'second-suite-id'
      );
    });
  });

  it('should render column name only if displayName is not present', async () => {
    (getTableColumnsByFQN as jest.Mock).mockResolvedValue({
      data: mockColumns,
      paging: { total: mockColumns.length },
    });
    renderWithQueryClient(
      <MemoryRouter>
        <SchemaTable />
      </MemoryRouter>
    );

    const columnNames = await screen.findAllByTestId('column-name');

    expect(columnNames).toHaveLength(3);

    expect(columnNames[0].textContent).toBe('comments');
    expect(columnNames[1].textContent).toBe('products');
    expect(columnNames[2].textContent).toBe('platform');
  });

  it('should render column name & displayName for column if both presents', async () => {
    (getTableColumnsByFQN as jest.Mock).mockResolvedValue({
      data: columnsWithDisplayName,
      paging: { total: columnsWithDisplayName.length },
    });
    renderWithQueryClient(
      <MemoryRouter>
        <SchemaTable />
      </MemoryRouter>
    );

    const columnDisplayName = await screen.findAllByTestId(
      'column-display-name'
    );
    const columnName = await screen.findAllByTestId('column-name');

    expect(columnDisplayName[0]).toBeInTheDocument();
    expect(columnName[0]).toBeInTheDocument();

    expect(columnDisplayName[0].textContent).toBe('Comments');
    expect(columnName[0].textContent).toBe('comments');
  });

  it('should render the column name once when displayName matches it', async () => {
    (getTableColumnsByFQN as jest.Mock).mockResolvedValue({
      data: columnsWithDisplayName.map((column) => ({
        ...column,
        displayName: column.name,
      })),
      paging: { total: columnsWithDisplayName.length },
    });
    renderWithQueryClient(
      <MemoryRouter>
        <SchemaTable />
      </MemoryRouter>
    );

    const columnNames = await screen.findAllByTestId('column-name');

    expect(columnNames).toHaveLength(columnsWithDisplayName.length);
    expect(columnNames[0].textContent).toBe('comments');
    expect(screen.queryByTestId('column-display-name')).not.toBeInTheDocument();
  });

  it('should not render edit displayName button is table is deleted', async () => {
    mockGenericContextProps.data = {
      ...MOCK_TABLE,
      columns: columnsWithDisplayName,
    } as Table;
    renderWithQueryClient(
      <MemoryRouter>
        <SchemaTable />
      </MemoryRouter>
    );

    expect(
      screen.queryByTestId('edit-displayName-button')
    ).not.toBeInTheDocument();
  });

  it('should render copy column link button for each column', async () => {
    (getTableColumnsByFQN as jest.Mock).mockResolvedValue({
      data: mockColumns,
      paging: { total: mockColumns.length },
    });

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <SchemaTable />
        </MemoryRouter>
      );
    });

    const copyButtons = await screen.findAllByTestId('copy-column-link-button');

    expect(copyButtons).toHaveLength(3);
  });

  it('should copy column link to clipboard when copy button is clicked', async () => {
    const mockWriteText = jest.fn().mockResolvedValue(undefined);
    Object.assign(navigator, {
      clipboard: {
        writeText: mockWriteText,
      },
    });
    Object.defineProperty(window, 'isSecureContext', {
      value: true,
      writable: true,
    });

    (getTableColumnsByFQN as jest.Mock).mockResolvedValue({
      data: mockColumns,
      paging: { total: mockColumns.length },
    });

    await act(async () => {
      renderWithQueryClient(
        <MemoryRouter>
          <SchemaTable />
        </MemoryRouter>
      );
    });

    const copyButtons = await screen.findAllByTestId('copy-column-link-button');

    await act(async () => {
      fireEvent.click(copyButtons[0]);
    });

    expect(mockWriteText).toHaveBeenCalledWith(
      expect.stringContaining(mockColumns[0].fullyQualifiedName ?? '')
    );
  });

  describe('Nested Column Updates', () => {
    it('should render table with nested columns', async () => {
      (getTableColumnsByFQN as jest.Mock).mockResolvedValue({
        data: mockColumnsWithNested,
        paging: { total: mockColumnsWithNested.length },
      });

      mockGenericContextProps.data = {
        ...MOCK_TABLE,
        columns: mockColumnsWithNested,
      } as Table;

      await act(async () => {
        renderWithQueryClient(
          <MemoryRouter>
            <SchemaTable />
          </MemoryRouter>
        );
      });

      const entityTable = await screen.findByTestId('entity-table');

      expect(entityTable).toBeInTheDocument();
      expect(getTableColumnsByFQN).toHaveBeenCalledWith(
        MOCK_TABLE.fullyQualifiedName,
        expect.objectContaining({
          fields: 'tags,customMetrics,extension',
        })
      );
    });

    it('should have updateColumnInNestedStructure available in TableUtils', () => {
      const {
        updateColumnInNestedStructure,
      } = require('../../../utils/TablePureUtils');

      expect(updateColumnInNestedStructure).toBeDefined();
      expect(typeof updateColumnInNestedStructure).toBe('function');
    });

    it('should support nested column structure with children', async () => {
      (getTableColumnsByFQN as jest.Mock).mockResolvedValue({
        data: mockColumnsWithNested,
        paging: { total: mockColumnsWithNested.length },
      });

      mockGenericContextProps.data = {
        ...MOCK_TABLE,
        columns: mockColumnsWithNested,
      } as Table;

      await act(async () => {
        renderWithQueryClient(
          <MemoryRouter>
            <SchemaTable />
          </MemoryRouter>
        );
      });

      expect(mockColumnsWithNested[1].children).toBeDefined();
      expect(mockColumnsWithNested[1].children).toHaveLength(3);
      expect(mockColumnsWithNested[1].children?.[0].name).toBe('product_id');
    });
  });

  // Task 8 Batch 3: editDisplayNamePermission's raw
  // `(tablePermissions.EditDisplayName || tablePermissions.EditAll) && !deleted` ->
  // canEditDisplayName (getDerivedPermissionFlags). Documented explicit-deny-wins behavior
  // change (Task 6 Finding 1 / Task 8 Batch 2 precedent): an explicit
  // `EditDisplayName: false` now wins over a bare `EditAll: true` grant, where the old raw OR
  // granted regardless.
  describe('editDisplayNamePermission (explicit-deny-wins)', () => {
    afterEach(() => {
      mockGenericContextProps.permissions = DEFAULT_ENTITY_PERMISSION;
    });

    it('grants the edit displayName button via EditAll when EditDisplayName is not present', async () => {
      (getTableColumnsByFQN as jest.Mock).mockResolvedValueOnce({
        data: columnsWithDisplayName,
        paging: { total: columnsWithDisplayName.length },
      });
      mockGenericContextProps.data = {
        ...MOCK_TABLE,
        columns: columnsWithDisplayName,
      } as Table;
      // Deliberately NOT spreading DEFAULT_ENTITY_PERMISSION here: it defines every
      // Operation key (including EditDisplayName) as an explicit `false`, which would make
      // getPrioritizedEditPermission's "key present" check see EditDisplayName as an explicit
      // deny rather than absent, masking the EditAll fallback this test exists to cover.
      mockGenericContextProps.permissions = {
        EditAll: true,
      } as OperationPermission;

      renderWithQueryClient(
        <MemoryRouter>
          <SchemaTable />
        </MemoryRouter>
      );

      expect(
        await screen.findAllByTestId('edit-displayName-button')
      ).not.toHaveLength(0);
    });

    it('denies the edit displayName button when EditDisplayName is explicitly false, even with EditAll true', async () => {
      (getTableColumnsByFQN as jest.Mock).mockResolvedValueOnce({
        data: columnsWithDisplayName,
        paging: { total: columnsWithDisplayName.length },
      });
      mockGenericContextProps.data = {
        ...MOCK_TABLE,
        columns: columnsWithDisplayName,
      } as Table;
      mockGenericContextProps.permissions = {
        ...DEFAULT_ENTITY_PERMISSION,
        EditAll: true,
        EditDisplayName: false,
      };

      renderWithQueryClient(
        <MemoryRouter>
          <SchemaTable />
        </MemoryRouter>
      );

      await screen.findAllByTestId('column-name');

      expect(
        screen.queryByTestId('edit-displayName-button')
      ).not.toBeInTheDocument();
    });
  });

  describe('column-level custom property columns', () => {
    const columnsWithExtension = mockColumns.map((column, index) => ({
      ...column,
      extension: { businessOwner: `owner-${index}` },
    }));

    const setSelectedTableColumns = (selected: string[]) => {
      useApplicationStore.setState({
        currentUser: { id: 'test-user-id', name: 'test-user' },
      } as never);
      usePersistentStorage.setState({
        preferences: {
          'test-user': {
            selectedEntityTableColumns: { table: selected },
          },
        },
      } as never);
    };

    beforeEach(() => {
      (getTableColumnsByFQN as jest.Mock).mockResolvedValue({
        data: columnsWithExtension,
        paging: { total: columnsWithExtension.length },
      });
      mockGenericContextProps.data = {
        ...MOCK_TABLE,
        columns: columnsWithExtension,
      } as Table;
    });

    afterEach(() => {
      mockGenericContextProps.permissions = DEFAULT_ENTITY_PERMISSION;
      mockGenericContextProps.data = {
        ...MOCK_TABLE,
        columns: mockColumns,
        tableConstraints: mockTableConstraints,
      } as Table;
      (getTableColumnsByFQN as jest.Mock).mockResolvedValue({
        data: mockColumns,
        paging: { total: mockColumns.length },
      });
      useApplicationStore.setState({ currentUser: undefined } as never);
      usePersistentStorage.setState({ preferences: {} } as never);
    });

    it('does not fetch the column type when the user cannot view custom fields', async () => {
      await act(async () => {
        renderWithQueryClient(
          <MemoryRouter>
            <SchemaTable />
          </MemoryRouter>
        );
      });

      await screen.findAllByTestId('column-name');

      expect(getTypeByFQN).not.toHaveBeenCalled();
      expect(screen.queryByText('Business Owner')).not.toBeInTheDocument();
    });

    it('shows an error toast and no property columns when the column type cannot be fetched', async () => {
      const error = new Error('type fetch failed');
      mockGenericContextProps.permissions = {
        ...DEFAULT_ENTITY_PERMISSION,
        ViewCustomFields: true,
      };
      setSelectedTableColumns([
        'description',
        'columnCustomProperty.businessOwner',
      ]);
      (getTypeByFQN as jest.Mock).mockRejectedValueOnce(error);

      await act(async () => {
        renderWithQueryClient(
          <MemoryRouter>
            <SchemaTable />
          </MemoryRouter>
        );
      });

      expect(await screen.findAllByTestId('column-name')).toHaveLength(
        columnsWithExtension.length
      );

      await waitFor(() => expect(showErrorToast).toHaveBeenCalledWith(error));

      expect(getTypeByFQN).toHaveBeenCalledWith('tableColumn');
      expect(screen.queryByText('Business Owner')).not.toBeInTheDocument();
    });

    it('fetches the column type but keeps property columns hidden by default', async () => {
      mockGenericContextProps.permissions = {
        ...DEFAULT_ENTITY_PERMISSION,
        ViewCustomFields: true,
      };

      await act(async () => {
        renderWithQueryClient(
          <MemoryRouter>
            <SchemaTable />
          </MemoryRouter>
        );
      });

      await screen.findAllByTestId('column-name');

      expect(getTypeByFQN).toHaveBeenCalledWith('tableColumn');
      expect(screen.queryByText('Business Owner')).not.toBeInTheDocument();
      expect(screen.queryByText('piiCategory')).not.toBeInTheDocument();
      expect(
        screen.queryByTestId('property-value-businessOwner')
      ).not.toBeInTheDocument();
    });

    it('renders one toggleable column per property and shows only the selected ones', async () => {
      mockGenericContextProps.permissions = {
        ...DEFAULT_ENTITY_PERMISSION,
        ViewCustomFields: true,
      };
      setSelectedTableColumns([
        'description',
        'dataTypeDisplay',
        'columnCustomProperty.businessOwner',
      ]);

      await act(async () => {
        renderWithQueryClient(
          <MemoryRouter>
            <SchemaTable />
          </MemoryRouter>
        );
      });

      expect(await screen.findByText('Business Owner')).toBeInTheDocument();
      expect(screen.queryByText('piiCategory')).not.toBeInTheDocument();

      const cells = await screen.findAllByTestId(
        'property-value-businessOwner'
      );

      expect(cells).toHaveLength(columnsWithExtension.length);
      expect(screen.getByText('owner-0')).toBeInTheDocument();
      expect(
        screen.queryByTestId('property-value-piiCategory')
      ).not.toBeInTheDocument();
      expect(
        screen.queryByTestId('property-cell-save-businessOwner')
      ).not.toBeInTheDocument();
    });

    it('updates the column extension inline when the user can edit custom fields', async () => {
      mockGenericContextProps.permissions = {
        ...DEFAULT_ENTITY_PERMISSION,
        ViewCustomFields: true,
        EditCustomFields: true,
      };
      setSelectedTableColumns([
        'description',
        'columnCustomProperty.businessOwner',
      ]);
      (updateTableColumn as jest.Mock).mockResolvedValue({
        ...columnsWithExtension[0],
        extension: { businessOwner: 'updated' },
      });

      await act(async () => {
        renderWithQueryClient(
          <MemoryRouter>
            <SchemaTable />
          </MemoryRouter>
        );
      });

      const saveButtons = await screen.findAllByTestId(
        'property-cell-save-businessOwner'
      );

      await act(async () => {
        fireEvent.click(saveButtons[0]);
      });

      expect(updateTableColumn).toHaveBeenCalledWith(
        columnsWithExtension[0].fullyQualifiedName,
        { extension: { businessOwner: 'updated' } }
      );
      expect(await screen.findByText('updated')).toBeInTheDocument();
    });

    it('sends an empty extension when the last property value is cleared', async () => {
      mockGenericContextProps.permissions = {
        ...DEFAULT_ENTITY_PERMISSION,
        ViewCustomFields: true,
        EditCustomFields: true,
      };
      setSelectedTableColumns([
        'description',
        'columnCustomProperty.businessOwner',
      ]);
      (updateTableColumn as jest.Mock).mockResolvedValue({
        ...columnsWithExtension[0],
        extension: {},
      });

      await act(async () => {
        renderWithQueryClient(
          <MemoryRouter>
            <SchemaTable />
          </MemoryRouter>
        );
      });

      const clearButtons = await screen.findAllByTestId(
        'property-cell-clear-businessOwner'
      );

      await act(async () => {
        fireEvent.click(clearButtons[0]);
      });

      expect(updateTableColumn).toHaveBeenCalledWith(
        columnsWithExtension[0].fullyQualifiedName,
        { extension: {} }
      );
    });
  });
});
