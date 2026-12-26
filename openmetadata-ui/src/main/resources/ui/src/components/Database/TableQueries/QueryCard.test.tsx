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

import {
  findByTestId,
  findByText,
  fireEvent,
  render,
  screen,
} from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { act } from 'react-test-renderer';
import { Query } from '../../../generated/entity/data/query';
import { EntityReference } from '../../../generated/type/entityReference';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import { SchemaEditorProps } from '../SchemaEditor/SchemaEditor.interface';
import QueryCard from './QueryCard';
import { QueryCardExtraOptionProps } from './QueryCardExtraOption/QueryCardExtraOption.interface';
import {
  QueryCardProp,
  QueryUsedByOtherTableProps,
} from './TableQueries.interface';

const mockQueryData = {
  query: `SELECT
order_month,
order_day,
COUNT(DISTINCT order_id) AS num_orders,
COUNT(book_id) AS num_books,
SUM(price) AS total_price,
SUM(COUNT(book_id)) OVER (
  PARTITION BY order_month
  ORDER BY order_day
) AS running_total_num_books,
LAG(COUNT(book_id), 7) OVER (ORDER BY order_day) AS prev_books
FROM (
  SELECT
  DATE_FORMAT(co.order_date, '%Y-%m') AS order_month,
  DATE_FORMAT(co.order_date, '%Y-%m-%d') AS order_day,
  co.order_id,
  ol.book_id,
  ol.price
  FROM cust_order co
  INNER JOIN order_line ol ON co.order_id = ol.order_id
) sub
GROUP BY order_month, order_day
ORDER BY order_day ASC;`,
  duration: 0.309,
  users: [
    {
      id: 'd4785e53-bbdb-4dbd-b368-009fdb50c2c6',
      type: 'user',
      name: 'aaron_johnson0',
      displayName: 'Aaron Johnson',
      href: 'http://localhost:8585/api/v1/users/d4785e53-bbdb-4dbd-b368-009fdb50c2c6',
    },
  ],
  checksum: '0232b0368458aadb29230ccc531462c9',
} as Query;

const mockQueryUsedIn: EntityReference[] = [
  {
    id: '6bd26d1a-777c-407d-bede-fada48f31390',
    type: 'table',
    name: 'dim_api_client',
    fullyQualifiedName: 'sample_data.ecommerce_db.shopify.dim_api_client',
  },
  {
    id: '9021248e-fa10-4549-b4ed-d41b116ca4c7',
    type: 'table',
    name: 'dim_product_variant',
    fullyQualifiedName: 'sample_data.ecommerce_db.shopify.dim_product_variant',
  },
];
const mockQueryWithUsedIn = {
  ...mockQueryData,
  queryUsedIn: mockQueryUsedIn,
} as Query;

const mockSchemaEditor = jest
  .fn()
  .mockImplementation(() => <p>SchemaEditor</p>);
const mockQueryCardExtraOption = jest
  .fn()
  .mockImplementation(() => <>QueryCardExtraOption</>);
const mockQueryUsedByOtherTable = jest
  .fn()
  .mockImplementation(() => <>QueryUsedByOtherTable</>);

jest.mock(
  '../SchemaEditor/SchemaEditor',
  () => (props: SchemaEditorProps) => mockSchemaEditor(props)
);
jest.mock(
  './QueryCardExtraOption/QueryCardExtraOption.component',
  () => (props: QueryCardExtraOptionProps) => mockQueryCardExtraOption(props)
);
jest.mock(
  './QueryUsedByOtherTable/QueryUsedByOtherTable.component',
  () => (props: QueryUsedByOtherTableProps) => mockQueryUsedByOtherTable(props)
);
const mockOnCopyToClipBoard = jest.fn();
jest.mock('../../../hooks/useClipBoard', () => ({
  ...jest.requireActual('../../../hooks/useClipBoard'),
  useClipboard: jest
    .fn()
    .mockImplementation(() => ({ onCopyToClipBoard: mockOnCopyToClipBoard })),
}));

const mockProps: QueryCardProp = {
  query: mockQueryData,
  permission: DEFAULT_ENTITY_PERMISSION,
  onQuerySelection: jest.fn(),
  onQueryUpdate: jest.fn(),
  onUpdateVote: jest.fn(),
  isExpanded: false,
  afterDeleteAction: jest.fn(),
};

describe('Test QueryCard Component', () => {
  it('Check if QueryCard has all child elements', async () => {
    const { container } = render(<QueryCard {...mockProps} />, {
      wrapper: MemoryRouter,
    });

    const query = await findByText(container, /SchemaEditor/i);
    const queryCardExtraOption = await findByText(
      container,
      'QueryCardExtraOption'
    );
    const queryUsedByOtherTable = await findByText(
      container,
      'QueryUsedByOtherTable'
    );

    const expandButton = await findByTestId(
      container,
      'query-entity-expand-button'
    );

    expect(queryUsedByOtherTable).toBeInTheDocument();
    expect(query).toBeInTheDocument();
    expect(queryCardExtraOption).toBeInTheDocument();
    expect(expandButton).toBeInTheDocument();
  });

  it('names the query when it has a display name', async () => {
    render(
      <QueryCard
        {...mockProps}
        query={{ ...mockQueryData, displayName: 'Monthly ATM fee revenue' }}
      />,
      { wrapper: MemoryRouter }
    );

    expect(await screen.findByTestId('query-display-name')).toHaveTextContent(
      'Monthly ATM fee revenue'
    );
  });

  it('Copy button should work', async () => {
    render(<QueryCard {...mockProps} />, {
      wrapper: MemoryRouter,
    });

    const copyBtn = await screen.findByTestId('query-entity-copy-button');

    await act(async () => {
      fireEvent.click(copyBtn);
    });

    expect(mockOnCopyToClipBoard).toHaveBeenCalled();
  });

  it('should show a long query duration in hours and minutes', async () => {
    render(
      <QueryCard
        {...mockProps}
        query={{ ...mockQueryData, duration: 9_936_000 }}
      />,
      { wrapper: MemoryRouter }
    );

    expect(
      await screen.findByText('label.runs-for 2h 45m')
    ).toBeInTheDocument();
  });

  it('should show sub-minute query durations in seconds', async () => {
    render(
      <QueryCard
        {...mockProps}
        query={{ ...mockQueryData, duration: 4_050 }}
      />,
      { wrapper: MemoryRouter }
    );

    expect(await screen.findByText('label.runs-for 4.1s')).toBeInTheDocument();
  });

  it('Cancel exits edit mode', async () => {
    render(<QueryCard {...mockProps} query={mockQueryWithUsedIn} />, {
      wrapper: MemoryRouter,
    });

    act(() => {
      mockQueryCardExtraOption.mock.calls[0][0].onEditClick(true);
    });

    expect(await screen.findByTestId('save-query-btn')).toBeInTheDocument();
    expect(await screen.findByTestId('cancel-query-btn')).toBeInTheDocument();

    const cancelBtn = await screen.findByTestId('cancel-query-btn');
    await act(async () => {
      fireEvent.click(cancelBtn);
    });

    expect(screen.queryByTestId('save-query-btn')).not.toBeInTheDocument();
    expect(screen.queryByTestId('cancel-query-btn')).not.toBeInTheDocument();
  });

  it('Saving after editing the "Query used in" picker commits the picked tables', async () => {
    const onQueryUpdate = jest.fn().mockResolvedValue(undefined);
    render(
      <QueryCard
        {...mockProps}
        query={mockQueryWithUsedIn}
        onQueryUpdate={onQueryUpdate}
      />,
      { wrapper: MemoryRouter }
    );

    // Enter edit mode and pick a different set of tables in the picker.
    act(() => {
      mockQueryCardExtraOption.mock.calls[0][0].onEditClick(true);
    });
    const newPick: EntityReference[] = [
      {
        id: 'new-table',
        type: 'table',
        name: 'orders',
        fullyQualifiedName: 'sample_data.ecommerce_db.shopify.orders',
      },
    ];
    act(() => {
      mockQueryUsedByOtherTable.mock.calls[
        mockQueryUsedByOtherTable.mock.calls.length - 1
      ][0].onChange(newPick);
    });

    const saveBtn = await screen.findByTestId('save-query-btn');
    await act(async () => {
      fireEvent.click(saveBtn);
    });

    expect(onQueryUpdate).toHaveBeenCalledTimes(1);
    expect(onQueryUpdate.mock.calls[0][0].queryUsedIn).toEqual(newPick);
  });

  it('Cancel discards picker edits so a later save does not commit them', async () => {
    const onQueryUpdate = jest.fn().mockResolvedValue(undefined);
    render(
      <QueryCard
        {...mockProps}
        query={mockQueryWithUsedIn}
        onQueryUpdate={onQueryUpdate}
      />,
      { wrapper: MemoryRouter }
    );

    // Enter edit mode and reduce the "Query used in" selection to one table.
    act(() => {
      mockQueryCardExtraOption.mock.calls[0][0].onEditClick(true);
    });
    const cancelledPick = mockQueryUsedIn.slice(0, 1);
    act(() => {
      mockQueryUsedByOtherTable.mock.calls[
        mockQueryUsedByOtherTable.mock.calls.length - 1
      ][0].onChange(cancelledPick);
    });

    // Cancel — the picker draft must be discarded, not retained.
    const cancelBtn = await screen.findByTestId('cancel-query-btn');
    await act(async () => {
      fireEvent.click(cancelBtn);
    });

    // Re-enter edit mode and edit ONLY the SQL (do not touch the picker).
    act(() => {
      mockQueryCardExtraOption.mock.calls[
        mockQueryCardExtraOption.mock.calls.length - 1
      ][0].onEditClick(true);
    });
    act(() => {
      mockSchemaEditor.mock.calls[
        mockSchemaEditor.mock.calls.length - 1
      ][0].onChange('SELECT 1; -- unrelated sql tweak');
    });

    // Save the SQL-only edit.
    const saveBtn = await screen.findByTestId('save-query-btn');
    await act(async () => {
      fireEvent.click(saveBtn);
    });

    // The save must carry the saved tables, not the cancelled pick.
    expect(onQueryUpdate).toHaveBeenCalledTimes(1);
    expect(onQueryUpdate.mock.calls[0][0].queryUsedIn).toEqual(mockQueryUsedIn);
  });
});
