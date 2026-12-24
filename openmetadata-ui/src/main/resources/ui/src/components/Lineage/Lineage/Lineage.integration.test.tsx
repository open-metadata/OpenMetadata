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
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { ReactNode, useEffect, useLayoutEffect, useState } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { Node, ReactFlowInstance } from 'reactflow';
import {
  ZOOM_TRANSITION_DURATION,
  ZOOM_VALUE,
} from '../../../constants/Lineage.constants';
import { EntityType } from '../../../enums/entity.enum';
import { LineageDirection } from '../../../generated/api/lineage/lineageDirection';
import { User } from '../../../generated/entity/teams/user';
import { usePersistentStorage } from '../../../hooks/currentUserStore/useCurrentUserStore';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useLineageStore } from '../../../hooks/useLineageStore';
import { LineageNodeType } from '../../../interface/lineage.interface';
import {
  getDataQualityLineage,
  getLineageDataByFQN,
  getLineageEdgeDetails,
} from '../../../rest/lineageAPI';
import { addLineage } from '../../../rest/miscAPI';
import { positionNodesUsingElk } from '../../../utils/Lineage/Layout/ElkLayoutUtils';
import tableClassBase from '../../../utils/TableClassBase';
import { SourceType } from '../../SearchedData/SearchedData.interface';
import { Lineage } from './Lineage';
import { useLineageHandlers } from './LineageHandlersContext';

// ELK is a third-party layout engine; position is not what these tests check.
jest.mock('../../../utils/Lineage/Layout/ElkLayoutUtils', () => ({
  positionNodesUsingElk: jest.fn(async (nodes, edges) => ({ nodes, edges })),
}));

jest.mock('../../../rest/miscAPI', () => ({
  ...jest.requireActual('../../../rest/miscAPI'),
  addLineage: jest.fn().mockResolvedValue({}),
  deleteLineageEdge: jest.fn().mockResolvedValue({}),
}));

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

jest.mock('../../../rest/lineageAPI', () => ({
  getDataQualityLineage: jest.fn(),
  getLineageDataByFQN: jest.fn(),
  getLineageEdgeDetails: jest.fn(),
  getPlatformLineage: jest.fn(),
  updateLineageEdge: jest.fn(),
  exportLineageAsync: jest.fn(),
}));

const mockLocation = { search: '', pathname: '/lineage' };
jest.mock('../../../hooks/useCustomLocation/useCustomLocation', () =>
  jest.fn().mockImplementation(() => ({ ...mockLocation }))
);

jest.mock('../../Entity/EntityInfoDrawer/EdgeInfoDrawer.component', () => ({
  __esModule: true,
  default: () => <div data-testid="edge-info-drawer" />,
}));

jest.mock(
  '../../Explore/EntitySummaryPanel/EntitySummaryPanel.component',
  () => ({
    __esModule: true,
    default: () => <div data-testid="entity-summary-panel" />,
  })
);

jest.mock(
  '../../Entity/EntityLineage/AppPipelineModel/AddPipeLineModal',
  () => ({
    __esModule: true,
    default: () => <div data-testid="add-pipeline-modal" />,
  })
);

jest.mock('@openmetadata/ui-core-components', () => {
  type ChildrenProps = { children?: ReactNode };

  const DialogComponent = ({
    children,
    'data-testid': dataTestId,
  }: ChildrenProps & { 'data-testid'?: string }) => (
    <div data-testid={dataTestId} role="dialog">
      {children}
    </div>
  );
  DialogComponent.Header = ({ title }: { title?: ReactNode }) => (
    <div>{title}</div>
  );
  DialogComponent.Content = ({ children }: ChildrenProps) => (
    <div>{children}</div>
  );
  DialogComponent.Footer = ({ children }: ChildrenProps) => (
    <div>{children}</div>
  );

  return {
    Button: ({
      children,
      'data-testid': dataTestId,
    }: ChildrenProps & { 'data-testid'?: string }) => (
      <button data-testid={dataTestId} type="button">
        {children}
      </button>
    ),
    Dialog: DialogComponent,
    Modal: ({ children }: ChildrenProps) => <>{children}</>,
    ModalOverlay: ({
      isOpen,
      children,
    }: ChildrenProps & { isOpen?: boolean }) =>
      isOpen ? <>{children}</> : null,
    SlideoutMenu: ({ children }: ChildrenProps) => <>{children}</>,
  };
});

const entityFixture = {
  id: 'e1',
  name: 't1',
  fullyQualifiedName: 'svc.db.s.t1',
} as SourceType;

const LoadChildNodesConsumer = ({ node }: { node: LineageNodeType }) => {
  const { loadChildNodesHandler } = useLineageHandlers();

  return (
    <button
      data-testid="load-child-nodes"
      onClick={() =>
        loadChildNodesHandler(node, LineageDirection.Downstream, 1)
      }>
      Load Child Nodes
    </button>
  );
};

const nodeClickFixture: Node = {
  id: 'table1',
  type: 'default',
  position: { x: 0, y: 0 },
  data: {
    node: {
      id: 'table1',
      name: 'table1',
      fullyQualifiedName: 'table1',
      type: 'table',
    },
    isRootNode: false,
    fullyQualifiedName: 'table1',
  },
};

const NodeClickConsumer = () => {
  const { onNodeClick } = useLineageHandlers();

  return (
    <button
      data-testid="node-click"
      onClick={() => onNodeClick(nodeClickFixture)}>
      Click Node
    </button>
  );
};

const UpdateEntityDataConsumer = () => {
  const { updateEntityData } = useLineageHandlers();

  return (
    <button
      data-testid="update-entity"
      onClick={() =>
        updateEntityData(EntityType.TABLE, {
          id: 'e2',
          name: 't2',
          fullyQualifiedName: 'svc.db.s.t2',
        } as SourceType)
      }>
      Update Entity
    </button>
  );
};

// The canvas and the impact-analysis table sync their entity from an effect.
const EffectEntityDataConsumer = () => {
  const { updateEntityData } = useLineageHandlers();
  const [fqn, setFqn] = useState<string>();

  useLayoutEffect(() => {
    if (fqn) {
      updateEntityData(EntityType.TABLE, {
        id: 'e3',
        name: 't3',
        fullyQualifiedName: fqn,
      } as SourceType);
    }
  }, [fqn]);

  return (
    <button data-testid="sync-entity" onClick={() => setFqn('svc.db.s.t3')}>
      Sync Entity
    </button>
  );
};

const mockReactFlowInstance = {
  viewportInitialized: true,
  setCenter: jest.fn(),
  fitView: jest.fn(),
  getZoom: jest.fn(() => 1),
} as unknown as ReactFlowInstance;

const ReactFlowInitConsumer = () => {
  const { onInitReactFlow } = useLineageHandlers();

  useEffect(() => {
    onInitReactFlow(mockReactFlowInstance);
  }, [onInitReactFlow]);

  return null;
};

let latestOnConnect: ReturnType<typeof useLineageHandlers>['onConnect'] =
  jest.fn();

const ConnectConsumer = () => {
  latestOnConnect = useLineageHandlers().onConnect;

  return null;
};

// tableA -> tableB through one temp table.
const TEMP_LINEAGE_RESPONSE = {
  nodes: {
    a: {
      entity: {
        id: 'id-a',
        type: 'table',
        entityType: 'table',
        name: 'tableA',
        fullyQualifiedName: 'svc.db.s.t1',
        columns: [],
      },
      paging: {},
    },
    b: {
      entity: {
        id: 'id-b',
        type: 'table',
        entityType: 'table',
        name: 'tableB',
        fullyQualifiedName: 'svc.db.s.tableB',
        columns: [],
      },
      paging: {},
    },
  },
  downstreamEdges: {
    ab: {
      fromEntity: {
        id: 'id-a',
        type: 'table',
        fullyQualifiedName: 'svc.db.s.t1',
      },
      toEntity: {
        id: 'id-b',
        type: 'table',
        fullyQualifiedName: 'svc.db.s.tableB',
      },
      tempLineageTables: [
        { fromEntity: 'svc.db.s.t1', toEntity: 'tmp_staging' },
        { fromEntity: 'tmp_staging', toEntity: 'svc.db.s.tableB' },
      ],
    },
  },
  upstreamEdges: {},
};

const seenHandlers: ReturnType<typeof useLineageHandlers>[] = [];

const HandlersIdentityConsumer = () => {
  seenHandlers.push(useLineageHandlers());

  return null;
};

describe('Lineage integration', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockLocation.search = '';
    useLineageStore.getState().reset();
  });

  afterEach(() => {
    usePersistentStorage.getState().clearUserPreference('admin');
  });

  it('fetches lineage data with the correct parameters on mount', async () => {
    (getLineageDataByFQN as jest.Mock).mockResolvedValue({
      nodes: {},
      downstreamEdges: {},
      upstreamEdges: {},
    });

    render(
      <MemoryRouter>
        <Lineage
          entity={entityFixture}
          entityFqn="svc.db.s.t1"
          entityType={EntityType.TABLE}
          isPlatformLineage={false}
        />
      </MemoryRouter>
    );

    await waitFor(() => {
      expect(getLineageDataByFQN).toHaveBeenCalledWith(
        expect.objectContaining({
          entityType: EntityType.TABLE,
          fqn: 'svc.db.s.t1',
          config: expect.objectContaining({
            downstreamDepth: 3,
            upstreamDepth: 3,
          }),
        })
      );
    });

    await waitFor(() => {
      expect(useLineageStore.getState().loading).toBe(false);
    });

    expect(getDataQualityLineage).not.toHaveBeenCalled();
  });

  it('loadChildNodesHandler fetches and merges the expanded subtree into the lineage', async () => {
    const nodeData = {
      name: 'table3',
      type: 'table',
      entityType: 'table',
      fullyQualifiedName: 'table3',
      id: 'table3',
      columns: [],
      downstreamExpandPerformed: false,
    } as unknown as LineageNodeType;

    const mockLineageResponse = {
      nodes: {
        table3: { entity: nodeData },
        table4: {
          entity: {
            id: 'table4',
            name: 'table4',
            entityType: 'table',
            fullyQualifiedName: 'table4',
            columns: [],
          },
        },
      },
      downstreamEdges: {
        'table3-table4': {
          fromEntity: { id: 'table3', type: 'table' },
          toEntity: { id: 'table4', type: 'table' },
        },
      },
      upstreamEdges: {},
    };

    (getLineageDataByFQN as jest.Mock).mockResolvedValue(mockLineageResponse);

    render(
      <MemoryRouter>
        <Lineage entityFqn="" isPlatformLineage={false}>
          <LoadChildNodesConsumer node={nodeData} />
        </Lineage>
      </MemoryRouter>
    );

    fireEvent.click(screen.getByTestId('load-child-nodes'));

    await waitFor(() => {
      expect(getLineageDataByFQN).toHaveBeenCalledWith(
        expect.objectContaining({
          fqn: 'table3',
          entityType: 'table',
          direction: LineageDirection.Downstream,
        })
      );
    });

    await waitFor(() => {
      expect(
        useLineageStore
          .getState()
          .entityLineage.nodes?.some((n) => n.fullyQualifiedName === 'table4')
      ).toBe(true);
    });
  });

  it('onNodeClick opens the drawer, selects the node and traces its connections', () => {
    render(
      <MemoryRouter>
        <Lineage entityFqn="" isPlatformLineage={false}>
          <NodeClickConsumer />
        </Lineage>
      </MemoryRouter>
    );

    fireEvent.click(screen.getByTestId('node-click'));

    const state = useLineageStore.getState();

    expect(state.isDrawerOpen).toBe(true);
    expect(state.activeNode?.id).toBe('table1');
    expect(state.selectedNode).toEqual(nodeClickFixture.data.node);
    expect(state.tracedNodes.has('table1')).toBe(true);
  });

  it('traces upstream and downstream reachable nodes and excludes disconnected nodes', async () => {
    const makeEntity = (id: string, name: string) => ({
      entity: {
        id,
        type: 'table',
        entityType: 'table',
        name,
        fullyQualifiedName: `svc.db.s.${name}`,
        columns: [],
      },
      paging: {},
    });
    (getLineageDataByFQN as jest.Mock).mockResolvedValueOnce({
      nodes: {
        z: makeEntity('node-z', 'z'),
        a: makeEntity('node-a', 'a'),
        b: makeEntity('node-b', 'b'),
        c: makeEntity('node-c', 'c'),
        e: makeEntity('node-e', 'e'),
        d: makeEntity('node-d', 'd'),
      },
      upstreamEdges: {
        za: {
          fromEntity: {
            id: 'node-z',
            type: 'table',
            fullyQualifiedName: 'svc.db.s.z',
          },
          toEntity: {
            id: 'node-a',
            type: 'table',
            fullyQualifiedName: 'svc.db.s.a',
          },
        },
        ab: {
          fromEntity: {
            id: 'node-a',
            type: 'table',
            fullyQualifiedName: 'svc.db.s.a',
          },
          toEntity: {
            id: 'node-b',
            type: 'table',
            fullyQualifiedName: 'svc.db.s.b',
          },
        },
      },
      downstreamEdges: {
        bc: {
          fromEntity: {
            id: 'node-b',
            type: 'table',
            fullyQualifiedName: 'svc.db.s.b',
          },
          toEntity: {
            id: 'node-c',
            type: 'table',
            fullyQualifiedName: 'svc.db.s.c',
          },
        },
        ce: {
          fromEntity: {
            id: 'node-c',
            type: 'table',
            fullyQualifiedName: 'svc.db.s.c',
          },
          toEntity: {
            id: 'node-e',
            type: 'table',
            fullyQualifiedName: 'svc.db.s.e',
          },
        },
      },
    });

    const MiddleNodeClickConsumer = () => {
      const { onNodeClick } = useLineageHandlers();

      return (
        <button
          data-testid="click-middle-node"
          onClick={() => {
            const nodeB = useLineageStore
              .getState()
              .nodes.find((n) => n.id === 'node-b');
            if (nodeB) {
              onNodeClick(nodeB);
            }
          }}>
          Click B
        </button>
      );
    };

    render(
      <MemoryRouter>
        <Lineage
          entity={{
            ...entityFixture,
            id: 'node-b',
            name: 'b',
            fullyQualifiedName: 'svc.db.s.b',
          }}
          entityFqn="svc.db.s.b"
          entityType={EntityType.TABLE}
          isPlatformLineage={false}>
          <ReactFlowInitConsumer />
          <MiddleNodeClickConsumer />
        </Lineage>
      </MemoryRouter>
    );

    await waitFor(() => {
      expect(useLineageStore.getState().nodes).toHaveLength(6);
      expect(useLineageStore.getState().edges).toHaveLength(4);
    });

    fireEvent.click(screen.getByTestId('click-middle-node'));

    expect(useLineageStore.getState().tracedNodes).toEqual(
      new Set(['node-z', 'node-a', 'node-b', 'node-c', 'node-e'])
    );
  });

  it('keeps the handlers context value stable when the nodes change', () => {
    seenHandlers.length = 0;
    render(
      <MemoryRouter>
        <Lineage entityFqn="" isPlatformLineage={false}>
          <HandlersIdentityConsumer />
        </Lineage>
      </MemoryRouter>
    );
    const initial = seenHandlers[seenHandlers.length - 1];

    // A node drag replaces `nodes` on every frame; several handlers read them.
    act(() => {
      useLineageStore.getState().setNodes([nodeClickFixture]);
    });
    act(() => {
      useLineageStore
        .getState()
        .setNodes([{ ...nodeClickFixture, position: { x: 10, y: 20 } }]);
    });

    expect(seenHandlers[seenHandlers.length - 1]).toBe(initial);
  });

  it('fits the whole graph into view after the initial draw', async () => {
    (getLineageDataByFQN as jest.Mock).mockResolvedValue(TEMP_LINEAGE_RESPONSE);

    render(
      <MemoryRouter>
        <Lineage
          entity={entityFixture}
          entityFqn="svc.db.s.t1"
          entityType={EntityType.TABLE}
          isPlatformLineage={false}>
          <ReactFlowInitConsumer />
        </Lineage>
      </MemoryRouter>
    );

    await waitFor(() =>
      expect(mockReactFlowInstance.fitView).toHaveBeenCalledWith({
        padding: 0.2,
        maxZoom: ZOOM_VALUE,
        duration: ZOOM_TRANSITION_DURATION,
      })
    );

    expect(mockReactFlowInstance.setCenter).not.toHaveBeenCalled();
  });

  it('hides and shows temp tables from the user preference without refetching', async () => {
    useApplicationStore.setState({
      currentUser: { id: 'u-admin', name: 'admin' } as User,
    });
    (getLineageDataByFQN as jest.Mock).mockResolvedValue(TEMP_LINEAGE_RESPONSE);
    const drawnNodeIds = () =>
      useLineageStore.getState().nodes.map((node) => node.id);

    render(
      <MemoryRouter>
        <Lineage
          entity={entityFixture}
          entityFqn="svc.db.s.t1"
          entityType={EntityType.TABLE}
          isPlatformLineage={false}>
          <ReactFlowInitConsumer />
        </Lineage>
      </MemoryRouter>
    );

    await waitFor(() => expect(drawnNodeIds()).toContain('temp_tmp_staging'));

    act(() => {
      usePersistentStorage
        .getState()
        .setUserPreference('admin', { showLineageTempTables: false });
    });

    await waitFor(() =>
      expect(drawnNodeIds()).not.toContain('temp_tmp_staging')
    );

    expect(drawnNodeIds()).toEqual(expect.arrayContaining(['id-a', 'id-b']));

    act(() => {
      usePersistentStorage
        .getState()
        .setUserPreference('admin', { showLineageTempTables: true });
    });

    await waitFor(() => expect(drawnNodeIds()).toContain('temp_tmp_staging'));

    expect(getLineageDataByFQN).toHaveBeenCalledTimes(1);
  });

  it('keeps a node removed with temp tables hidden gone once they are shown', async () => {
    useApplicationStore.setState({
      currentUser: { id: 'u-admin', name: 'admin' } as User,
    });
    usePersistentStorage
      .getState()
      .setUserPreference('admin', { showLineageTempTables: false });
    (getLineageDataByFQN as jest.Mock).mockResolvedValue(TEMP_LINEAGE_RESPONSE);
    const drawnNodeIds = () =>
      useLineageStore.getState().nodes.map((node) => node.id);
    let removeNode: ReturnType<typeof useLineageHandlers>['removeNodeHandler'] =
      jest.fn();
    const RemoveNodeConsumer = () => {
      removeNode = useLineageHandlers().removeNodeHandler;

      return null;
    };

    render(
      <MemoryRouter>
        <Lineage
          entity={entityFixture}
          entityFqn="svc.db.s.t1"
          entityType={EntityType.TABLE}
          isPlatformLineage={false}>
          <ReactFlowInitConsumer />
          <RemoveNodeConsumer />
        </Lineage>
      </MemoryRouter>
    );

    await waitFor(() => expect(drawnNodeIds()).toContain('id-b'));

    expect(drawnNodeIds()).not.toContain('temp_tmp_staging');

    const nodeB = useLineageStore
      .getState()
      .nodes.find((node) => node.id === 'id-b') as Node;
    await act(async () => {
      await removeNode(nodeB);
    });
    await waitFor(() => expect(drawnNodeIds()).not.toContain('id-b'));

    // The temp table and hops behind the removed edge go with it, so showing
    // temp tables cannot bring the removed path back.
    const { entityLineage } = useLineageStore.getState();

    expect(entityLineage.nodes?.some((node) => node.isTempTable)).toBe(false);
    expect(entityLineage.edges?.some((edge) => edge.tempHopOf)).toBe(false);

    // Assert on the layout the switch triggers: the drawing before it already
    // lacks the temp table and tableB, so it would pass either way.
    const layoutCalls = (positionNodesUsingElk as jest.Mock).mock.calls.length;
    act(() => {
      usePersistentStorage
        .getState()
        .setUserPreference('admin', { showLineageTempTables: true });
    });
    await waitFor(() =>
      expect(
        (positionNodesUsingElk as jest.Mock).mock.calls.length
      ).toBeGreaterThan(layoutCalls)
    );
    const laidOutIds = (
      (positionNodesUsingElk as jest.Mock).mock.calls.at(-1)?.[0] as Node[]
    ).map((node) => node.id);

    expect(laidOutIds).toContain('id-a');
    expect(laidOutIds).not.toContain('temp_tmp_staging');
    expect(laidOutIds).not.toContain('id-b');
  });

  it('does not draw the stored edge beside its temp tables after a new connection', async () => {
    useApplicationStore.setState({
      currentUser: { id: 'u-admin', name: 'admin' } as User,
    });
    (getLineageDataByFQN as jest.Mock).mockResolvedValue(TEMP_LINEAGE_RESPONSE);
    const drawsDirectEdge = () =>
      useLineageStore
        .getState()
        .edges.some((edge) => edge.source === 'id-a' && edge.target === 'id-b');

    render(
      <MemoryRouter>
        <Lineage
          entity={entityFixture}
          entityFqn="svc.db.s.t1"
          entityType={EntityType.TABLE}
          isPlatformLineage={false}>
          <ReactFlowInitConsumer />
          <ConnectConsumer />
        </Lineage>
      </MemoryRouter>
    );

    await waitFor(() =>
      expect(useLineageStore.getState().nodes.map((node) => node.id)).toContain(
        'temp_tmp_staging'
      )
    );

    expect(drawsDirectEdge()).toBe(false);

    await act(async () => {
      latestOnConnect({
        source: 'id-b',
        target: 'id-a',
        sourceHandle: 'id-b',
        targetHandle: 'id-a',
      });
    });
    await waitFor(() =>
      expect(
        useLineageStore
          .getState()
          .edges.some(
            (edge) => edge.source === 'id-b' && edge.target === 'id-a'
          )
      ).toBe(true)
    );

    expect(drawsDirectEdge()).toBe(false);
  });

  it('keeps the temp tables of a direct edge given a column while they are hidden', async () => {
    useApplicationStore.setState({
      currentUser: { id: 'u-admin', name: 'admin' } as User,
    });
    usePersistentStorage
      .getState()
      .setUserPreference('admin', { showLineageTempTables: false });
    (getLineageDataByFQN as jest.Mock).mockResolvedValue(TEMP_LINEAGE_RESPONSE);

    render(
      <MemoryRouter>
        <Lineage
          entity={entityFixture}
          entityFqn="svc.db.s.t1"
          entityType={EntityType.TABLE}
          isPlatformLineage={false}>
          <ReactFlowInitConsumer />
          <ConnectConsumer />
        </Lineage>
      </MemoryRouter>
    );

    await waitFor(() =>
      expect(useLineageStore.getState().nodes.map((node) => node.id)).toContain(
        'id-b'
      )
    );

    await act(async () => {
      latestOnConnect({
        source: 'id-a',
        target: 'id-b',
        sourceHandle: 'svc.db.s.t1.c1',
        targetHandle: 'svc.db.s.tableB.c1',
      });
    });

    // The server replaces an edge's details on save; leaving the temp tables
    // out would delete them.
    expect(addLineage).toHaveBeenCalledWith(
      expect.objectContaining({
        edge: expect.objectContaining({
          lineageDetails: expect.objectContaining({
            tempLineageTables:
              TEMP_LINEAGE_RESPONSE.downstreamEdges.ab.tempLineageTables,
          }),
        }),
      })
    );
  });

  it('changes only the columns of an edge given a new column mapping', async () => {
    const { nodes, downstreamEdges } = TEMP_LINEAGE_RESPONSE;
    (getLineageDataByFQN as jest.Mock).mockResolvedValue({
      ...TEMP_LINEAGE_RESPONSE,
      nodes: {
        ...nodes,
        b: {
          ...nodes.b,
          entity: { ...nodes.b.entity, lineageSqlQueries: { '1': 'SELECT 1' } },
        },
      },
      downstreamEdges: {
        ab: {
          ...downstreamEdges.ab,
          columns: [],
          description: 'Loaded nightly',
          source: 'QueryLineage',
          sqlQueryKey: '1',
        },
      },
    });

    render(
      <MemoryRouter>
        <Lineage
          entity={entityFixture}
          entityFqn="svc.db.s.t1"
          entityType={EntityType.TABLE}
          isPlatformLineage={false}>
          <ReactFlowInitConsumer />
          <ConnectConsumer />
        </Lineage>
      </MemoryRouter>
    );

    await waitFor(() =>
      expect(useLineageStore.getState().nodes.map((node) => node.id)).toContain(
        'id-b'
      )
    );

    await act(async () => {
      latestOnConnect({
        source: 'id-a',
        target: 'id-b',
        sourceHandle: 'svc.db.s.t1.c1',
        targetHandle: 'svc.db.s.tableB.c1',
      });
    });

    expect(addLineage).toHaveBeenCalledWith(
      expect.objectContaining({
        edge: expect.objectContaining({
          lineageDetails: expect.objectContaining({
            columnsLineage: [
              {
                fromColumns: ['svc.db.s.t1.c1'],
                toColumn: 'svc.db.s.tableB.c1',
              },
            ],
            description: 'Loaded nightly',
            source: 'QueryLineage',
            sqlQuery: 'SELECT 1',
          }),
        }),
      })
    );
  });

  it('keeps the SQL of an edge whose search document was too large to hold it', async () => {
    (getLineageDataByFQN as jest.Mock).mockResolvedValue(TEMP_LINEAGE_RESPONSE);
    (getLineageEdgeDetails as jest.Mock).mockResolvedValue({
      sqlQuery: 'SELECT 1',
    });

    render(
      <MemoryRouter>
        <Lineage
          entity={entityFixture}
          entityFqn="svc.db.s.t1"
          entityType={EntityType.TABLE}
          isPlatformLineage={false}>
          <ReactFlowInitConsumer />
          <ConnectConsumer />
        </Lineage>
      </MemoryRouter>
    );

    await waitFor(() =>
      expect(useLineageStore.getState().nodes.map((node) => node.id)).toContain(
        'id-b'
      )
    );

    await act(async () => {
      latestOnConnect({
        source: 'id-a',
        target: 'id-b',
        sourceHandle: 'svc.db.s.t1.c1',
        targetHandle: 'svc.db.s.tableB.c1',
      });
    });

    expect(getLineageEdgeDetails).toHaveBeenCalledWith('id-a', 'id-b');
    expect(addLineage).toHaveBeenCalledWith(
      expect.objectContaining({
        edge: expect.objectContaining({
          lineageDetails: expect.objectContaining({ sqlQuery: 'SELECT 1' }),
        }),
      })
    );
  });

  it('updateEntityData imperatively syncs the entity context to the store', async () => {
    (getLineageDataByFQN as jest.Mock).mockResolvedValue({
      nodes: {},
      downstreamEdges: {},
      upstreamEdges: {},
    });

    render(
      <MemoryRouter>
        <Lineage entityFqn="" isPlatformLineage={false}>
          <UpdateEntityDataConsumer />
        </Lineage>
      </MemoryRouter>
    );

    fireEvent.click(screen.getByTestId('update-entity'));

    const state = useLineageStore.getState();

    expect(state.entityFqn).toBe('svc.db.s.t2');
    expect(state.entityType).toBe(EntityType.TABLE);

    // updateEntityData also flips entityType away from `undefined`, which
    // re-arms the mount-fetch effect — let that settle so it isn't left
    // dangling across tests.
    await waitFor(() => {
      expect(useLineageStore.getState().loading).toBe(false);
    });
  });

  it('updateEntityData can be called from an effect without flushSync warnings', async () => {
    (getLineageDataByFQN as jest.Mock).mockResolvedValue({
      nodes: {},
      downstreamEdges: {},
      upstreamEdges: {},
    });
    render(
      <MemoryRouter>
        <Lineage entityFqn="" isPlatformLineage={false}>
          <EffectEntityDataConsumer />
        </Lineage>
      </MemoryRouter>
    );
    const consoleError = jest.spyOn(console, 'error');

    fireEvent.click(screen.getByTestId('sync-entity'));

    expect(useLineageStore.getState().entityFqn).toBe('svc.db.s.t3');
    expect(consoleError.mock.calls.flat().map(String).join('\n')).not.toContain(
      'flushSync was called from inside a lifecycle'
    );

    await waitFor(() => {
      expect(useLineageStore.getState().loading).toBe(false);
    });
    consoleError.mockRestore();
  });

  it('fetches lineage when switching from impact-analysis mode to lineage mode', async () => {
    mockLocation.search = '?mode=impact_analysis';
    (getLineageDataByFQN as jest.Mock).mockResolvedValue({
      nodes: {},
      downstreamEdges: {},
      upstreamEdges: {},
    });

    const { rerender } = render(
      <MemoryRouter>
        <Lineage
          entity={entityFixture}
          entityFqn="svc.db.s.t1"
          entityType={EntityType.TABLE}
          isPlatformLineage={false}
        />
      </MemoryRouter>
    );

    expect(getLineageDataByFQN).not.toHaveBeenCalled();

    mockLocation.search = '?mode=lineage';
    rerender(
      <MemoryRouter>
        <Lineage
          entity={entityFixture}
          entityFqn="svc.db.s.t1"
          entityType={EntityType.TABLE}
          isPlatformLineage={false}
        />
      </MemoryRouter>
    );

    await waitFor(() => {
      expect(getLineageDataByFQN).toHaveBeenCalledWith(
        expect.objectContaining({
          entityType: EntityType.TABLE,
          fqn: 'svc.db.s.t1',
        })
      );
    });

    await waitFor(() => {
      expect(useLineageStore.getState().loading).toBe(false);
    });
  });

  it('reuses already-fetched lineage when switching modes back and forth', async () => {
    mockLocation.search = '?mode=lineage';
    (getLineageDataByFQN as jest.Mock).mockResolvedValue({
      nodes: {},
      downstreamEdges: {},
      upstreamEdges: {},
    });

    const renderLineage = () => (
      <MemoryRouter>
        <Lineage
          entity={entityFixture}
          entityFqn="svc.db.s.t1"
          entityType={EntityType.TABLE}
          isPlatformLineage={false}
        />
      </MemoryRouter>
    );

    const { rerender } = render(renderLineage());

    await waitFor(() => {
      expect(getLineageDataByFQN).toHaveBeenCalledTimes(1);
    });

    await waitFor(() => {
      expect(useLineageStore.getState().loading).toBe(false);
    });

    mockLocation.search = '?mode=impact_analysis';
    rerender(renderLineage());

    mockLocation.search = '?mode=lineage';
    rerender(renderLineage());

    await waitFor(() => {
      expect(getLineageDataByFQN).toHaveBeenCalledTimes(1);
    });
  });

  const renderMounted = () =>
    render(
      <MemoryRouter>
        <Lineage
          entity={entityFixture}
          entityFqn="svc.db.s.t1"
          entityType={EntityType.TABLE}
          isPlatformLineage={false}
        />
      </MemoryRouter>
    );

  const emptyLineageResponse = {
    nodes: {},
    downstreamEdges: {},
    upstreamEdges: {},
  };

  it('fetches the lineage once when the same config is re-applied mid-request', async () => {
    let resolveFetch: (value: typeof emptyLineageResponse) => void = jest.fn();
    (getLineageDataByFQN as jest.Mock).mockReturnValue(
      new Promise((resolve) => {
        resolveFetch = resolve;
      })
    );

    renderMounted();

    await waitFor(() => expect(getLineageDataByFQN).toHaveBeenCalledTimes(1));

    // Lineage settings load after mount and re-apply an equal config object,
    // which re-runs the fetch effect for the same graph.
    act(() => {
      useLineageStore
        .getState()
        .setLineageConfig({ ...useLineageStore.getState().lineageConfig });
    });
    await act(async () => {
      resolveFetch(emptyLineageResponse);
    });
    await waitFor(() => expect(useLineageStore.getState().init).toBe(true));

    // A duplicate response landing after the user switched layers would
    // redraw with the layers captured at its call and drop the column rows.
    expect(getLineageDataByFQN).toHaveBeenCalledTimes(1);
  });

  it('seeds the store time filter from the URL and fetches with it', async () => {
    mockLocation.search = '?lineageStartTime=100&lineageEndTime=200';
    (getLineageDataByFQN as jest.Mock).mockResolvedValue(emptyLineageResponse);

    renderMounted();

    expect(useLineageStore.getState().timeFilter).toEqual({
      startTime: 100,
      endTime: 200,
    });

    await waitFor(() => {
      expect(getLineageDataByFQN).toHaveBeenCalledWith(
        expect.objectContaining({ startTime: 100, endTime: 200 })
      );
    });
  });

  it('refetches with the new range when the store time filter changes', async () => {
    (getLineageDataByFQN as jest.Mock).mockResolvedValue(emptyLineageResponse);

    renderMounted();

    await waitFor(() => expect(getLineageDataByFQN).toHaveBeenCalledTimes(1));

    act(() => {
      useLineageStore.getState().setTimeFilter({ startTime: 5, endTime: 9 });
    });

    await waitFor(() => {
      expect(getLineageDataByFQN).toHaveBeenLastCalledWith(
        expect.objectContaining({ startTime: 5, endTime: 9 })
      );
    });
  });

  it('refetches with the quick filter query when the store quick filters change', async () => {
    (getLineageDataByFQN as jest.Mock).mockResolvedValue(emptyLineageResponse);

    renderMounted();

    await waitFor(() => expect(getLineageDataByFQN).toHaveBeenCalledTimes(1));

    act(() => {
      useLineageStore.getState().setSelectedQuickFilters([
        {
          key: 'owners.displayName.keyword',
          label: 'Owner',
          value: [{ key: 'alice', label: 'alice' }],
        },
      ]);
    });

    await waitFor(() => {
      const lastCall = (getLineageDataByFQN as jest.Mock).mock.calls.at(-1)[0];

      expect(lastCall.queryFilter).toContain('alice');
    });
  });

  it('does not request the same lineage again while the first request is in flight', async () => {
    const pending: Array<(response: unknown) => void> = [];
    (getLineageDataByFQN as jest.Mock).mockImplementation(
      () =>
        new Promise((resolve) => {
          pending.push(resolve);
        })
    );

    renderMounted();

    await waitFor(() => expect(getLineageDataByFQN).toHaveBeenCalledTimes(1));

    act(() => {
      const { lineageConfig, setLineageConfig } = useLineageStore.getState();
      setLineageConfig({ ...lineageConfig });
    });

    await act(async () => {
      pending[0](emptyLineageResponse);
    });

    await waitFor(() => {
      expect(useLineageStore.getState().loading).toBe(false);
    });

    expect(getLineageDataByFQN).toHaveBeenCalledTimes(1);
  });

  it('keeps the latest requested lineage when an earlier response arrives last', async () => {
    const pending: Array<(response: unknown) => void> = [];
    (getLineageDataByFQN as jest.Mock).mockImplementation(
      () =>
        new Promise((resolve) => {
          pending.push(resolve);
        })
    );
    const tableNode = (fqn: string, nodeDepth: number) => ({
      entity: {
        id: fqn,
        name: fqn,
        fullyQualifiedName: fqn,
        type: EntityType.TABLE,
        entityType: EntityType.TABLE,
        columns: [],
      },
      nodeDepth,
    });
    const responseWith = (downstreamFqn: string) => ({
      nodes: {
        'svc.db.s.t1': tableNode('svc.db.s.t1', 0),
        [downstreamFqn]: tableNode(downstreamFqn, 1),
      },
      downstreamEdges: {
        [downstreamFqn]: {
          fromEntity: {
            id: 'svc.db.s.t1',
            type: EntityType.TABLE,
            fullyQualifiedName: 'svc.db.s.t1',
          },
          toEntity: {
            id: downstreamFqn,
            type: EntityType.TABLE,
            fullyQualifiedName: downstreamFqn,
          },
        },
      },
      upstreamEdges: {},
    });

    renderMounted();

    await waitFor(() => expect(getLineageDataByFQN).toHaveBeenCalledTimes(1));

    act(() => {
      const { lineageConfig, setLineageConfig } = useLineageStore.getState();
      setLineageConfig({ ...lineageConfig, upstreamDepth: 1 });
    });

    await waitFor(() => expect(getLineageDataByFQN).toHaveBeenCalledTimes(2));

    const shownFqns = () =>
      useLineageStore
        .getState()
        .entityLineage.nodes?.map((node) => node.fullyQualifiedName);

    await act(async () => {
      pending[1](responseWith('latest.table'));
    });

    await waitFor(() => expect(shownFqns()).toContain('latest.table'));

    await act(async () => {
      pending[0](responseWith('stale.table'));
    });

    expect(shownFqns()).toContain('latest.table');
    expect(shownFqns()).not.toContain('stale.table');
  });

  it('publishes data-quality lineage to the store', async () => {
    jest.spyOn(tableClassBase, 'getAlertEnableStatus').mockReturnValue(true);
    const dqResponse = { nodes: [{ id: 'dq-node' }], edges: [] };
    (getLineageDataByFQN as jest.Mock).mockResolvedValue(emptyLineageResponse);
    (getDataQualityLineage as jest.Mock).mockResolvedValue(dqResponse);

    renderMounted();

    act(() => {
      useLineageStore.setState({ isDQEnabled: true });
    });

    await waitFor(() => {
      expect(useLineageStore.getState().dataQualityLineage).toEqual(dqResponse);
    });

    expect((getDataQualityLineage as jest.Mock).mock.calls[0][1]).toEqual(
      expect.objectContaining({ type: EntityType.TABLE })
    );
  });
});
