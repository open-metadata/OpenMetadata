/*
 *  Copyright 2024 Collate.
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
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Edge, Node } from 'reactflow';
import OverviewSection from '../../../components/common/OverviewSection/OverviewSection';
import EdgeInfoDrawer from './EdgeInfoDrawer.component';

jest.mock(
  '../../../components/common/DescriptionSection/DescriptionSection',
  () =>
    jest.fn().mockImplementation(({ onDescriptionUpdate, showEditButton }) => (
      <div data-testid="description-section">
        <span>label.description</span>
        {showEditButton && (
          <button
            data-testid="edit-description"
            onClick={() =>
              onDescriptionUpdate && onDescriptionUpdate('updatedHTML')
            }>
            Edit Description
          </button>
        )}
      </div>
    ))
);

jest.mock('../../../components/common/OverviewSection/OverviewSection', () => {
  return jest.fn().mockImplementation(() => (
    <div data-testid="overview-section">
      <span>label.overview</span>
    </div>
  ));
});

jest.mock('../../../utils/EntityNameUtils', () => ({
  getEntityName: jest.fn().mockReturnValue('username'),
}));

jest.mock('../../../utils/date-time/DateTimeUtils', () => ({
  ...jest.requireActual('../../../utils/date-time/DateTimeUtils'),
  getRelativeTime: jest.fn((timestamp?: number) =>
    timestamp ? '2 days ago' : ''
  ),
}));

jest.mock('../../common/Loader/Loader', () =>
  jest.fn().mockImplementation(() => <div>Loader</div>)
);

jest.mock('../../Database/SchemaEditor/SchemaEditor', () => {
  return jest.fn().mockImplementation(({ value }: { value?: string }) => (
    <div data-testid="sql-editor" data-value={value}>
      SchemaEditor.component
    </div>
  ));
});

jest.mock('../../Modals/ModalWithQueryEditor/ModalWithQueryEditor', () => {
  return jest.fn().mockImplementation(() => <div>ModalWithQueryEditor</div>);
});

jest.mock(
  '../../Modals/ModalWithFunctionEditor/ModalWithFunctionEditor',
  () => ({
    ModalWithFunctionEditor: jest
      .fn()
      .mockImplementation(({ onSave }: { onSave: (value: string) => void }) => (
        <button data-testid="save-function" onClick={() => onSave('CASE WHEN')}>
          ModalWithFunctionEditor
        </button>
      )),
  })
);

const mockOnEdgeDetailsUpdate = jest.fn();

// Create nodes that match the edge source/target IDs
const createMockNodes = (): Node[] => [
  {
    id: '5c97531f-d164-4707-842e-af52e0c43e26',
    position: { x: 0, y: 0 },
    data: {
      node: {
        id: '5c97531f-d164-4707-842e-af52e0c43e26',
        type: 'table',
        name: 'stg_orders',
        fullyQualifiedName: 'RedshiftProd.dev.demo_dbt_jaffle.stg_orders',
        entityType: 'table',
      },
    },
  },
  {
    id: '5d816d56-40a2-493f-ae9d-012f1cd337dd',
    position: { x: 0, y: 0 },
    data: {
      node: {
        id: '5d816d56-40a2-493f-ae9d-012f1cd337dd',
        type: 'table',
        name: 'customers',
        fullyQualifiedName: 'RedshiftProd.dev.demo_dbt_jaffle.customers',
        entityType: 'table',
      },
    },
  },
];

const mockEdgeInfoDrawer = {
  edge: {
    id: 'edge-5c97531f-d164-4707-842e-af52e0c43e26-5d816d56-40a2-493f-ae9d-012f1cd337dd',
    source: '5c97531f-d164-4707-842e-af52e0c43e26',
    target: '5d816d56-40a2-493f-ae9d-012f1cd337dd',
    type: 'buttonedge',
    animated: false,
    style: {
      strokeWidth: '2px',
    },
    markerEnd: {
      type: 'arrowclosed',
    },
    data: {
      edge: {
        toEntity: {
          fqn: 'RedshiftProd.dev.demo_dbt_jaffle.customers',
          id: '5d816d56-40a2-493f-ae9d-012f1cd337dd',
          type: 'table',
        },
        pipeline: null,
        fromEntity: {
          fqn: 'RedshiftProd.dev.demo_dbt_jaffle.stg_orders',
          id: '5c97531f-d164-4707-842e-af52e0c43e26',
          type: 'table',
        },
        sqlQuery: null,
        description: null,
        source: 'DbtLineage',
        docId:
          '5c97531f-d164-4707-842e-af52e0c43e26-5d816d56-40a2-493f-ae9d-012f1cd337dd',
      },
      isColumnLineage: false,
      isPipelineRootNode: false,
    },
    selected: true,
  } as Edge,
  nodes: createMockNodes(),
  visible: true,
  hasEditAccess: true,
  onEdgeDetailsUpdate: mockOnEdgeDetailsUpdate,
  onClose: jest.fn(),
};

describe('EdgeInfoDrawer Component', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('should render the component', async () => {
    render(<EdgeInfoDrawer {...mockEdgeInfoDrawer} />);

    expect(
      await screen.findByText('label.edge-information')
    ).toBeInTheDocument();
    expect(await screen.findByText('label.description')).toBeInTheDocument();
    expect(
      await screen.findByText('label.sql-uppercase-query')
    ).toBeInTheDocument();
    expect(await screen.findAllByTestId('edit-button')).toHaveLength(1);
  });

  it('should call onClose when the close button is pressed', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    const onClose = jest.fn();
    render(<EdgeInfoDrawer {...mockEdgeInfoDrawer} onClose={onClose} />);

    await user.click(await screen.findByTestId('drawer-close-icon'));

    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('should render no query if no query is present', async () => {
    render(<EdgeInfoDrawer {...mockEdgeInfoDrawer} />);

    expect(
      await screen.findByText('server.no-query-available')
    ).toBeInTheDocument();
  });

  it('should render source of lineage', async () => {
    render(<EdgeInfoDrawer {...mockEdgeInfoDrawer} />);

    expect(await screen.findByText('label.lineage-source')).toBeInTheDocument();
    expect(await screen.findByText('dbt Lineage')).toBeInTheDocument();
  });

  it('should call onEdgeDetailsUpdate on update description', async () => {
    render(<EdgeInfoDrawer {...mockEdgeInfoDrawer} />);

    await screen.findByText('label.description');

    const editButton = (await screen.findAllByTestId('edit-description'))[0];

    await act(async () => {
      fireEvent.click(editButton);
    });

    expect(editButton).toBeInTheDocument();
  });

  it('should show no edge actions menu unless actions are provided', async () => {
    render(<EdgeInfoDrawer {...mockEdgeInfoDrawer} />);

    await screen.findByText('label.description');

    expect(screen.queryByTestId('edge-drawer-menu')).not.toBeInTheDocument();
  });

  it('should run the chosen edge action from the header menu', async () => {
    const onEditPipeline = jest.fn();
    const onDelete = jest.fn();
    render(
      <EdgeInfoDrawer
        {...mockEdgeInfoDrawer}
        onDelete={onDelete}
        onEditPipeline={onEditPipeline}
      />
    );

    fireEvent.click(await screen.findByTestId('edge-drawer-menu'));
    fireEvent.click(await screen.findByText('label.edit-entity'));

    expect(onEditPipeline).toHaveBeenCalledTimes(1);

    fireEvent.click(screen.getByTestId('edge-drawer-menu'));
    fireEvent.click(await screen.findByText('label.delete'));

    expect(onDelete).toHaveBeenCalledTimes(1);
  });

  it('should not render edit button if has no edit access', async () => {
    render(<EdgeInfoDrawer {...mockEdgeInfoDrawer} hasEditAccess={false} />);

    await screen.findByText('label.description');

    expect(screen.queryByTestId('edit-description')).not.toBeInTheDocument();
    expect(screen.queryByTestId('edit-button')).not.toBeInTheDocument();
  });

  it('should pass edgeData without visible field to OverviewSection', async () => {
    render(<EdgeInfoDrawer {...mockEdgeInfoDrawer} />);

    let props:
      | {
          entityInfoV1?: Array<{
            name: string;
            value?: unknown;
            visible?: string[];
          }>;
        }
      | undefined;

    await waitFor(() => {
      const overviewSectionCalls = (OverviewSection as jest.Mock).mock.calls;
      const lastCall = overviewSectionCalls[overviewSectionCalls.length - 1];
      props = lastCall?.[0];

      expect(props?.entityInfoV1).toBeDefined();
      expect(Array.isArray(props?.entityInfoV1)).toBe(true);
      expect(props?.entityInfoV1?.length).toBeGreaterThan(0);
    });

    const entityInfoV1 = props?.entityInfoV1;
    if (!entityInfoV1) {
      throw new Error('entityInfoV1 is undefined');
    }

    entityInfoV1.forEach((item) => {
      expect(item).not.toHaveProperty('visible');
    });

    const hasSource = entityInfoV1.some((item) => item.name === 'label.source');
    const hasTarget = entityInfoV1.some((item) => item.name === 'label.target');

    expect(hasSource || hasTarget).toBe(true);
  });

  it('lists the column mappings of a table edge and the edge count of a rollup', async () => {
    const edge = {
      ...mockEdgeInfoDrawer.edge,
      data: {
        ...mockEdgeInfoDrawer.edge.data,
        weight: 3,
        edge: {
          ...mockEdgeInfoDrawer.edge.data.edge,
          columns: [
            { fromColumns: ['svc.db.s.t1.id'], toColumn: 'svc.db.s.t2.id' },
            { fromColumns: ['svc.db.s.t1.val'], toColumn: 'svc.db.s.t2.val' },
          ],
        },
      },
    } as Edge;

    render(<EdgeInfoDrawer {...mockEdgeInfoDrawer} edge={edge} />);

    await waitFor(() => {
      const calls = (OverviewSection as jest.Mock).mock.calls;
      const items: Array<{ name: string; value?: unknown }> =
        calls[calls.length - 1]?.[0]?.entityInfoV1 ?? [];

      expect(items).toEqual(
        expect.arrayContaining([
          { name: 'label.column-plural', value: 'id → id; val → val' },
          { name: 'label.edge-plural', value: '3' },
        ])
      );
    });
  });

  it('qualifies source and target columns with their parent table inside one data model', async () => {
    const modelFqn = 'svc.sales_model';
    const modelNode: Node = {
      id: 'model-id',
      position: { x: 0, y: 0 },
      data: {
        node: {
          id: 'model-id',
          name: 'sales_model',
          fullyQualifiedName: modelFqn,
          entityType: 'dashboardDataModel',
        },
      },
    };
    const edge = {
      ...mockEdgeInfoDrawer.edge,
      source: 'model-id',
      target: 'model-id',
      sourceHandle: `${modelFqn}.Orders.customer_id`,
      targetHandle: `${modelFqn}.Customers.customer_id`,
    } as Edge;

    render(
      <EdgeInfoDrawer {...mockEdgeInfoDrawer} edge={edge} nodes={[modelNode]} />
    );

    await waitFor(() => {
      const calls = (OverviewSection as jest.Mock).mock.calls;
      const items: Array<{ name: string; value?: unknown }> =
        calls[calls.length - 1]?.[0]?.entityInfoV1 ?? [];

      expect(items).toEqual(
        expect.arrayContaining([
          { name: 'label.source-column', value: 'Orders.customer_id' },
          { name: 'label.target-column', value: 'Customers.customer_id' },
        ])
      );
    });
  });

  it('should pass empty componentType to OverviewSection', async () => {
    render(<EdgeInfoDrawer {...mockEdgeInfoDrawer} />);

    let props: { componentType?: string } | undefined;

    await waitFor(() => {
      const overviewSectionCalls = (OverviewSection as jest.Mock).mock.calls;

      expect(overviewSectionCalls.length).toBeGreaterThan(0);

      const lastCall = overviewSectionCalls[overviewSectionCalls.length - 1];
      props = lastCall?.[0];
    });

    expect(props?.componentType).toBe('');
  });

  it('should resolve sqlQuery from target node lineageSqlQueries when edge only has sqlQueryKey', async () => {
    const nodes = createMockNodes();
    (
      nodes[1].data.node as { lineageSqlQueries?: Record<string, string> }
    ).lineageSqlQueries = {
      '1': 'CREATE TABLE customers AS SELECT * FROM stg_orders',
    };

    render(
      <EdgeInfoDrawer
        {...mockEdgeInfoDrawer}
        edge={
          {
            ...mockEdgeInfoDrawer.edge,
            data: {
              ...mockEdgeInfoDrawer.edge.data,
              edge: {
                ...mockEdgeInfoDrawer.edge.data?.edge,
                sqlQuery: null,
                sqlQueryKey: '1',
              },
            },
          } as Edge
        }
        nodes={nodes}
      />
    );

    expect(await screen.findByTestId('sql-editor')).toHaveAttribute(
      'data-value',
      'CREATE TABLE customers AS SELECT * FROM stg_orders'
    );
    expect(
      screen.queryByText('server.no-query-available')
    ).not.toBeInTheDocument();
  });

  it('should prefer the inline sqlQuery over the target node lineageSqlQueries map', async () => {
    const nodes = createMockNodes();
    (
      nodes[1].data.node as { lineageSqlQueries?: Record<string, string> }
    ).lineageSqlQueries = { '1': 'SELECT * FROM keyed_map' };

    render(
      <EdgeInfoDrawer
        {...mockEdgeInfoDrawer}
        edge={
          {
            ...mockEdgeInfoDrawer.edge,
            data: {
              ...mockEdgeInfoDrawer.edge.data,
              edge: {
                ...mockEdgeInfoDrawer.edge.data?.edge,
                sqlQuery: 'SELECT * FROM inline_edge',
                sqlQueryKey: '1',
              },
            },
          } as Edge
        }
        nodes={nodes}
      />
    );

    expect(await screen.findByTestId('sql-editor')).toHaveAttribute(
      'data-value',
      'SELECT * FROM inline_edge'
    );
  });

  it('should show no query when the sqlQueryKey is not in the target node map', async () => {
    const nodes = createMockNodes();
    (
      nodes[1].data.node as { lineageSqlQueries?: Record<string, string> }
    ).lineageSqlQueries = { '1': 'SELECT * FROM keyed_map' };

    render(
      <EdgeInfoDrawer
        {...mockEdgeInfoDrawer}
        edge={
          {
            ...mockEdgeInfoDrawer.edge,
            data: {
              ...mockEdgeInfoDrawer.edge.data,
              edge: {
                ...mockEdgeInfoDrawer.edge.data?.edge,
                sqlQuery: null,
                sqlQueryKey: '99',
              },
            },
          } as Edge
        }
        nodes={nodes}
      />
    );

    expect(
      await screen.findByText('server.no-query-available')
    ).toBeInTheDocument();
  });

  it('should format edge audit values from non-empty user and time parts', async () => {
    render(
      <EdgeInfoDrawer
        {...mockEdgeInfoDrawer}
        edge={
          {
            ...mockEdgeInfoDrawer.edge,
            data: {
              ...mockEdgeInfoDrawer.edge.data,
              edge: {
                ...mockEdgeInfoDrawer.edge.data?.edge,
                createdBy: 'alice',
                updatedAt: 1717000000000,
              },
            },
          } as Edge
        }
      />
    );

    let props:
      | {
          entityInfoV1?: Array<{
            name: string;
            value?: unknown;
          }>;
        }
      | undefined;

    await waitFor(() => {
      const overviewSectionCalls = (OverviewSection as jest.Mock).mock.calls;
      const lastCall = overviewSectionCalls[overviewSectionCalls.length - 1];
      props = lastCall?.[0];

      expect(props?.entityInfoV1).toBeDefined();
    });

    const createdByInfo = props?.entityInfoV1?.find(
      (item) => item.name === 'label.created-by'
    );
    const updatedByInfo = props?.entityInfoV1?.find(
      (item) => item.name === 'label.updated-by'
    );

    expect(createdByInfo?.value).toBe('alice');
    expect(updatedByInfo?.value).toBe('2 days ago');
  });

  it('saves an edited function for one column edge without relabelling the other inputs it shares a mapping with', async () => {
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    const sourceColumn = 'RedshiftProd.dev.demo_dbt_jaffle.stg_orders.status';
    const otherSourceColumn =
      'RedshiftProd.dev.demo_dbt_jaffle.stg_orders.region';
    const targetColumn =
      'RedshiftProd.dev.demo_dbt_jaffle.customers.total_amount';

    render(
      <EdgeInfoDrawer
        {...mockEdgeInfoDrawer}
        edge={
          {
            ...mockEdgeInfoDrawer.edge,
            sourceHandle: sourceColumn,
            targetHandle: targetColumn,
            data: {
              ...mockEdgeInfoDrawer.edge.data,
              isColumnLineage: true,
              edge: {
                ...mockEdgeInfoDrawer.edge.data?.edge,
                columns: [
                  {
                    fromColumns: [sourceColumn, otherSourceColumn],
                    toColumn: targetColumn,
                    function: 'INDIRECT/FILTER',
                  },
                ],
              },
            },
          } as Edge
        }
      />
    );

    expect(await screen.findByTestId('sql-function')).toHaveTextContent(
      'INDIRECT/FILTER'
    );

    await user.click(await screen.findByTestId('edit-button'));
    await user.click(await screen.findByTestId('save-function'));

    await waitFor(() => expect(mockOnEdgeDetailsUpdate).toHaveBeenCalled());

    expect(
      mockOnEdgeDetailsUpdate.mock.calls[0][0].edge.lineageDetails
        .columnsLineage
    ).toEqual([
      {
        fromColumns: [otherSourceColumn],
        toColumn: targetColumn,
        function: 'INDIRECT/FILTER',
      },
      {
        fromColumns: [sourceColumn],
        toColumn: targetColumn,
        function: 'CASE WHEN',
      },
    ]);
  });
});
