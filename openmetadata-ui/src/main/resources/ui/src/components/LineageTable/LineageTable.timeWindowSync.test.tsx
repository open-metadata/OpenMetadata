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
import { act, render, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { EntityType } from '../../enums/entity.enum';
import type { LineageTimeRange } from '../../hooks/lineage/types';
import { usePaging } from '../../hooks/paging/usePaging';
import { useFqn } from '../../hooks/useFqn';
import { useLineageStore } from '../../hooks/useLineageStore';
import { LineageConfig } from '../../interface/lineage.interface';
import {
  getLineageByEntityCount,
  getLineageDataByFQN,
  getLineagePagingData,
} from '../../rest/lineageAPI';
import {
  prepareDownstreamColumnLevelNodesFromDownstreamEdges,
  prepareUpstreamColumnLevelNodesFromUpstreamEdges,
} from '../../utils/Lineage/LineagePureUtils';
import { useRequiredParams } from '../../utils/useRequiredParams';
import { useLineageHandlers } from '../Lineage/Lineage/LineageHandlersContext';
import LineageTable from './LineageTable';
import { EImpactLevel } from './LineageTable.interface';
import { useLineageTableState } from './useLineageTableState';

// Mock dependencies (mirrors LineageTable.depthSync.test.tsx). react-router-dom
// is left real so the table mounts inside a real MemoryRouter.
jest.mock('../Lineage/Lineage/LineageHandlersContext');
jest.mock('../../hooks/paging/usePaging');
jest.mock('../../hooks/useFqn');
jest.mock('../../utils/useRequiredParams');
jest.mock('./useLineageTableState');
jest.mock('../../rest/lineageAPI');
jest.mock('../../utils/StringUtils', () => ({
  ...jest.requireActual('../../utils/StringUtils'),
}));

jest.mock('../../utils/RichTextStringUtils', () => ({
  stringToHTML: jest.fn((str: string) => str),
}));
jest.mock('../../hooks/useLineageStore', () => {
  const mockStore = jest.fn();

  return {
    useLineageStore: Object.assign(mockStore, {
      getState: () => mockStore(),
    }),
  };
});
jest.mock('../../utils/Lineage/LineageUtils');
jest.mock('../../utils/Lineage/LineagePureUtils');
jest.mock('../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

jest.mock('../../utils/FqnUtils', () => ({
  getPartialNameFromTableFQN: jest,
}));

jest.mock('../../utils/Fqn', () => ({
  split: jest.fn().mockReturnValue(['mockGlossary']),
}));

jest.mock('lodash', () => {
  const module = jest.requireActual('lodash');

  module.debounce = jest.fn((fn) => fn);

  return module;
});
jest.mock('../Entity/EntityLineage/CustomControls.component', () => {
  return jest.fn().mockReturnValue(<div>CustomControls</div>);
});

const mockUseLineageHandlers = useLineageHandlers as jest.MockedFunction<
  typeof useLineageHandlers
>;
const mockUseLineageStore = useLineageStore as jest.MockedFunction<
  typeof useLineageStore
>;
const mockUsePaging = usePaging as jest.MockedFunction<typeof usePaging>;
const mockUseFqn = useFqn as jest.MockedFunction<typeof useFqn>;
const mockUseRequiredParams = useRequiredParams as jest.MockedFunction<
  typeof useRequiredParams
>;
const mockUseLineageTableState = useLineageTableState as jest.MockedFunction<
  typeof useLineageTableState
>;
const mockGetLineageByEntityCount =
  getLineageByEntityCount as jest.MockedFunction<
    typeof getLineageByEntityCount
  >;
const mockGetLineagePagingData = getLineagePagingData as jest.MockedFunction<
  typeof getLineagePagingData
>;
const mockGetLineageDataByFQN = getLineageDataByFQN as jest.MockedFunction<
  typeof getLineageDataByFQN
>;
const mockPrepareUpstreamColumnLevelNodesFromUpstreamEdges =
  prepareUpstreamColumnLevelNodesFromUpstreamEdges as jest.MockedFunction<
    typeof prepareUpstreamColumnLevelNodesFromUpstreamEdges
  >;
const mockPrepareDownstreamColumnLevelNodesFromDownstreamEdges =
  prepareDownstreamColumnLevelNodesFromDownstreamEdges as jest.MockedFunction<
    typeof prepareDownstreamColumnLevelNodesFromDownstreamEdges
  >;

const mockLineageNodes = [
  {
    id: 'node1',
    fullyQualifiedName: 'test.table1',
    name: 'table1',
    entityType: EntityType.TABLE,
    nodeDepth: 1,
    owners: [],
    domains: [],
    tags: [],
    type: 'table',
  },
  {
    id: 'node2',
    fullyQualifiedName: 'test.table2',
    name: 'table2',
    entityType: EntityType.TABLE,
    nodeDepth: 2,
    owners: [],
    domains: [],
    tags: [],
    type: 'table',
  },
];

const mockLineagePagingInfo = {
  downstreamDepthInfo: [
    { depth: 1, entityCount: 5 },
    { depth: 2, entityCount: 3 },
  ],
  upstreamDepthInfo: [
    { depth: 1, entityCount: 2 },
    { depth: 2, entityCount: 1 },
  ],
  maxDownstreamDepth: 2,
  maxUpstreamDepth: 2,
  totalDownstreamEntities: 8,
  totalUpstreamEntities: 3,
};

const defaultMockState = {
  filterNodes: mockLineageNodes,
  loading: false,
  filterSelectionActive: false,
  searchValue: '',
  dialogVisible: false,
  impactLevel: EImpactLevel.TableLevel,
  upstreamColumnLineageNodes: [],
  downstreamColumnLineageNodes: [],
  lineagePagingInfo: mockLineagePagingInfo,
  nodeDepth: 1,
  setFilterNodes: jest.fn(),
  setLoading: jest.fn(),
  setFilterSelectionActive: jest.fn(),
  setSearchValue: jest.fn(),
  setDialogVisible: jest.fn(),
  setImpactLevel: jest.fn(),
  setUpstreamColumnLineageNodes: jest.fn(),
  setDownstreamColumnLineageNodes: jest.fn(),
  setColumnLineageNodes: jest.fn(),
  setLineageDirection: jest.fn(),
  setLineagePagingInfo: jest.fn(),
  setNodeDepth: jest.fn(),
  resetFilters: jest.fn(),
  toggleFilterSelection: jest.fn(),
} as unknown as ReturnType<typeof useLineageTableState>;

const mockEntity = {
  id: 'entity1',
  fullyQualifiedName: 'test.table',
  name: 'table',
  entityType: EntityType.TABLE,
  description: 'Test table entity',
  owner: null,
  tags: [],
  domain: null,
};

const mockLineageConfig = {
  downstreamDepth: 3,
  upstreamDepth: 3,
} as LineageConfig;

const buildTree = (initialEntry: string) => (
  <MemoryRouter initialEntries={[initialEntry]}>
    <LineageTable entity={mockEntity} />
  </MemoryRouter>
);

const setupStore = (
  timeFilter: LineageTimeRange = {},
  config: LineageConfig = mockLineageConfig
) => {
  mockUseLineageStore.mockReturnValue({
    selectedQuickFilters: [],
    setSelectedQuickFilters: jest.fn(),
    lineageConfig: config,
    setLineageConfig: jest.fn(),
    timeFilter,
  });
};

// `currentPage` is held at a stale page (> 1) to reproduce the bug: a
// remount must reset to page 1 rather than re-using the stale page.
const mockPagingWith = (handlePageChange: jest.Mock, currentPage = 3) => {
  mockUsePaging.mockReturnValue({
    currentPage,
    pageSize: 15,
    paging: { total: 100 },
    showPagination: true,
    handlePageChange,
    handlePagingChange: jest.fn(),
  } as unknown as ReturnType<typeof usePaging>);
};

describe('LineageTable time-window pagination reset', () => {
  beforeEach(() => {
    jest.clearAllMocks();

    mockUseLineageHandlers.mockReturnValue({
      updateEntityData: jest.fn(),
    } as unknown as ReturnType<typeof useLineageHandlers>);

    setupStore();

    mockUseFqn.mockReturnValue({
      fqn: 'test.table',
      ingestionFQN: '',
      ruleName: '',
      entityFqn: '',
    });

    mockUseRequiredParams.mockReturnValue({
      entityType: EntityType.TABLE,
    });

    mockUseLineageTableState.mockReturnValue(defaultMockState);

    mockGetLineageByEntityCount.mockResolvedValue({
      nodes: {
        'test.table1': {
          entity: mockLineageNodes[0],
          paging: {},
          nodeDepth: 1,
        },
        'test.table2': {
          entity: mockLineageNodes[1],
          paging: {},
          nodeDepth: 2,
        },
      },
      upstreamEdges: {},
      downstreamEdges: {},
      paginationInfo: mockLineagePagingInfo,
    });

    mockGetLineagePagingData.mockResolvedValue(mockLineagePagingInfo);
    mockGetLineageDataByFQN.mockResolvedValue({
      nodes: {},
      upstreamEdges: {},
      downstreamEdges: {},
    });
    mockPrepareUpstreamColumnLevelNodesFromUpstreamEdges.mockReturnValue([]);
    mockPrepareDownstreamColumnLevelNodesFromDownstreamEdges.mockReturnValue(
      []
    );
  });

  it('does NOT reset the page on the first mount (preserves a URL deep-link to page 2)', async () => {
    const handlePageChange = jest.fn();

    mockPagingWith(handlePageChange, 2);
    setupStore({ startTime: 100, endTime: 200 });

    render(buildTree('/?dir=Downstream&currentPage=2'));

    await waitFor(() => expect(mockGetLineageByEntityCount).toHaveBeenCalled());

    // First mount keeps a shared link to page 2 on its page — the time-window
    // reset must not fire before any window has been applied.
    expect(handlePageChange).not.toHaveBeenCalled();
  });

  it('resets currentPage to 1 when the time window changes while mounted', async () => {
    const handlePageChange = jest.fn();

    mockPagingWith(handlePageChange, 3);
    setupStore({ startTime: 100, endTime: 200 });

    const { rerender } = render(buildTree('/?dir=Downstream&currentPage=3'));

    await waitFor(() => expect(mockGetLineageByEntityCount).toHaveBeenCalled());
    // Absorb any reset triggered by mounting on a non-matching (drifted)
    // module-scope window so only the in-place change is asserted below.
    handlePageChange.mockClear();

    setupStore({ startTime: 300, endTime: 400 });
    rerender(buildTree('/?dir=Downstream&currentPage=3'));

    await waitFor(() => expect(handlePageChange).toHaveBeenCalledWith(1));

    // The narrowed window is forwarded to the fetch.
    expect(mockGetLineageByEntityCount).toHaveBeenCalledWith(
      expect.objectContaining({ startTime: 300, endTime: 400 })
    );
  });

  it('resets currentPage to 1 when the time window changed while unmounted (graph-tab flow)', async () => {
    const handlePageChange = jest.fn();

    // 1. Impact-analysis table is on page 3 with a wide time range.
    mockPagingWith(handlePageChange, 3);
    setupStore({ startTime: 100, endTime: 200 });

    const { unmount } = render(buildTree('/?dir=Downstream&currentPage=3'));

    await waitFor(() => expect(mockGetLineageByEntityCount).toHaveBeenCalled());
    handlePageChange.mockClear();

    // 2. User switches to the lineage graph tab — the table unmounts — and
    //    narrows the time range there (graph header has no onPageReset).
    unmount();
    setupStore({ startTime: 300, endTime: 400 });

    // 3. User returns to the impact-analysis tab; the table remounts and must
    //    reset to page 1 instead of re-seeding the stale `currentPage=3`.
    render(buildTree('/?dir=Downstream&currentPage=3'));

    await waitFor(() => expect(mockGetLineageByEntityCount).toHaveBeenCalled());

    expect(handlePageChange).toHaveBeenCalledWith(1);

    expect(mockGetLineageByEntityCount).toHaveBeenCalledWith(
      expect.objectContaining({ startTime: 300, endTime: 400 })
    );
  });

  it('does NOT reset the page on remount when the time window is unchanged (tab switch)', async () => {
    const handlePageChange = jest.fn();

    mockPagingWith(handlePageChange, 3);
    setupStore({ startTime: 100, endTime: 200 });

    const { unmount } = render(buildTree('/?dir=Downstream&currentPage=3'));

    await waitFor(() => expect(mockGetLineageByEntityCount).toHaveBeenCalled());
    handlePageChange.mockClear();

    // Switching to the graph tab and back without changing the time range
    // must preserve the current page (mirrors the node-depth remount guard).
    unmount();
    setupStore({ startTime: 100, endTime: 200 });

    render(buildTree('/?dir=Downstream&currentPage=3'));

    await waitFor(() => expect(mockGetLineageByEntityCount).toHaveBeenCalled());

    expect(handlePageChange).not.toHaveBeenCalled();
  });

  it('does NOT reset the page while paging at the same time window', async () => {
    const handlePageChange = jest.fn();

    mockPagingWith(handlePageChange, 1);

    render(buildTree('/?dir=Downstream'));

    await waitFor(() => expect(mockGetLineageByEntityCount).toHaveBeenCalled());
    handlePageChange.mockClear();

    // usePaging hands out a new handlePageChange on every page change — paging
    // to page 2 at the same time window must not be mistaken for a reset.
    mockPagingWith(jest.fn(), 2);

    await act(async () => {});

    await waitFor(() =>
      expect(mockGetLineageByEntityCount).toHaveBeenCalledWith(
        expect.objectContaining({ startTime: undefined, endTime: undefined })
      )
    );

    expect(handlePageChange).not.toHaveBeenCalled();
  });
});
