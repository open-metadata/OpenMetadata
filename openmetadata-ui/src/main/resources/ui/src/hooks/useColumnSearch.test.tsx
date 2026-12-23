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
import { act, renderHook } from '@testing-library/react';
import { ReactNode, useState } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { Column, DataType } from '../generated/entity/data/table';
import { useColumnSearch } from './useColumnSearch';

const COLUMNS: Column[] = [
  {
    name: 'event_id',
    dataType: DataType.Bigint,
    fullyQualifiedName: 'svc.events.event_id',
    description: 'Unique ID of the event',
  },
  {
    name: 'customer',
    dataType: DataType.Struct,
    fullyQualifiedName: 'svc.events.customer',
    children: [
      {
        name: 'address',
        dataType: DataType.Struct,
        fullyQualifiedName: 'svc.events.customer.address',
        children: [
          {
            name: 'city',
            dataType: DataType.Varchar,
            fullyQualifiedName: 'svc.events.customer.address.city',
            description: 'Where the customer lives',
          },
        ],
      },
    ],
  },
];

const renderSearch = (url = '/') =>
  renderHook(
    () => {
      const [expandedRowKeys, setExpandedRowKeys] = useState<string[]>([
        'svc.events.already_open',
      ]);

      return {
        expandedRowKeys,
        ...useColumnSearch(COLUMNS, setExpandedRowKeys),
      };
    },
    {
      wrapper: ({ children }: { children: ReactNode }) => (
        <MemoryRouter initialEntries={[url]}>{children}</MemoryRouter>
      ),
    }
  );

describe('useColumnSearch', () => {
  it('returns every row when the URL has no search', () => {
    const { result } = renderSearch();

    expect(result.current.searchedData).toBe(COLUMNS);
    expect(result.current.searchProps.searchValue).toBe('');
  });

  it('filters by the search kept in the URL', () => {
    const { result } = renderSearch('/?columnSearch=unique');

    expect(result.current.searchedData.map((c) => c.name)).toEqual([
      'event_id',
    ]);
    expect(result.current.searchProps.searchValue).toBe('unique');
  });

  it('keeps the parents of a nested match and expands them on top of the open rows', () => {
    const { result } = renderSearch();

    act(() => result.current.searchProps.onSearch('city'));

    const [customer] = result.current.searchedData;

    expect(result.current.searchedData).toHaveLength(1);
    expect(customer.name).toBe('customer');
    expect(customer.children?.[0].name).toBe('address');
    expect(customer.children?.[0].children?.map((c) => c.name)).toEqual([
      'city',
    ]);
    expect(result.current.expandedRowKeys).toEqual([
      'svc.events.already_open',
      'svc.events.customer',
      'svc.events.customer.address',
    ]);
  });

  it('restores every row when the search is cleared', () => {
    const { result } = renderSearch('/?columnSearch=city');

    expect(result.current.searchedData).toHaveLength(1);

    act(() => result.current.searchProps.onSearch(''));

    expect(result.current.searchedData).toBe(COLUMNS);
    expect(result.current.searchProps.searchValue).toBe('');
  });
});
