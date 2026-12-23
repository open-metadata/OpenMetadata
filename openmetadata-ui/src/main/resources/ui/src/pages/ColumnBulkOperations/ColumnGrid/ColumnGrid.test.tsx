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
  within,
} from '@testing-library/react';
import React from 'react';
import { MemoryRouter } from 'react-router-dom';
import { SelectOption } from '../../../components/common/AsyncSelectList/AsyncSelectList.interface';
import { ColumnGridResponse } from '../../../generated/api/data/columnGridResponse';
import {
  LabelType,
  State,
  TagLabel,
  TagSource,
} from '../../../generated/type/tagLabel';
import { bulkUpdateColumnsAsync, getColumnGrid } from '../../../rest/columnAPI';
import ColumnGrid from './ColumnGrid.component';

jest.mock('../../../rest/columnAPI', () => ({
  getColumnGrid: jest.fn(),
  bulkUpdateColumnsAsync: jest.fn(),
}));

jest.mock('../../../context/WebSocketProvider/WebSocketProvider', () => ({
  useWebSocketConnector: jest.fn(() => ({
    socket: { on: jest.fn(), off: jest.fn() },
  })),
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

const mockOrderKeyOption: SelectOption = {
  label: 'OrderKey',
  value: mockOrderKeyTerm.tagFQN,
  data: mockOrderKeyTerm,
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
          aria-label="description"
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
  '../../../components/common/AsyncSelectList/TreeAsyncSelectList',
  () =>
    jest
      .fn()
      .mockImplementation(
        ({ onChange }: { onChange: (options: SelectOption[]) => void }) => (
          <button
            data-testid="glossary-terms-picker"
            onClick={() => onChange([mockOrderKeyOption])}>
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

const renderGrid = () =>
  render(
    <MemoryRouter>
      <ColumnGrid />
    </MemoryRouter>
  );

const getRowCheckbox = (row: HTMLElement) =>
  row.querySelector('[slot="selection"] input');

const getDisplayNameInput = () =>
  screen.getByTestId('display-name-input').querySelector('input');

const openOrderIdDrawer = () => {
  fireEvent.click(screen.getByRole('button', { name: 'order_id (2)' }));

  return screen.findByDisplayValue(
    '2 label.column-lowercase-plural label.selected-lowercase'
  );
};

describe('ColumnGrid column name click', () => {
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
    await openOrderIdDrawer();
    fireEvent.change(getDisplayNameInput() as Element, {
      target: { value: 'Order' },
    });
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

  it('lets Edit target the checked rows again after a column-name drawer is closed with Escape', async () => {
    mockGetColumnGrid.mockResolvedValue(GRID_WITH_GROUP);

    renderGrid();

    const checkedRow = await screen.findByTestId('column-row-customer_id');
    fireEvent.click(getRowCheckbox(checkedRow) as Element);
    await openOrderIdDrawer();
    fireEvent.keyDown(getDisplayNameInput() as Element, { key: 'Escape' });
    await waitFor(() =>
      expect(screen.queryByTestId('drawer-content')).not.toBeInTheDocument()
    );
    fireEvent.click(screen.getByTestId('edit-button'));

    expect(await screen.findByDisplayValue('customer_id')).toBeInTheDocument();
  });
});
