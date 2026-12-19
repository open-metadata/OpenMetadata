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
import { act, fireEvent, render, screen, within } from '@testing-library/react';
import React from 'react';
import { MemoryRouter } from 'react-router-dom';
import { SOCKET_EVENTS } from '../../../constants/constants';
import { ColumnGridResponse } from '../../../generated/api/data/columnGridResponse';
import {
  LabelType,
  State,
  TagLabel,
  TagSource,
} from '../../../generated/type/tagLabel';
import {
  bulkUpdateColumnsAsync,
  CSVImportResponse,
  getColumnGrid,
} from '../../../rest/columnAPI';
import { showSuccessToast } from '../../../utils/ToastUtils';
import ColumnGrid from './ColumnGrid.component';
import { MAX_EARLY_SOCKET_MESSAGES } from './constants/ColumnGrid.constants';

jest.mock('../../../rest/columnAPI', () => ({
  getColumnGrid: jest.fn(),
  bulkUpdateColumnsAsync: jest.fn(),
}));

const socketHandlers: Record<string, (message: string) => void> = {};
const mockSocket = {
  on: (event: string, handler: (message: string) => void) => {
    socketHandlers[event] = handler;
  },
  off: jest.fn(),
};

jest.mock('../../../context/WebSocketProvider/WebSocketProvider', () => ({
  useWebSocketConnector: jest.fn(() => ({ socket: mockSocket })),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

const mockOrderKeyTerm: TagLabel = {
  tagFQN: 'Glossary.OrderKey',
  source: TagSource.Glossary,
  labelType: LabelType.Manual,
  state: State.Confirmed,
};

// The block editor and the glossary picker cannot be typed into in jsdom.
jest.mock('../../../components/common/RichTextEditor/RichTextEditor', () =>
  React.forwardRef(
    (
      {
        initialValue,
        onTextChange,
      }: { initialValue?: string; onTextChange?: () => void },
      ref: React.Ref<unknown>
    ) => {
      const inputRef = React.useRef<HTMLTextAreaElement>(null);
      React.useImperativeHandle(ref, () => ({
        getEditorContent: () => inputRef.current?.value ?? '',
      }));

      return (
        <textarea
          data-testid="description-editor"
          defaultValue={initialValue}
          ref={inputRef}
          onChange={() => onTextChange?.()}
        />
      );
    }
  )
);

jest.mock(
  '../../../components/common/GlossaryTermPicker/GlossaryTermPicker',
  () =>
    jest
      .fn()
      .mockImplementation(
        ({ onChange }: { onChange: (terms: TagLabel[]) => void }) => (
          <button
            data-testid="glossary-terms-picker"
            onClick={() => onChange([mockOrderKeyTerm])}>
            glossary
          </button>
        )
      )
);

const mockGetColumnGrid = getColumnGrid as jest.MockedFunction<
  typeof getColumnGrid
>;
const mockBulkUpdateColumnsAsync =
  bulkUpdateColumnsAsync as jest.MockedFunction<typeof bulkUpdateColumnsAsync>;

const GRID_RESPONSE: ColumnGridResponse = {
  columns: [
    {
      columnName: 'customer_id',
      hasVariations: false,
      totalOccurrences: 1,
      groups: [
        {
          groupId: 'customer_id-group',
          dataType: 'INT',
          occurrenceCount: 1,
          occurrences: [
            {
              columnFQN: 'svc.db.schema.orders.customer_id',
              entityFQN: 'svc.db.schema.orders',
              entityType: 'table',
            },
          ],
        },
      ],
    },
  ],
  totalOccurrences: 1,
  totalUniqueColumns: 1,
};

const deferred = <T,>() => {
  let resolve: (value: T) => void = () => undefined;
  const promise = new Promise<T>((res) => {
    resolve = res;
  });

  return { promise, resolve };
};

const renderGrid = () =>
  render(
    <MemoryRouter>
      <ColumnGrid />
    </MemoryRouter>
  );

describe('ColumnGrid loading and empty states', () => {
  it('overlays the loader on a mounted table while the grid request is in flight', async () => {
    const request = deferred<ColumnGridResponse>();
    mockGetColumnGrid.mockReturnValue(request.promise);

    renderGrid();

    expect(await screen.findByTestId('column-grid-loader')).toBeInTheDocument();
    expect(screen.getByTestId('table-view-container')).toBeInTheDocument();
    expect(
      screen.queryByTestId('column-grid-empty-placeholder')
    ).not.toBeInTheDocument();

    await act(async () => {
      request.resolve(GRID_RESPONSE);
    });

    expect(screen.queryByTestId('column-grid-loader')).not.toBeInTheDocument();
    expect(screen.getByTestId('table-view-container')).toHaveTextContent(
      'customer_id'
    );
  });

  it('shows the empty placeholder instead of the table when the grid has no columns', async () => {
    mockGetColumnGrid.mockResolvedValue({
      columns: [],
      totalOccurrences: 0,
      totalUniqueColumns: 0,
    });

    renderGrid();

    expect(
      await screen.findByTestId('column-grid-empty-placeholder')
    ).toBeInTheDocument();
    expect(
      screen.queryByTestId('table-view-container')
    ).not.toBeInTheDocument();
  });
});

describe('ColumnGrid bulk update', () => {
  const submitBulkUpdate = async () => {
    mockGetColumnGrid.mockResolvedValue(GRID_RESPONSE);
    const updateRequest = deferred<CSVImportResponse>();
    mockBulkUpdateColumnsAsync.mockReturnValue(updateRequest.promise);

    renderGrid();

    const row = await screen.findByTestId('column-row-customer_id');
    fireEvent.click(row.querySelector('[slot="selection"] input') as Element);
    fireEvent.click(screen.getByTestId('edit-button'));
    fireEvent.change(
      screen
        .getByTestId('display-name-input')
        .querySelector('input') as Element,
      { target: { value: 'Customer' } }
    );
    fireEvent.click(screen.getByRole('button', { name: 'label.update' }));

    return updateRequest;
  };

  const emitSocketMessage = (jobId: string, status: string) =>
    socketHandlers[SOCKET_EVENTS.BULK_ASSETS_CHANNEL](
      JSON.stringify({ jobId, status })
    );

  beforeEach(() => {
    jest.mocked(showSuccessToast).mockClear();
  });

  it('shows the success toast when the job completes before the update request returns', async () => {
    const updateRequest = await submitBulkUpdate();

    await act(async () => {
      emitSocketMessage('job-1', 'COMPLETED');
      updateRequest.resolve({ jobId: 'job-1', message: '' });
    });

    expect(showSuccessToast).toHaveBeenCalledWith(
      'server.bulk-update-initiated'
    );
  });

  it('keeps an early completion when another job floods the buffer', async () => {
    const updateRequest = await submitBulkUpdate();

    await act(async () => {
      emitSocketMessage('job-1', 'COMPLETED');
      for (let i = 0; i < MAX_EARLY_SOCKET_MESSAGES; i++) {
        emitSocketMessage('job-2', 'IN_PROGRESS');
      }
      updateRequest.resolve({ jobId: 'job-1', message: '' });
    });

    expect(showSuccessToast).toHaveBeenCalledWith(
      'server.bulk-update-initiated'
    );
  });
});

describe('ColumnGrid column name click', () => {
  const GRID_WITH_GROUP: ColumnGridResponse = {
    columns: [
      ...GRID_RESPONSE.columns,
      {
        columnName: 'order_id',
        hasVariations: false,
        totalOccurrences: 2,
        groups: [
          {
            groupId: 'order_id-group',
            dataType: 'INT',
            occurrenceCount: 2,
            occurrences: [
              {
                columnFQN: 'svc.db.schema.orders.order_id',
                entityFQN: 'svc.db.schema.orders',
                entityType: 'table',
              },
              {
                columnFQN: 'svc.db.schema.payments.order_id',
                entityFQN: 'svc.db.schema.payments',
                entityType: 'table',
              },
            ],
          },
        ],
      },
    ],
    totalOccurrences: 3,
    totalUniqueColumns: 2,
  };

  const getRowCheckbox = (row: HTMLElement) =>
    row.querySelector('[slot="selection"] input');

  it('opens the edit drawer for the clicked column without checking its row', async () => {
    mockGetColumnGrid.mockResolvedValue(GRID_RESPONSE);

    renderGrid();

    const row = await screen.findByTestId('column-row-customer_id');
    fireEvent.click(within(row).getByRole('button', { name: 'customer_id' }));

    expect(await screen.findByTestId('drawer-content')).toBeInTheDocument();
    expect(
      screen.getByTestId('column-name-input').querySelector('input')
    ).toHaveValue('customer_id');
    expect(getRowCheckbox(row)).not.toBeChecked();
    expect(screen.getByTestId('edit-button-disabled')).toBeInTheDocument();
  });

  it('sends every drawer edit to the clicked group only and keeps the checked rows checked', async () => {
    mockGetColumnGrid.mockResolvedValue(GRID_WITH_GROUP);
    mockBulkUpdateColumnsAsync.mockResolvedValue({
      jobId: 'job-1',
      message: '',
    });

    renderGrid();

    const checkedRow = await screen.findByTestId('column-row-customer_id');
    fireEvent.click(getRowCheckbox(checkedRow) as Element);
    const groupRow = screen.getByTestId('column-row-order_id');
    fireEvent.click(
      within(groupRow).getByRole('button', { name: 'order_id (2)' })
    );

    expect(
      await screen.findByDisplayValue(
        '2 label.column-lowercase-plural label.selected-lowercase'
      )
    ).toBeInTheDocument();

    fireEvent.change(
      screen
        .getByTestId('display-name-input')
        .querySelector('input') as Element,
      { target: { value: 'Order' } }
    );
    fireEvent.change(screen.getByTestId('description-editor'), {
      target: { value: 'Order key' },
    });
    fireEvent.click(screen.getByTestId('glossary-terms-picker'));
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'label.update' }));
    });

    expect(mockBulkUpdateColumnsAsync).toHaveBeenCalledWith({
      columnUpdates: [
        {
          columnFQN: 'svc.db.schema.orders.order_id',
          entityType: 'table',
          displayName: 'Order',
          description: 'Order key',
          tags: [mockOrderKeyTerm],
        },
        {
          columnFQN: 'svc.db.schema.payments.order_id',
          entityType: 'table',
          displayName: 'Order',
          description: 'Order key',
          tags: [mockOrderKeyTerm],
        },
      ],
    });
    expect(getRowCheckbox(checkedRow)).toBeChecked();

    const orderIdRows = screen.getAllByTestId('column-row-order_id');

    expect(orderIdRows).toHaveLength(3);

    orderIdRows.forEach((row) => expect(getRowCheckbox(row)).not.toBeChecked());
  });

  it('drops a cancelled column-name edit and lets Edit target the checked rows again', async () => {
    mockGetColumnGrid.mockResolvedValue(GRID_WITH_GROUP);

    renderGrid();

    const getDisplayNameInput = () =>
      screen.getByTestId('display-name-input').querySelector('input');
    const openOrderIdDrawer = () => {
      fireEvent.click(screen.getByRole('button', { name: 'order_id (2)' }));

      return screen.findByDisplayValue(
        '2 label.column-lowercase-plural label.selected-lowercase'
      );
    };

    const checkedRow = await screen.findByTestId('column-row-customer_id');
    fireEvent.click(getRowCheckbox(checkedRow) as Element);
    await openOrderIdDrawer();
    fireEvent.change(getDisplayNameInput() as Element, {
      target: { value: 'Order' },
    });
    fireEvent.change(screen.getByTestId('description-editor'), {
      target: { value: 'Order key' },
    });
    fireEvent.click(screen.getByTestId('cancel-btn'));
    fireEvent.click(screen.getByTestId('edit-button'));

    expect(await screen.findByDisplayValue('customer_id')).toBeInTheDocument();
    expect(getDisplayNameInput()).toHaveValue('');
    expect(screen.getByTestId('description-editor')).toHaveValue('');

    fireEvent.click(screen.getByTestId('cancel-btn'));
    await openOrderIdDrawer();

    expect(getDisplayNameInput()).toHaveValue('');
  });

  it('counts every occurrence when the header select-all opens the edit drawer', async () => {
    // One name in two tables, plus two names that occur once: 4 columns.
    mockGetColumnGrid.mockResolvedValue({
      columns: [
        ...GRID_WITH_GROUP.columns,
        {
          columnName: 'amount',
          hasVariations: false,
          totalOccurrences: 1,
          groups: [
            {
              groupId: 'amount-group',
              dataType: 'INT',
              occurrenceCount: 1,
              occurrences: [
                {
                  columnFQN: 'svc.db.schema.invoices.amount',
                  entityFQN: 'svc.db.schema.invoices',
                  entityType: 'table',
                },
              ],
            },
          ],
        },
      ],
      totalOccurrences: 4,
      totalUniqueColumns: 3,
    });

    renderGrid();

    await screen.findByTestId('column-row-amount');
    fireEvent.click(
      document.querySelector('thead [slot="selection"] input') as Element
    );
    fireEvent.click(screen.getByTestId('edit-button'));

    expect(
      await screen.findByDisplayValue(
        '4 label.column-lowercase-plural label.selected-lowercase'
      )
    ).toBeInTheDocument();
  });
});
