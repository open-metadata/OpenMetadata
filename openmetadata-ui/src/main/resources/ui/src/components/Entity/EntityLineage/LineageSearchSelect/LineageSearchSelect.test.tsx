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
import { act, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { DEBOUNCE_TIMEOUT } from '../../../../constants/Lineage.constants';
import {
  EntityLineageNodeType,
  EntityType,
} from '../../../../enums/entity.enum';
import { LineageLayer } from '../../../../generated/settings/settings';
import { LineagePlatformView } from '../../../../hooks/lineage/types';
import { useLineageStore } from '../../../../hooks/useLineageStore';
import { searchLineageNodes } from '../../../../rest/lineageAPI';
import { useLineageHandlers } from '../../../Lineage/Lineage/LineageHandlersContext';
import LineageSearchSelect from './LineageSearchSelect';

const mockedNodes = [
  {
    data: {
      node: {
        fullyQualifiedName: 'test1',
        name: 'test1',
        entityType: EntityType.TABLE,
        columns: [
          { fullyQualifiedName: 'column1', name: 'column1' },
          { fullyQualifiedName: 'column2', name: 'column2' },
        ],
      },
    },
    position: { x: 100, y: 100 },
  },
  {
    data: {
      node: {
        fullyQualifiedName: 'test2',
        name: 'test2',
      },
    },
    position: { x: 200, y: 200 },
  },
  {
    data: {
      node: {
        fullyQualifiedName: 'test3',
        name: 'test3',
      },
    },
    position: { x: 300, y: 300 },
  },
];

const mockNodeClick = jest.fn();
const mockColumnClick = jest.fn();
// getNodes is what React Flow actually renders from. The nodes reaching this
// component through the provider are seeded at the origin, so the two disagree
// on purpose here -- that is the case the centring has to get right.
const mockReactFlowInstance = {
  setCenter: jest.fn(),
  getNodes: jest.fn(() => [
    {
      id: 'test1',
      position: { x: 640, y: 480 },
      data: { node: { fullyQualifiedName: 'test1' } },
    },
  ]),
};

// The default store state; each test starts from it and overrides fields with
// `setStoreState`.
const mockDefaultStoreValue = {
  nodes: mockedNodes,
  reactFlowInstance: mockReactFlowInstance as
    | typeof mockReactFlowInstance
    | undefined,
  activeLayer: [LineageLayer.ColumnLevelLineage],
  isColumnLevelLineage: true,
  platformView: LineagePlatformView.None,
  setPlatformView: jest.fn(),
  isPlatformLineage: false,
  setActiveLayer: jest.fn(),
  zoomValue: 1,
  setSelectedColumn: mockColumnClick,
  entityFqn: '',
  entityType: EntityType.TABLE,
  lineageConfig: { upstreamDepth: 1, downstreamDepth: 2 },
  timeFilter: { startTime: 100, endTime: 200 },
  selectedQuickFilters: [],
};

const mockRevealNode = jest.fn();

jest.mock('../../../../rest/lineageAPI', () => ({
  searchLineageNodes: jest.fn().mockResolvedValue([]),
}));

jest.mock('../../../Lineage/Lineage/LineageHandlersContext', () => ({
  useLineageHandlers: jest.fn(),
}));

// A real zustand store, so subscriptions re-render the component as they do
// in the app. It starts empty; beforeEach fills it.
jest.mock('../../../../hooks/useLineageStore', () => ({
  useLineageStore: jest.requireActual('zustand').create(() => ({})),
}));

const setStoreState = (
  state: Partial<typeof mockDefaultStoreValue>,
  replace = false
) =>
  act(() => {
    (
      useLineageStore as unknown as {
        setState: (next: object, replace?: boolean) => void;
      }
    ).setState(state, replace);
  });

describe('LineageSearchSelect', () => {
  let user: ReturnType<typeof userEvent.setup>;

  const openDropdown = () => user.click(screen.getByRole('combobox'));

  beforeEach(() => {
    jest.clearAllMocks();
    jest.useFakeTimers();
    user = userEvent.setup({
      advanceTimers: jest.advanceTimersByTime,
      delay: null,
    });
    mockRevealNode.mockResolvedValue(true);
    (useLineageHandlers as jest.Mock).mockImplementation(() => ({
      onNodeClick: mockNodeClick,
      revealNode: mockRevealNode,
    }));
    setStoreState({ ...mockDefaultStoreValue }, true);
  });

  afterEach(() => jest.useRealTimers());

  it('should render select with options', async () => {
    render(<LineageSearchSelect />);

    expect(screen.getByTestId('lineage-search')).toBeInTheDocument();

    await openDropdown();

    expect(await screen.findByTestId('option-test1')).toBeInTheDocument();
    expect(screen.getByTestId('option-column1')).toBeInTheDocument();
  });

  it('lists only assets, not columns, while column lineage is off', async () => {
    setStoreState({ activeLayer: [], isColumnLevelLineage: false });
    render(<LineageSearchSelect />);
    await openDropdown();

    expect(await screen.findByTestId('option-test1')).toBeInTheDocument();
    expect(screen.queryByTestId('option-column1')).not.toBeInTheDocument();

    await user.type(screen.getByRole('combobox'), 'column1');
    await act(async () => jest.advanceTimersByTime(DEBOUNCE_TIMEOUT));

    expect(screen.queryByTestId('option-column1')).not.toBeInTheDocument();
    expect(screen.getByTestId('lineage-search-no-results')).toHaveTextContent(
      'message.lineage-search-enable-column-lineage'
    );
  });

  it('shows no column lineage hint when nothing matches with column lineage on', async () => {
    render(<LineageSearchSelect />);
    await openDropdown();
    await screen.findByTestId('option-test1');
    await user.type(screen.getByRole('combobox'), 'zz_nomatch');
    await act(async () => jest.advanceTimersByTime(DEBOUNCE_TIMEOUT));

    expect(screen.getByText('label.no-data-found')).toBeInTheDocument();
    expect(
      screen.queryByTestId('lineage-search-no-results')
    ).not.toBeInTheDocument();
  });

  it('should call onNodeClick and center the node', async () => {
    render(<LineageSearchSelect />);
    await openDropdown();
    await user.click(await screen.findByTestId('option-test1'));

    expect(mockNodeClick).toHaveBeenCalledWith(mockedNodes[0]);
    // The laid-out position from React Flow, not the origin the provider's copy
    // still carries: centring on (0,0) leaves the picked node off-viewport, and
    // onlyRenderVisibleElements then never draws it.
    expect(mockReactFlowInstance.setCenter).toHaveBeenCalledWith(
      640,
      480,
      expect.anything()
    );
  });

  it('should call onColumnClick', async () => {
    render(<LineageSearchSelect />);
    await openDropdown();
    await user.click(await screen.findByTestId('option-column1'));

    expect(mockColumnClick).toHaveBeenCalledWith('column1');
    expect(mockNodeClick).not.toHaveBeenCalled();
  });

  it('should filter options by typed text', async () => {
    render(<LineageSearchSelect />);
    await openDropdown();
    await screen.findByTestId('option-test1');
    await user.type(screen.getByRole('combobox'), 'column2');
    await act(async () => jest.advanceTimersByTime(DEBOUNCE_TIMEOUT));

    expect(screen.getByTestId('option-column2')).toBeInTheDocument();
    expect(screen.queryByTestId('option-test1')).not.toBeInTheDocument();
    expect(screen.queryByTestId('option-column1')).not.toBeInTheDocument();
  });

  it('should filter a keystroke typed after the menu closed with focus kept in the input', async () => {
    render(<LineageSearchSelect />);
    await openDropdown();
    await screen.findByTestId('option-test1');
    await user.keyboard('{Escape}');
    // A single keystroke reopens the menu, which rebuilds the options while
    // the filter for this text is still pending.
    await user.keyboard('c');
    await act(async () => jest.advanceTimersByTime(DEBOUNCE_TIMEOUT));

    expect(screen.getByTestId('option-column1')).toBeInTheDocument();
    expect(screen.getByTestId('option-column2')).toBeInTheDocument();
    expect(screen.queryByTestId('option-test1')).not.toBeInTheDocument();
  });

  it('should add nodes loaded while the menu is open', async () => {
    render(<LineageSearchSelect />);
    await openDropdown();
    await screen.findByTestId('option-test1');

    setStoreState({
      nodes: [
        ...mockedNodes,
        {
          data: { node: { fullyQualifiedName: 'test4', name: 'test4' } },
          position: { x: 400, y: 400 },
        },
      ],
    });

    expect(await screen.findByTestId('option-test4')).toBeInTheDocument();
  });

  it('should show the selection and clear the column when the input is cleared', async () => {
    render(<LineageSearchSelect />);
    await openDropdown();
    await user.click(await screen.findByTestId('option-column1'));

    expect(screen.getByRole('combobox')).toHaveValue('column1');

    await user.clear(screen.getByRole('combobox'));

    expect(mockColumnClick).toHaveBeenLastCalledWith('');
  });

  it('should clear the selection from the clear button', async () => {
    render(<LineageSearchSelect />);

    expect(screen.queryByTestId('combobox-clear')).not.toBeInTheDocument();

    await openDropdown();
    await user.click(await screen.findByTestId('option-column1'));
    await user.click(screen.getByTestId('combobox-clear'));

    expect(screen.getByRole('combobox')).toHaveValue('');
    expect(mockColumnClick).toHaveBeenLastCalledWith('');
    expect(screen.queryByTestId('combobox-clear')).not.toBeInTheDocument();
  });

  it('offers a match from the whole lineage that is not drawn, and draws it when picked', async () => {
    (searchLineageNodes as jest.Mock).mockResolvedValue([
      { fullyQualifiedName: 'far', name: 'far' },
    ]);
    setStoreState({ entityFqn: 'root' });
    render(<LineageSearchSelect />);
    await openDropdown();
    await user.type(screen.getByRole('combobox'), 'far');
    await act(async () => jest.advanceTimersByTime(DEBOUNCE_TIMEOUT));

    expect(searchLineageNodes).toHaveBeenCalledWith(
      {
        fqn: 'root',
        type: EntityType.TABLE,
        upstreamDepth: 1,
        downstreamDepth: 2,
        startTime: 100,
        endTime: 200,
      },
      'far',
      undefined,
      expect.any(AbortSignal)
    );

    await user.click(await screen.findByTestId('option-far'));

    expect(mockRevealNode).toHaveBeenCalledWith('far');
    expect(mockNodeClick).not.toHaveBeenCalled();

    const farNode = {
      data: { node: { fullyQualifiedName: 'far', name: 'far' } },
      position: { x: 500, y: 500 },
    };
    setStoreState({ nodes: [...mockedNodes, farNode] });

    expect(mockNodeClick).toHaveBeenCalledWith(farNode);
  });

  it('does not open a match it failed to draw when a Load more draws it later', async () => {
    (searchLineageNodes as jest.Mock).mockResolvedValue([
      { fullyQualifiedName: 'far', name: 'far' },
    ]);
    mockRevealNode.mockResolvedValue(false);
    setStoreState({ entityFqn: 'root' });
    render(<LineageSearchSelect />);
    await openDropdown();
    await user.type(screen.getByRole('combobox'), 'far');
    await act(async () => jest.advanceTimersByTime(DEBOUNCE_TIMEOUT));
    await user.click(await screen.findByTestId('option-far'));
    await act(async () => Promise.resolve());

    setStoreState({
      nodes: [
        ...mockedNodes,
        {
          data: { node: { fullyQualifiedName: 'far', name: 'far' } },
          position: { x: 500, y: 500 },
        },
      ],
    });

    expect(mockRevealNode).toHaveBeenCalledWith('far');
    expect(mockNodeClick).not.toHaveBeenCalled();
  });

  it('lists a server match that is already drawn only once', async () => {
    (searchLineageNodes as jest.Mock).mockResolvedValue([
      { fullyQualifiedName: 'test1', name: 'test1' },
      { fullyQualifiedName: 'test9', name: 'test9' },
    ]);
    setStoreState({ entityFqn: 'root' });
    render(<LineageSearchSelect />);
    await openDropdown();
    await user.type(screen.getByRole('combobox'), 'test');
    await act(async () => jest.advanceTimersByTime(DEBOUNCE_TIMEOUT));

    expect(await screen.findByTestId('option-test9')).toBeInTheDocument();
    expect(screen.getAllByTestId('option-test1')).toHaveLength(1);
  });

  it('shows a loader instead of No data while a remote search is in flight', async () => {
    let resolveSearch: (value: unknown[]) => void = () => {};
    (searchLineageNodes as jest.Mock).mockImplementation(
      () =>
        new Promise((resolve) => {
          resolveSearch = resolve;
        })
    );
    setStoreState({ entityFqn: 'root' });
    render(<LineageSearchSelect />);
    await openDropdown();
    await user.type(screen.getByRole('combobox'), 'missing_node');

    expect(screen.getByTestId('lineage-search-loading')).toBeInTheDocument();
    expect(screen.queryByText('label.no-data-found')).not.toBeInTheDocument();

    await act(async () => jest.advanceTimersByTime(DEBOUNCE_TIMEOUT));

    expect(screen.getByTestId('lineage-search-loading')).toBeInTheDocument();
    expect(screen.queryByText('label.no-data-found')).not.toBeInTheDocument();

    await act(async () => {
      resolveSearch([]);
    });

    expect(
      screen.queryByTestId('lineage-search-loading')
    ).not.toBeInTheDocument();
    expect(screen.getByText('label.no-data-found')).toBeInTheDocument();
  });

  it('aborts an in-flight remote search when the user keeps typing', async () => {
    const signals: AbortSignal[] = [];
    (searchLineageNodes as jest.Mock).mockImplementation(
      (_scope, _value, _filter, signal: AbortSignal) => {
        signals.push(signal);

        return new Promise(() => {});
      }
    );
    setStoreState({ entityFqn: 'root' });
    render(<LineageSearchSelect />);
    await openDropdown();
    await user.type(screen.getByRole('combobox'), 'view');
    await act(async () => jest.advanceTimersByTime(DEBOUNCE_TIMEOUT));

    expect(signals).toHaveLength(1);
    expect(signals[0].aborted).toBe(false);

    await user.type(screen.getByRole('combobox'), '_dim');

    expect(signals[0].aborted).toBe(true);
  });

  it('distinguishes multiple assets that share a display name using their FQN path', async () => {
    (searchLineageNodes as jest.Mock).mockResolvedValue([
      {
        fullyQualifiedName: 'Looker.model.finance_view_dim_countries',
        name: 'finance_view_dim_countries',
        displayName: 'view_dim_countries',
      },
      {
        fullyQualifiedName: 'Looker.model.sales_view_dim_countries',
        name: 'sales_view_dim_countries',
        displayName: 'view_dim_countries',
      },
    ]);
    setStoreState({ entityFqn: 'root' });
    render(<LineageSearchSelect />);
    await openDropdown();
    await user.type(screen.getByRole('combobox'), 'view_dim');
    await act(async () => jest.advanceTimersByTime(DEBOUNCE_TIMEOUT));

    expect(
      await screen.findByText('Looker › model › finance_view_dim_countries')
    ).toBeInTheDocument();
    expect(
      screen.getByText('Looker › model › sales_view_dim_countries')
    ).toBeInTheDocument();
  });

  it('keeps pending reveal active when picking a match whose label differs from the typed prefix', async () => {
    let resolveReveal: (drawn: boolean) => void = () => {};
    mockRevealNode.mockImplementation(
      () =>
        new Promise<boolean>((resolve) => {
          resolveReveal = resolve;
        })
    );
    (searchLineageNodes as jest.Mock).mockResolvedValue([
      {
        fullyQualifiedName: 'Looker.model.finance_view',
        name: 'finance_view',
        displayName: 'view_dim_countries_entities',
      },
    ]);
    setStoreState({ entityFqn: 'root' });
    render(<LineageSearchSelect />);
    await openDropdown();
    await user.type(screen.getByRole('combobox'), 'view_dim');
    await act(async () => jest.advanceTimersByTime(DEBOUNCE_TIMEOUT));
    await user.click(
      await screen.findByTestId('option-Looker.model.finance_view')
    );

    expect(mockRevealNode).toHaveBeenCalledWith('Looker.model.finance_view');
    expect(screen.getByTestId('lineage-reveal-loading')).toBeInTheDocument();
    expect(searchLineageNodes).toHaveBeenCalledTimes(1);

    const revealedNode = {
      id: 'revealed-id',
      data: {
        node: {
          fullyQualifiedName: 'Looker.model.finance_view',
          name: 'finance_view',
        },
      },
      position: { x: 500, y: 500 },
    };
    setStoreState({ nodes: [...mockedNodes, revealedNode] });
    await act(async () => {
      resolveReveal(true);
    });

    expect(mockNodeClick).toHaveBeenCalledWith(revealedNode);
    expect(mockReactFlowInstance.setCenter).not.toHaveBeenCalled();
    expect(
      screen.queryByTestId('lineage-reveal-loading')
    ).not.toBeInTheDocument();
  });

  it('keeps reveal loading indicator visible when a superseded reveal resolves false', async () => {
    const resolvers: Array<(drawn: boolean) => void> = [];
    mockRevealNode.mockImplementation(
      () =>
        new Promise<boolean>((resolve) => {
          resolvers.push(resolve);
        })
    );
    (searchLineageNodes as jest.Mock).mockResolvedValue([
      {
        fullyQualifiedName: 'Looker.model.first_view',
        name: 'first_view',
        displayName: 'first_view',
      },
      {
        fullyQualifiedName: 'Looker.model.second_view',
        name: 'second_view',
        displayName: 'second_view',
      },
    ]);
    setStoreState({ entityFqn: 'root' });
    render(<LineageSearchSelect />);
    await openDropdown();
    await user.type(screen.getByRole('combobox'), 'view');
    await act(async () => jest.advanceTimersByTime(DEBOUNCE_TIMEOUT));
    await user.click(
      await screen.findByTestId('option-Looker.model.first_view')
    );

    expect(screen.getByTestId('lineage-reveal-loading')).toBeInTheDocument();

    const input = screen.getByRole('combobox');
    await user.clear(input);
    await user.type(input, 'view');
    await act(async () => jest.advanceTimersByTime(DEBOUNCE_TIMEOUT));
    await user.click(
      await screen.findByTestId('option-Looker.model.second_view')
    );

    await act(async () => {
      resolvers[0](false);
    });

    expect(screen.getByTestId('lineage-reveal-loading')).toBeInTheDocument();

    await act(async () => {
      resolvers[1](false);
    });

    expect(
      screen.queryByTestId('lineage-reveal-loading')
    ).not.toBeInTheDocument();
  });

  it('excludes synthetic load-more nodes from search options', async () => {
    setStoreState({
      nodes: [
        ...mockedNodes,
        {
          id: 'load-more-1',
          type: EntityLineageNodeType.LOAD_MORE,
          data: {
            node: {
              fullyQualifiedName: 'load-more-synthetic',
              name: 'Load more',
            },
          },
          position: { x: 0, y: 0 },
        },
      ] as typeof mockedNodes,
    });
    render(<LineageSearchSelect />);
    await openDropdown();

    expect(
      screen.queryByTestId('option-load-more-synthetic')
    ).not.toBeInTheDocument();
  });

  it('should not render when platform lineage is enabled', () => {
    setStoreState({ isPlatformLineage: true });

    const { container } = render(<LineageSearchSelect />);

    expect(container).toBeEmptyDOMElement();
  });

  it('should not render when platform view is not None', () => {
    setStoreState({ platformView: LineagePlatformView.Service });

    const { container } = render(<LineageSearchSelect />);

    expect(container).toBeEmptyDOMElement();
  });
});
