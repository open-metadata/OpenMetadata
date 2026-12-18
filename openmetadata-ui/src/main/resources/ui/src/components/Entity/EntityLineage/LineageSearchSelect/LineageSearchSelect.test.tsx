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
import React from 'react';
import { useLineageProvider } from '../../../../context/LineageProvider/LineageProvider';
import { LineagePlatformView } from '../../../../context/LineageProvider/LineageProvider.interface';
import { EntityType } from '../../../../enums/entity.enum';
import { LineageLayer } from '../../../../generated/settings/settings';
import { useLineageStore } from '../../../../hooks/useLineageStore';
import { searchLineageNodes } from '../../../../rest/lineageAPI';
import LineageSearchSelect from './LineageSearchSelect';

const mockedNodes = [
  {
    data: {
      node: {
        fullyQualifiedName: 'test1',
        entityType: EntityType.TABLE,
        columns: [
          { fullyQualifiedName: 'column1' },
          { fullyQualifiedName: 'column2' },
        ],
      },
    },
    position: { x: 100, y: 100 },
  },
  {
    data: {
      node: {
        fullyQualifiedName: 'test2',
      },
    },
    position: { x: 200, y: 200 },
  },
  {
    data: {
      node: {
        fullyQualifiedName: 'test3',
      },
    },
    position: { x: 300, y: 300 },
  },
];

const mockNodeClick = jest.fn();
const mockColumnClick = jest.fn();
const mockReactFlowInstance = {
  setCenter: jest.fn(),
};

const mockRevealNode = jest.fn().mockResolvedValue(true);

const defaultMockProps = {
  nodes: mockedNodes,
  onNodeClick: mockNodeClick,
  reactFlowInstance: mockReactFlowInstance,
  entityFqn: 'svc.root',
  entityType: EntityType.TABLE,
  queryFilter: '',
  timeFilter: {},
  revealNode: mockRevealNode,
};

const defaultStoreValue = {
  activeLayer: [LineageLayer.ColumnLevelLineage],
  platformView: LineagePlatformView.None,
  setPlatformView: jest.fn(),
  isPlatformLineage: false,
  setActiveLayer: jest.fn(),
  zoomValue: 1,
  isEditMode: false,
  setSelectedColumn: mockColumnClick,
  lineageConfig: { upstreamDepth: 1, downstreamDepth: 2 },
  isColumnLevelLineage: true,
};

jest.mock('../../../../context/LineageProvider/LineageProvider', () => ({
  useLineageProvider: jest.fn(),
}));

jest.mock('../../../../rest/lineageAPI', () => ({
  searchLineageNodes: jest.fn().mockResolvedValue([]),
}));

jest.mock('../../../../hooks/useLineageStore', () => ({
  useLineageStore: jest.fn().mockImplementation(() => defaultStoreValue),
}));

describe('LineageSearchSelect', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (useLineageProvider as jest.Mock).mockImplementation(
      () => defaultMockProps
    );
    (useLineageStore as unknown as jest.Mock).mockImplementation(
      () => defaultStoreValue
    );
    (searchLineageNodes as jest.Mock).mockResolvedValue([]);
  });

  it('should render select with options', async () => {
    const { container } = render(<LineageSearchSelect />);
    await waitFor(() => {
      expect(screen.getByTestId('lineage-search')).toBeInTheDocument();
    });

    await act(async () => {
      const selectElm = container.querySelector('.ant-select-selector');
      selectElm && userEvent.click(selectElm);
    });

    const option1 = await screen.findByTestId('option-test1');

    expect(option1).toBeInTheDocument();
  });

  it('should call onNodeClick and center the node', async () => {
    const { container } = render(<LineageSearchSelect />);
    await waitFor(() => {
      expect(screen.getByTestId('lineage-search')).toBeInTheDocument();
    });

    await act(async () => {
      const selectElm = container.querySelector('.ant-select-selector');
      selectElm && userEvent.click(selectElm);
    });

    const option1 = await screen.findByTestId('option-test1');

    expect(option1).toBeInTheDocument();

    fireEvent.click(option1);

    expect(mockNodeClick).toHaveBeenCalled();
    expect(mockReactFlowInstance.setCenter).toHaveBeenCalled();
  });

  it('should call onColumnClick', async () => {
    const { container } = render(<LineageSearchSelect />);
    await waitFor(() => {
      expect(screen.getByTestId('lineage-search')).toBeInTheDocument();
    });

    await act(async () => {
      const selectElm = container.querySelector('.ant-select-selector');
      selectElm && userEvent.click(selectElm);
    });

    const column = await screen.findByTestId('option-column1');

    expect(column).toBeInTheDocument();

    fireEvent.click(column);

    expect(mockColumnClick).toHaveBeenCalled();
  });

  it('should not render when platform lineage is enabled', () => {
    (useLineageStore as unknown as jest.Mock).mockImplementation(() => ({
      ...defaultStoreValue,
      isPlatformLineage: true,
    }));

    const { container } = render(<LineageSearchSelect />);

    expect(container).toBeEmptyDOMElement();
  });

  it('should not render when platform view is not None', () => {
    (useLineageStore as unknown as jest.Mock).mockImplementation(() => ({
      ...defaultStoreValue,
      platformView: LineagePlatformView.Service,
    }));

    const { container } = render(<LineageSearchSelect />);

    expect(container).toBeEmptyDOMElement();
  });

  it('should handle dropdown visibility change', async () => {
    (useLineageStore as unknown as jest.Mock).mockImplementation(() => ({
      ...defaultStoreValue,
      isPlatformLineage: false,
    }));
    const { container } = render(<LineageSearchSelect />);
    await waitFor(() => {
      expect(screen.getByTestId('lineage-search')).toBeInTheDocument();
    });

    // Open dropdown
    await act(async () => {
      const selectElm = container.querySelector('.ant-select-selector');
      selectElm && userEvent.click(selectElm);
    });

    // Close dropdown
    await act(async () => {
      const selectElm = container.querySelector('.ant-select-selector');
      selectElm && userEvent.click(selectElm);
    });

    // Verify search value is cleared
    const searchInput = container.querySelector(
      '.ant-select-selection-search-input'
    ) as HTMLInputElement;

    expect(searchInput?.value).toBe('');
  });

  it('offers a server match that is not drawn below the drawn matches', async () => {
    (searchLineageNodes as jest.Mock).mockResolvedValue([
      { fullyQualifiedName: 'svc.far_away', name: 'test_far_away' },
    ]);
    const { container } = render(<LineageSearchSelect />);

    await act(async () => {
      const selectElm = container.querySelector('.ant-select-selector');
      selectElm && userEvent.click(selectElm);
    });
    const input = container.querySelector(
      '.ant-select-selection-search-input'
    ) as HTMLInputElement;
    await act(async () => {
      userEvent.type(input, 'test');
    });

    expect(
      await screen.findByTestId('option-svc.far_away')
    ).toBeInTheDocument();
    expect(searchLineageNodes).toHaveBeenCalledWith(
      {
        fqn: 'svc.root',
        type: EntityType.TABLE,
        upstreamDepth: 1,
        downstreamDepth: 2,
        startTime: undefined,
        endTime: undefined,
      },
      'test',
      undefined,
      expect.any(AbortSignal)
    );
  });

  it('draws a server match with its path, then selects it once it is drawn', async () => {
    (searchLineageNodes as jest.Mock).mockResolvedValue([
      { fullyQualifiedName: 'svc.far_away', name: 'far_away' },
    ]);
    // The drawn nodes come from context, as in the app, so a reveal that
    // draws the node re-renders the memoized component.
    const NodesContext = React.createContext<unknown[]>(mockedNodes);
    (useLineageProvider as jest.Mock).mockImplementation(() => ({
      ...defaultMockProps,
      nodes: React.useContext(NodesContext),
    }));
    const { container, rerender } = render(
      <NodesContext.Provider value={mockedNodes}>
        <LineageSearchSelect />
      </NodesContext.Provider>
    );

    await act(async () => {
      const selectElm = container.querySelector('.ant-select-selector');
      selectElm && userEvent.click(selectElm);
    });
    const input = container.querySelector(
      '.ant-select-selection-search-input'
    ) as HTMLInputElement;
    await act(async () => {
      userEvent.type(input, 'far');
    });
    fireEvent.click(await screen.findByTestId('option-svc.far_away'));

    expect(mockRevealNode).toHaveBeenCalledWith('svc.far_away');
    expect(mockNodeClick).not.toHaveBeenCalled();

    const drawn = {
      data: { node: { fullyQualifiedName: 'svc.far_away' } },
      position: { x: 400, y: 400 },
    };
    await act(async () => {
      rerender(
        <NodesContext.Provider value={[...mockedNodes, drawn]}>
          <LineageSearchSelect />
        </NodesContext.Provider>
      );
    });

    expect(mockNodeClick).toHaveBeenCalledWith(drawn);
  });

  it('keeps rendering when a node dropped in edit mode has no entity yet', async () => {
    // onNodeDrop adds a suggestion node whose data has no `node` until an
    // entity is picked for it.
    const nodes = [
      ...mockedNodes,
      {
        data: { isEditMode: true, isNewNode: true },
        position: { x: 500, y: 500 },
      },
    ];
    (useLineageProvider as jest.Mock).mockImplementation(() => ({
      ...defaultMockProps,
      nodes,
    }));

    const { container } = render(<LineageSearchSelect />);

    expect(await screen.findByTestId('lineage-search')).toBeInTheDocument();

    await act(async () => {
      const selectElm = container.querySelector('.ant-select-selector');
      selectElm && userEvent.click(selectElm);
    });
    fireEvent.click(await screen.findByTestId('option-column1'));

    expect(mockColumnClick).toHaveBeenCalledWith('column1');

    // Clearing passes no value: that must reset the column, not match the
    // dropped node, whose FQN is also undefined.
    const clearIcon = container.querySelector('.ant-select-clear');
    clearIcon && fireEvent.mouseDown(clearIcon);

    expect(mockNodeClick).not.toHaveBeenCalled();
    expect(mockColumnClick).toHaveBeenLastCalledWith('');
  });

  const openAndType = async (container: HTMLElement, text: string) => {
    await act(async () => {
      const selectElm = container.querySelector('.ant-select-selector');
      selectElm && userEvent.click(selectElm);
    });
    const input = container.querySelector(
      '.ant-select-selection-search-input'
    ) as HTMLInputElement;
    await act(async () => {
      userEvent.type(input, text);
    });
  };

  it('shows a loader instead of No data while a remote search is in flight', async () => {
    let resolveSearch: (value: unknown[]) => void = () => undefined;
    (searchLineageNodes as jest.Mock).mockImplementation(
      () =>
        new Promise((resolve) => {
          resolveSearch = resolve;
        })
    );
    const { container } = render(<LineageSearchSelect />);

    await openAndType(container, 'zzz');

    expect(
      await screen.findByTestId('lineage-search-loading')
    ).toBeInTheDocument();
    expect(screen.queryByText('label.no-data-found')).not.toBeInTheDocument();

    await waitFor(() => expect(searchLineageNodes).toHaveBeenCalled());
    await act(async () => {
      resolveSearch([]);
    });

    expect(
      screen.queryByTestId('lineage-search-loading')
    ).not.toBeInTheDocument();
    expect(screen.getByText('label.no-data-found')).toBeInTheDocument();
  });

  it('aborts an in-flight remote search when the user keeps typing', async () => {
    (searchLineageNodes as jest.Mock).mockImplementation(
      () => new Promise(() => undefined)
    );
    const { container } = render(<LineageSearchSelect />);

    await openAndType(container, 'zzz');
    await waitFor(() => expect(searchLineageNodes).toHaveBeenCalledTimes(1));
    const firstSignal = (searchLineageNodes as jest.Mock).mock
      .calls[0][3] as AbortSignal;

    const input = container.querySelector(
      '.ant-select-selection-search-input'
    ) as HTMLInputElement;
    await act(async () => {
      userEvent.type(input, 'z');
    });
    await waitFor(() => expect(searchLineageNodes).toHaveBeenCalledTimes(2));

    expect(firstSignal.aborted).toBe(true);
  });

  it('distinguishes assets that share a display name by their FQN path', async () => {
    (searchLineageNodes as jest.Mock).mockResolvedValue([
      {
        fullyQualifiedName: 'looker.model_a.view_dim',
        name: 'view_dim',
      },
      {
        fullyQualifiedName: 'looker.model_b.view_dim',
        name: 'view_dim',
      },
    ]);
    const { container } = render(<LineageSearchSelect />);

    await openAndType(container, 'view_dim');

    expect(
      await screen.findByTestId('option-subtitle-looker.model_a.view_dim')
    ).toHaveTextContent('looker › model_a');
    expect(
      screen.getByTestId('option-subtitle-looker.model_b.view_dim')
    ).toHaveTextContent('looker › model_b');
  });

  it('lists only assets, not columns, while column lineage is off', async () => {
    (useLineageStore as unknown as jest.Mock).mockImplementation(() => ({
      ...defaultStoreValue,
      isColumnLevelLineage: false,
    }));
    const { container } = render(<LineageSearchSelect />);

    await act(async () => {
      const selectElm = container.querySelector('.ant-select-selector');
      selectElm && userEvent.click(selectElm);
    });

    expect(await screen.findByTestId('option-test1')).toBeInTheDocument();
    expect(screen.queryByTestId('option-column1')).not.toBeInTheDocument();

    await openAndType(container, 'zzz');
    await waitFor(() =>
      expect(screen.getByTestId('lineage-search-no-results')).toHaveTextContent(
        'message.lineage-search-enable-column-lineage'
      )
    );
  });
});
