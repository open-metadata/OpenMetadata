/*
 *  Copyright 2023 Collate.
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
import { CursorType } from '../../../enums/pagination.enum';
import {
  PipelineStatus,
  StatusType,
} from '../../../generated/entity/data/pipeline';
import { usePaging } from '../../../hooks/paging/usePaging';
import {
  getAllPipelineStatuses,
  getPipelineStatus,
} from '../../../rest/pipelineAPI';
import { PagingHandlerParams } from '../../common/NextPrevious/NextPrevious.interface';
import ExecutionsTab from './Execution.component';

jest.mock('./ListView/ListViewTab.component', () =>
  jest
    .fn()
    .mockImplementation(
      ({
        executions,
        handleSearch,
        pagination,
      }: {
        executions?: Array<PipelineStatus>;
        handleSearch: (value: string) => void;
        pagination: { pagingHandler: (data: PagingHandlerParams) => void };
      }) => (
        <div>
          ListViewTab
          <span data-testid="execution-count">{executions?.length ?? 0}</span>
          <button onClick={() => handleSearch('extract')}>search</button>
          <button
            onClick={() =>
              pagination.pagingHandler({
                currentPage: 1,
                cursorType: CursorType.BEFORE,
              })
            }>
            first page
          </button>
        </div>
      )
    )
);

jest.mock('./TreeView/TreeViewTab.component', () =>
  jest
    .fn()
    .mockImplementation(
      ({ executions }: { executions?: Array<PipelineStatus> }) => (
        <div>
          TreeViewTab
          <span data-testid="tree-execution-count">
            {executions?.length ?? 0}
          </span>
        </div>
      )
    )
);

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

jest.mock('../../../utils/date-time/DateTimeUtils', () => ({
  getCurrentMillis: jest.fn().mockReturnValue(2000),
  getEpochMillisForPastDays: jest.fn().mockReturnValue(1000),
}));

jest.mock('../../../rest/pipelineAPI', () => ({
  getAllPipelineStatuses: jest.fn().mockResolvedValue([]),
  getPipelineStatus: jest.fn(),
}));

const mockHandlePagingChange = jest.fn();
const mockHandlePageChange = jest.fn();

jest.mock('../../../hooks/paging/usePaging', () => ({
  usePaging: jest.fn(),
}));

let mockUrlFilters: Record<string, string | null> = {};

jest.mock('../../../hooks/useTableFilters', () => ({
  useTableFilters: (initialFilters: Record<string, string | null>) => {
    const { useCallback, useState } = jest.requireActual('react');
    const [filters, setUrlFilters] = useState({
      ...initialFilters,
      ...mockUrlFilters,
    });
    const setFilters = useCallback(
      (next: Record<string, string | null>) =>
        setUrlFilters((current: Record<string, string | null>) => ({
          ...current,
          ...next,
        })),
      []
    );

    return { filters, setFilters };
  },
}));

const run = (timestamp: number): PipelineStatus => ({
  executionStatus: StatusType.Successful,
  timestamp,
});

const page = (data: PipelineStatus[], total: number) => ({
  data,
  paging: { before: 'newest', after: 'oldest', total },
});

const mockPaging = (
  currentPage = 1,
  pagingCursor: Record<string, string | undefined> = { currentPage: '1' }
) =>
  (usePaging as jest.Mock).mockReturnValue({
    currentPage,
    pageSize: 15,
    paging: { total: 0 },
    pagingCursor,
    showPagination: true,
    handlePagingChange: mockHandlePagingChange,
    handlePageChange: mockHandlePageChange,
    handlePageSizeChange: jest.fn(),
  });

jest.mock('../../common/SearchBarComponent/SearchBar.component', () =>
  jest.fn().mockImplementation(() => <div>Searchbar</div>)
);

const mockProps = {
  pipelineFQN: 'pipelineFQN',
  tasks: [],
};

const pageQuery = (extra: Record<string, unknown> = {}) => ({
  startTs: 1000,
  endTs: 2000,
  limit: 15,
  search: undefined,
  taskStatus: undefined,
  ...extra,
});

describe('Test Execution Component', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockUrlFilters = {};
    mockPaging();
    (getPipelineStatus as jest.Mock).mockResolvedValue(page([], 0));
  });

  it('Should read one page of the range for the list', async () => {
    (getPipelineStatus as jest.Mock).mockResolvedValueOnce(
      page([run(3), run(2)], 40)
    );

    render(<ExecutionsTab {...mockProps} />);

    await waitFor(() =>
      expect(screen.getByTestId('execution-count')).toHaveTextContent('2')
    );

    expect(getPipelineStatus).toHaveBeenCalledWith(
      'pipelineFQN',
      pageQuery(),
      expect.any(AbortSignal)
    );
    expect(getAllPipelineStatuses).not.toHaveBeenCalled();
    expect(mockHandlePagingChange).toHaveBeenCalledWith({
      before: 'newest',
      after: 'oldest',
      total: 40,
    });
  });

  it('Should read the page with the filters the URL carries', async () => {
    mockUrlFilters = { search: 'extract', taskStatus: 'Failed' };

    render(<ExecutionsTab {...mockProps} />);

    await waitFor(() =>
      expect(getPipelineStatus).toHaveBeenCalledWith(
        'pipelineFQN',
        pageQuery({ search: 'extract', taskStatus: 'Failed' }),
        expect.any(AbortSignal)
      )
    );

    expect(screen.getByTestId('status-button')).toHaveTextContent('Failed');
  });

  it('Should read the page the URL cursor points at', async () => {
    mockPaging(3, {
      cursorType: CursorType.AFTER,
      cursorValue: 'cursor',
      currentPage: '3',
    });
    (getPipelineStatus as jest.Mock).mockResolvedValueOnce(page([run(1)], 31));

    render(<ExecutionsTab {...mockProps} />);

    await waitFor(() =>
      expect(mockHandlePagingChange).toHaveBeenCalledWith({
        before: 'newest',
        after: 'oldest',
        total: 31,
      })
    );

    expect(getPipelineStatus).toHaveBeenCalledWith(
      'pipelineFQN',
      pageQuery({ after: 'cursor' }),
      expect.any(AbortSignal)
    );
  });

  it('Should wait for the URL cursor to follow a page reset', () => {
    mockPaging(1, { currentPage: '3', cursorValue: 'stale' });

    render(<ExecutionsTab {...mockProps} />);

    expect(getPipelineStatus).not.toHaveBeenCalled();
  });

  it('Should go back to the first page when a later page has no cursor', () => {
    mockPaging(3, { currentPage: '3' });

    render(<ExecutionsTab {...mockProps} />);

    expect(getPipelineStatus).not.toHaveBeenCalled();
    expect(mockHandlePageChange).toHaveBeenCalledWith(1, {
      cursorType: null,
      cursorValue: undefined,
    });
  });

  it('Should ignore a URL status that is not a menu option', async () => {
    mockUrlFilters = { taskStatus: 'constructor' };

    render(<ExecutionsTab {...mockProps} />);

    await waitFor(() =>
      expect(getPipelineStatus).toHaveBeenCalledWith(
        'pipelineFQN',
        pageQuery(),
        expect.any(AbortSignal)
      )
    );

    expect(screen.getByTestId('status-button')).toHaveTextContent(
      'label.status'
    );
  });

  it('Should drop a cursor the URL carries on the first page', () => {
    mockPaging(1, {
      cursorType: CursorType.BEFORE,
      cursorValue: 'stale',
      currentPage: '1',
    });

    render(<ExecutionsTab {...mockProps} />);

    expect(getPipelineStatus).not.toHaveBeenCalled();
    expect(mockHandlePageChange).toHaveBeenCalledWith(1, {
      cursorType: null,
      cursorValue: undefined,
    });
  });

  it('Should go back to the first page without a cursor', async () => {
    render(<ExecutionsTab {...mockProps} />);

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'first page' }));
    });

    expect(mockHandlePageChange).toHaveBeenCalledWith(1, {
      cursorType: null,
      cursorValue: undefined,
    });
  });

  it('Should not show one view the runs the other view read', async () => {
    (getPipelineStatus as jest.Mock).mockResolvedValueOnce(
      page([run(2), run(1)], 2)
    );
    (getAllPipelineStatuses as jest.Mock).mockReturnValueOnce(
      new Promise(() => undefined)
    );

    render(<ExecutionsTab {...mockProps} />);

    await waitFor(() =>
      expect(screen.getByTestId('execution-count')).toHaveTextContent('2')
    );

    await act(async () => {
      fireEvent.click(screen.getByRole('radio', { name: 'Tree' }));
    });

    expect(screen.getByTestId('tree-execution-count')).toHaveTextContent('0');
  });

  it('Should keep the newest read when a superseded one resolves last', async () => {
    let resolveSuperseded:
      | ((response: ReturnType<typeof page>) => void)
      | undefined;
    (getPipelineStatus as jest.Mock)
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveSuperseded = resolve;
          })
      )
      .mockResolvedValueOnce(page([run(1)], 1));

    const { rerender } = render(<ExecutionsTab {...mockProps} />);
    rerender(<ExecutionsTab {...mockProps} pipelineFQN="otherPipelineFQN" />);

    await waitFor(() =>
      expect(screen.getByTestId('execution-count')).toHaveTextContent('1')
    );

    await act(async () => {
      resolveSuperseded?.(page([run(2), run(3)], 2));
    });

    expect(screen.getByTestId('execution-count')).toHaveTextContent('1');
    expect(mockHandlePagingChange).toHaveBeenCalledTimes(1);
    expect((getPipelineStatus as jest.Mock).mock.calls[0][2].aborted).toBe(
      true
    );
  });

  it('Should filter task statuses on the server and go back to the first page', async () => {
    render(<ExecutionsTab {...mockProps} />);

    await act(async () => {
      fireEvent.click(screen.getByTestId('status-button'));
    });
    await act(async () => {
      fireEvent.click(
        await screen.findByRole('menuitemradio', { name: 'Failed' })
      );
    });

    expect(getPipelineStatus).toHaveBeenLastCalledWith(
      'pipelineFQN',
      pageQuery({ taskStatus: StatusType.Failed }),
      expect.any(AbortSignal)
    );
    expect(mockHandlePageChange).toHaveBeenCalledWith(1, {
      cursorType: null,
      cursorValue: undefined,
    });
  });

  it('Should search task names on the server and go back to the first page', async () => {
    render(<ExecutionsTab {...mockProps} />);

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'search' }));
    });

    expect(getPipelineStatus).toHaveBeenLastCalledWith(
      'pipelineFQN',
      pageQuery({ search: 'extract' }),
      expect.any(AbortSignal)
    );
    expect(mockHandlePageChange).toHaveBeenCalledWith(1, {
      cursorType: null,
      cursorValue: undefined,
    });
  });

  it('Should read the whole range for the tree', async () => {
    render(<ExecutionsTab {...mockProps} />);

    await act(async () => {
      fireEvent.click(screen.getByRole('radio', { name: 'Tree' }));
    });

    expect(getAllPipelineStatuses).toHaveBeenCalledWith(
      'pipelineFQN',
      { endTs: 2000, startTs: 1000 },
      expect.any(AbortSignal)
    );
    expect(getPipelineStatus).toHaveBeenCalledTimes(1);
  });

  it('Should render component properly', async () => {
    render(<ExecutionsTab {...mockProps} />);

    expect(screen.getByTestId('execution-tab')).toBeInTheDocument();
    expect(screen.getByTestId('radio-switch')).toBeInTheDocument();
    expect(screen.getByTestId('status-button')).toHaveTextContent(
      'label.status'
    );
    expect(screen.getByTestId('status-button')).toHaveClass(
      'tw:after:outline-primary'
    );
    expect(screen.getByTestId('data-range-picker')).toBeInTheDocument();
  });

  it('Should render ListViewTab component', async () => {
    render(<ExecutionsTab {...mockProps} />);

    expect(screen.getByText('ListViewTab')).toBeInTheDocument();
  });

  it('Should render TreeViewTab component on tabView change', async () => {
    render(<ExecutionsTab {...mockProps} />);

    expect(screen.getByText('ListViewTab')).toBeInTheDocument();

    const treeRadioButton = screen.getByRole('radio', { name: 'Tree' });

    act(() => {
      fireEvent.click(treeRadioButton);
    });

    expect(treeRadioButton).toBeChecked();
    expect(screen.getByRole('radio', { name: 'List' })).not.toBeChecked();
    expect(screen.getByText('TreeViewTab')).toBeInTheDocument();
  });

  it('Should render data picker button only on Tree View Tab', async () => {
    render(<ExecutionsTab {...mockProps} />);

    expect(screen.getByText('ListViewTab')).toBeInTheDocument();

    expect(screen.getByTestId('data-range-picker')).toBeInTheDocument();

    const treeRadioButton = screen.getByRole('radio', { name: 'Tree' });

    act(() => {
      fireEvent.click(treeRadioButton);
    });

    expect(screen.getByText('TreeViewTab')).toBeInTheDocument();

    expect(screen.queryByTestId('data-range-picker')).not.toBeInTheDocument();
  });

  it('Should show the picked status and highlight the trigger', async () => {
    render(<ExecutionsTab {...mockProps} />);

    await act(async () => {
      fireEvent.click(screen.getByTestId('status-button'));
    });
    await act(async () => {
      fireEvent.click(
        await screen.findByRole('menuitemradio', { name: 'Failed' })
      );
    });

    const trigger = screen.getByTestId('status-button');

    expect(trigger).toHaveTextContent('Failed');
    expect(trigger).toHaveClass(
      'tw:text-fg-brand-primary',
      'tw:after:outline-brand'
    );
  });
});
