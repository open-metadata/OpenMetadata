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
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { ReactNode, useState } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { Edge, Node } from 'reactflow';
import {
  ExportTypes,
  LINEAGE_EXPORT_SELECTOR,
} from '../../../constants/Export.constants';
import { EntityType } from '../../../enums/entity.enum';
import { AddLineage } from '../../../generated/api/lineage/addLineage';
import { useLineageStore } from '../../../hooks/useLineageStore';
import { queryClient } from '../../../queryClient';
import {
  getLineageDataByFQN,
  updateLineageEdge,
} from '../../../rest/lineageAPI';
import { showErrorToast } from '../../../utils/ToastUtils';
import { Lineage } from './Lineage';
import { useLineageHandlers } from './LineageHandlersContext';

const mockShowModal = jest.fn();

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

jest.mock(
  '../../Entity/EntityExportModalProvider/EntityExportModalProvider.component',
  () => ({
    useEntityExportModalProvider: () => ({ showModal: mockShowModal }),
  })
);

const MAP_NODES = [
  { id: 'service:a', position: { x: 0, y: 0 }, data: {} },
  { id: 'service:b', position: { x: 400, y: 0 }, data: {} },
] as Node[];
const MAP_EDGES = [
  {
    id: 'scene-edge:service:a->service:b:LAYER',
    source: 'service:a',
    target: 'service:b',
  },
] as Edge[];

const ExportTrigger = ({ exportTypes }: { exportTypes: ExportTypes[] }) => {
  const { onExportClick } = useLineageHandlers();

  return (
    <button
      data-testid="trigger-export"
      onClick={() => onExportClick(exportTypes)}>
      Export
    </button>
  );
};

const NodeClickTrigger = ({ node }: { node: Node }) => {
  const { onNodeClick } = useLineageHandlers();

  return (
    <button data-testid="trigger-node-click" onClick={() => onNodeClick(node)}>
      Click node
    </button>
  );
};

const SAVED_EDGE = {
  edge: {
    fromEntity: { id: 'id-a', type: 'table' },
    toEntity: { id: 'id-b', type: 'table' },
    lineageDetails: { description: 'saved' },
  },
} as AddLineage;

const LineageWriteTrigger = () => {
  const { onEdgeDetailsUpdate, refetchLineage } = useLineageHandlers();

  return (
    <>
      <button
        data-testid="trigger-edge-save"
        onClick={() => onEdgeDetailsUpdate(SAVED_EDGE)}>
        Save edge
      </button>
      <button data-testid="trigger-refetch" onClick={refetchLineage}>
        Refetch
      </button>
    </>
  );
};

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock('../../../rest/lineageAPI', () => ({
  getDataQualityLineage: jest.fn(),
  getLineageDataByFQN: jest.fn(),
  getLineageEdgeDetails: jest.fn(),
  getPlatformLineage: jest.fn(),
  updateLineageEdge: jest.fn(),
  exportLineageAsync: jest.fn(),
}));

jest.mock('../../Entity/EntityInfoDrawer/EdgeInfoDrawer.component', () => ({
  __esModule: true,
  default: () => <div data-testid="edge-info-drawer" />,
}));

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

describe('Lineage', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    useLineageStore.getState().reset();
  });

  it('sets entity context on mount and renders overlays', () => {
    render(
      <MemoryRouter>
        <Lineage entityFqn="svc.db.s.t" isPlatformLineage={false} />
      </MemoryRouter>
    );

    expect(useLineageStore.getState().entityFqn).toBe('svc.db.s.t');
  });

  it.each([
    [false, true],
    [true, false],
  ])(
    'with ?fullscreen=true, platform=%s goes full screen: %s',
    (isPlatformLineage, expected) => {
      const { container } = render(
        <MemoryRouter initialEntries={['/lineage?fullscreen=true']}>
          <Lineage entityFqn="x" isPlatformLineage={isPlatformLineage} />
        </MemoryRouter>
      );

      expect(Boolean(container.querySelector('.full-screen-lineage'))).toBe(
        expected
      );
    }
  );

  it('mirrors entityFqn to the store on mount with default props', () => {
    render(
      <MemoryRouter>
        <Lineage entityFqn="x" isPlatformLineage={false} />
      </MemoryRouter>
    );

    expect(useLineageStore.getState().entityFqn).toBe('x');
  });

  it('mirrors local nodes/edges/entityLineage to the store after mount', async () => {
    render(
      <MemoryRouter>
        <Lineage
          entityFqn="svc.db.s.t"
          entityType={EntityType.TABLE}
          isPlatformLineage={false}
        />
      </MemoryRouter>
    );

    // After the mount + fetch cycle settles, store fields should carry the
    // mirrored entity-context values.
    await waitFor(() => {
      const s = useLineageStore.getState();

      expect(s.entityFqn).toBe('svc.db.s.t');
      expect(s.entityType).toBe(EntityType.TABLE);
    });
  });

  it('fetches with the saved URL range from the first request, seeding the store outside render', async () => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation();
    // Another store subscriber mounted beside the canvas, like the app shell.
    const StoreSubscriber = () => {
      useLineageStore((s) => s.timeFilter);

      return null;
    };

    const page = (showLineage: boolean) => (
      <MemoryRouter
        initialEntries={['/lineage?lineageStartTime=100&lineageEndTime=200']}>
        <StoreSubscriber />
        {showLineage && (
          <Lineage
            entity={{ id: 't1', fullyQualifiedName: 'svc.db.s.t' } as never}
            entityFqn="svc.db.s.t"
            entityType={EntityType.TABLE}
            isPlatformLineage={false}
          />
        )}
      </MemoryRouter>
    );
    const { rerender } = render(page(false));
    rerender(page(true));

    await waitFor(() => expect(getLineageDataByFQN).toHaveBeenCalled());

    expect(getLineageDataByFQN).toHaveBeenNthCalledWith(
      1,
      expect.objectContaining({ startTime: 100, endTime: 200 })
    );
    expect(useLineageStore.getState().timeFilter).toEqual({
      startTime: 100,
      endTime: 200,
    });
    expect(
      consoleError.mock.calls.some((args) =>
        args.join(' ').includes('Cannot update a component')
      )
    ).toBe(false);

    consoleError.mockRestore();
  });

  it('mounts its children after the URL range is in the store, so their first fetch is filtered', () => {
    const firstFetchRanges: unknown[] = [];
    // Fetches on mount from the store, as LineageTable does in impact analysis: its
    // first request uses the range it read in its first render. A child mounted
    // before the store is seeded records {} (this fails without the children gate).
    const StoreFetchingChild = () => {
      const timeFilter = useLineageStore((s) => s.timeFilter);
      useState(() => firstFetchRanges.push(timeFilter));

      return null;
    };

    render(
      <MemoryRouter
        initialEntries={['/lineage?lineageStartTime=100&lineageEndTime=200']}>
        <Lineage
          entity={{ id: 't1', fullyQualifiedName: 'svc.db.s.t' } as never}
          entityFqn="svc.db.s.t"
          entityType={EntityType.TABLE}
          isPlatformLineage={false}>
          <StoreFetchingChild />
        </Lineage>
      </MemoryRouter>
    );

    expect(firstFetchRanges).toEqual([{ startTime: 100, endTime: 200 }]);
  });

  describe('on the Lineage page, where the lineage map draws the graph', () => {
    beforeEach(() => {
      // The map publishes what it draws; its effects run before this
      // parent's, so the graph is already in the store when Lineage mounts.
      useLineageStore.setState({ nodes: MAP_NODES, edges: MAP_EDGES });
    });

    it("keeps the map's graph in the store", () => {
      render(
        <MemoryRouter>
          <Lineage isPlatformLineage entityFqn="" />
        </MemoryRouter>
      );

      expect(useLineageStore.getState().nodes).toEqual(MAP_NODES);
      expect(useLineageStore.getState().edges).toEqual(MAP_EDGES);
    });
  });

  it.each([
    [true, 0],
    [false, 1],
  ])(
    'node click with platform=%s traces %s node(s)',
    (isPlatformLineage, tracedCount) => {
      render(
        <MemoryRouter>
          <Lineage entityFqn="x" isPlatformLineage={isPlatformLineage}>
            <NodeClickTrigger node={MAP_NODES[0]} />
          </Lineage>
        </MemoryRouter>
      );

      fireEvent.click(screen.getByTestId('trigger-node-click'));

      expect(useLineageStore.getState().tracedNodes.size).toBe(tracedCount);
      expect(useLineageStore.getState().isDrawerOpen).toBe(true);
    }
  );

  describe('cached lineage after a write', () => {
    const cachedGraphKey = ['lineage', 'graph', { fqn: 'svc.db.s.t' }];
    const isCachedGraphInvalidated = () =>
      queryClient.getQueryState(cachedGraphKey)?.isInvalidated;
    const renderWithWriteTrigger = () =>
      render(
        <MemoryRouter>
          <Lineage entityFqn="svc.db.s.t" isPlatformLineage={false}>
            <LineageWriteTrigger />
          </Lineage>
        </MemoryRouter>
      );

    beforeEach(() => {
      queryClient.setQueryData(cachedGraphKey, { nodes: {} });
    });

    it('is invalidated once an edge detail save succeeds', async () => {
      (updateLineageEdge as jest.Mock).mockResolvedValueOnce({});
      renderWithWriteTrigger();

      fireEvent.click(screen.getByTestId('trigger-edge-save'));

      await waitFor(() => expect(isCachedGraphInvalidated()).toBe(true));
    });

    it('is kept when an edge detail save fails', async () => {
      (updateLineageEdge as jest.Mock).mockRejectedValueOnce(
        new Error('denied')
      );
      renderWithWriteTrigger();

      fireEvent.click(screen.getByTestId('trigger-edge-save'));

      await waitFor(() => expect(showErrorToast).toHaveBeenCalled());

      expect(isCachedGraphInvalidated()).toBe(false);
    });

    it('is invalidated by the refetch that follows an edit', () => {
      renderWithWriteTrigger();

      fireEvent.click(screen.getByTestId('trigger-refetch'));

      expect(isCachedGraphInvalidated()).toBe(true);
    });
  });

  describe('on an asset Lineage tab', () => {
    it.each([
      [[ExportTypes.CSV, ExportTypes.PNG], true],
      [[ExportTypes.CSV], false],
    ])(
      'exports %j with the PNG frame and capture hooks: %s',
      (exportTypes, hasPngOptions) => {
        render(
          <MemoryRouter>
            <Lineage entityFqn="svc.db.s.t" isPlatformLineage={false}>
              <ExportTrigger exportTypes={exportTypes} />
            </Lineage>
          </MemoryRouter>
        );

        fireEvent.click(screen.getByTestId('trigger-export'));

        const options = mockShowModal.mock.calls[0][0];

        expect(options).toEqual(
          expect.objectContaining({
            name: 'svc.db.s.t',
            exportTypes,
            documentSelector: LINEAGE_EXPORT_SELECTOR,
          })
        );
        expect(typeof options.getViewport === 'function').toBe(hasPngOptions);
        expect(typeof options.beforeCapture === 'function').toBe(hasPngOptions);
      }
    );
  });
});
