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

import { TreeSelectDataFetcher } from '@openmetadata/ui-core-components';
import { fireEvent, render, screen } from '@testing-library/react';
import { SearchIndex } from '../../../enums/search.enum';
import { searchQuery } from '../../../rest/searchAPI';
import { escapeESReservedCharacters } from '../../../utils/StringUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import ContextLinkPicker from './ContextLinkPicker';

type Item = { id: string; name: string };

let mockFetchData: TreeSelectDataFetcher<Item>;

jest.mock('@openmetadata/ui-core-components', () => ({
  ...jest.requireActual('@openmetadata/ui-core-components'),
  TreeSelect: ({
    fetchData,
    onChange,
    renderTrigger,
  }: {
    fetchData: TreeSelectDataFetcher<Item>;
    onChange: (nodes: { id: string }[]) => void;
    renderTrigger: (props: { toggle: () => void }) => React.ReactNode;
  }) => {
    mockFetchData = fetchData;

    return (
      <>
        {renderTrigger({ toggle: jest.fn() })}
        <button
          data-testid="pick"
          onClick={() => onChange([{ id: 'a' }, { id: 'b' }])}
        />
      </>
    );
  },
}));

jest.mock('../../../rest/searchAPI', () => ({ searchQuery: jest.fn() }));

jest.mock('../../../utils/ToastUtils', () => ({ showErrorToast: jest.fn() }));

const toNode = (item: Item) => ({
  id: item.id,
  label: item.name,
  value: item.id,
  data: item,
});

const renderPicker = (value: ReturnType<typeof toNode>[] = []) => {
  const onChange = jest.fn().mockResolvedValue(undefined);
  render(
    <ContextLinkPicker<Item>
      dataTestId="document-picker"
      entityLabel="Documents"
      popoverClassName="document-picker-popover"
      searchIndex={SearchIndex.DRIVE_FILE}
      toNode={toNode}
      triggerDataTestId="edit-linked-documents"
      value={value}
      onChange={onChange}
    />
  );

  return onChange;
};

const hits = (items: Item[], total: number) => ({
  hits: {
    total: { value: total },
    hits: items.map((_source) => ({ _source })),
  },
});

describe('ContextLinkPicker', () => {
  it('renders its trigger under the given test id', () => {
    renderPicker();

    expect(screen.getByTestId('edit-linked-documents')).toBeInTheDocument();
  });

  it('hands up the ids of the picked items', () => {
    const onChange = renderPicker([toNode({ id: 'a', name: 'A' })]);

    fireEvent.click(screen.getByTestId('pick'));

    expect(onChange).toHaveBeenCalledWith(new Set(['a', 'b']));
  });

  it('searches the given index and pages by number', async () => {
    (searchQuery as jest.Mock).mockResolvedValue(
      hits([{ id: 'a', name: 'A' }], 11)
    );
    renderPicker();

    const result = await mockFetchData({
      searchTerm: 'run:book',
      after: '2',
    } as Parameters<TreeSelectDataFetcher<Item>>[0]);

    expect(searchQuery).toHaveBeenCalledWith({
      query: `*${escapeESReservedCharacters('run:book')}*`,
      pageNumber: 2,
      pageSize: 10,
      searchIndex: SearchIndex.DRIVE_FILE,
    });
    expect(result).toEqual({
      nodes: [toNode({ id: 'a', name: 'A' })],
      hasMore: false,
      total: 11,
      nextCursor: undefined,
    });
  });

  it('reports a failed search and offers nothing', async () => {
    const error = new Error('boom');
    (searchQuery as jest.Mock).mockRejectedValue(error);
    renderPicker();

    const result = await mockFetchData(
      {} as Parameters<TreeSelectDataFetcher<Item>>[0]
    );

    expect(showErrorToast).toHaveBeenCalledWith(error);
    expect(result).toEqual({ nodes: [] });
  });
});
