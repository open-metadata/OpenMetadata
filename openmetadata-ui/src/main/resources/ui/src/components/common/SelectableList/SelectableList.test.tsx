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
import { act, fireEvent, render, screen } from '@testing-library/react';
import { useState } from 'react';
import { EntityReference } from '../../../generated/entity/data/table';
import Searchbar from '../SearchBarComponent/SearchBar.component';
import { SelectableList } from './SelectableList.component';

const mockFetchOptions = jest
  .fn()
  .mockReturnValue({ data: [], paging: { total: 0 } });
const mockOnUpdate = jest.fn();
const mockOnCancel = jest.fn();
const mockCustomTagRenderer = jest
  .fn()
  .mockImplementation(() => <p>CustomRenderer</p>);

jest.mock('../UserTag/UserTag.component', () => ({
  UserTag: jest.fn().mockImplementation(({ name }) => <>{name}</>),
}));

jest.mock('../SearchBarComponent/SearchBar.component', () =>
  jest.fn().mockImplementation(() => <div>Searchbar</div>)
);

describe('SelectableList Component Test', () => {
  it('should call fetchOptions on render', () => {
    render(
      <SelectableList
        multiSelect
        fetchOptions={mockFetchOptions}
        selectedItems={[]}
        onCancel={mockOnCancel}
        onUpdate={mockOnUpdate}
      />
    );

    act(() => {
      expect(mockFetchOptions).toHaveBeenCalledWith('');
    });
  });

  it('should render SearchBar', () => {
    render(
      <SelectableList
        multiSelect
        fetchOptions={mockFetchOptions}
        selectedItems={[]}
        onCancel={mockOnCancel}
        onUpdate={mockOnUpdate}
      />
    );

    act(() => {
      const searchBar = screen.getByText('Searchbar');

      expect(searchBar).toBeInTheDocument();
    });
  });

  it('should render SearchBar, Update, Cancel and count info', () => {
    mockFetchOptions.mockResolvedValueOnce({
      data: [],
      paging: { total: 5 },
    });

    render(
      <SelectableList
        multiSelect
        fetchOptions={mockFetchOptions}
        selectedItems={[]}
        onCancel={mockOnCancel}
        onUpdate={mockOnUpdate}
      />
    );

    act(() => {
      const searchBar = screen.getByText('Searchbar');
      const updateBtn = screen.getByText('label.update');
      const cancelBtn = screen.getByText('label.cancel');

      expect(searchBar).toBeInTheDocument();
      expect(updateBtn).toBeInTheDocument();
      expect(cancelBtn).toBeInTheDocument();
    });
  });

  it('should not render Update and Cancel if multiple prop is false', () => {
    mockFetchOptions.mockResolvedValueOnce({
      data: [],
      paging: { total: 5 },
    });

    render(
      <SelectableList
        fetchOptions={mockFetchOptions}
        selectedItems={[]}
        onCancel={mockOnCancel}
        onUpdate={mockOnUpdate}
      />
    );

    const updateBtn = screen.queryByText('label.update');
    const cancelBtn = screen.queryByText('label.cancel');

    expect(updateBtn).not.toBeInTheDocument();
    expect(cancelBtn).not.toBeInTheDocument();
  });

  it('should customRenderer if provided in props for rendering', async () => {
    mockFetchOptions.mockResolvedValueOnce({
      data: [
        {
          displayName: 'test',
          id: '1',
          fullyQualifiedName: 'test',
        },
      ],
      paging: { total: 5 },
    });

    render(
      <SelectableList
        customTagRenderer={mockCustomTagRenderer}
        fetchOptions={mockFetchOptions}
        selectedItems={[]}
        onCancel={mockOnCancel}
        onUpdate={mockOnUpdate}
      />
    );

    const testItem = await screen.findByText(
      'CustomRenderer',
      {},
      { timeout: 3000 }
    );

    expect(testItem).toBeInTheDocument();
    expect(mockCustomTagRenderer).toHaveBeenCalledWith({
      displayName: 'test',
      id: '1',
      fullyQualifiedName: 'test',
    });
  });

  it('should render RemoveIcon for selectedItemID', async () => {
    mockFetchOptions.mockResolvedValueOnce({
      data: [
        {
          displayName: 'test',
          id: '1',
          fullyQualifiedName: 'test',
        },
      ],
      paging: { total: 5 },
    });

    render(
      <SelectableList
        fetchOptions={mockFetchOptions}
        selectedItems={[
          {
            displayName: 'test',
            id: '1',
            fullyQualifiedName: 'test',
            type: 'user',
          },
        ]}
        onCancel={mockOnCancel}
        onUpdate={mockOnUpdate}
      />
    );

    await act(async () => {
      const removeIcon = await screen.findByTestId('remove-owner');

      expect(removeIcon).toBeInTheDocument();
    });
  });

  it('renders RemoveIcon as a sibling of the option button, not inside it', async () => {
    mockFetchOptions.mockResolvedValueOnce({
      data: [{ displayName: 'test', id: '1', name: 'test' }],
      paging: { total: 1 },
    });

    render(
      <SelectableList
        fetchOptions={mockFetchOptions}
        selectedItems={[{ displayName: 'test', id: '1', type: 'user' }]}
        onCancel={mockOnCancel}
        onUpdate={mockOnUpdate}
      />
    );

    const removeIcon = await screen.findByTestId('remove-owner');

    expect(removeIcon.parentElement?.closest('button')).toBeNull();
    expect(screen.getByTestId('owner-option')).toBeInTheDocument();
  });

  it('should not render RemoveIcon for other options', async () => {
    mockFetchOptions.mockResolvedValueOnce({
      data: [
        {
          displayName: 'test',
          id: '1',
          fullyQualifiedName: 'test',
          name: 'test',
        },
        {
          displayName: 'test2',
          id: '2',
          fullyQualifiedName: 'test2',
          name: 'test2',
        },
      ],
      paging: { total: 5 },
    });

    render(
      <SelectableList
        fetchOptions={mockFetchOptions}
        selectedItems={[
          {
            displayName: 'test',
            id: '1',
            fullyQualifiedName: 'test',
            type: 'user',
          },
        ]}
        onCancel={mockOnCancel}
        onUpdate={mockOnUpdate}
      />
    );

    const userTag = await screen.findByText('test2');

    expect(userTag).toBeInTheDocument();

    const removeIcon = screen.queryAllByTestId('remove-owner');

    expect(removeIcon).toHaveLength(1);
  });

  it('shows loading instead of the previous options from the keystroke until the search answers', async () => {
    const fetchOptions = jest.fn().mockResolvedValueOnce({
      data: [{ displayName: 'alice', id: '1', name: 'alice' }],
      paging: { total: 1 },
    });
    render(
      <SelectableList
        fetchOptions={fetchOptions}
        selectedItems={[]}
        onCancel={mockOnCancel}
        onUpdate={mockOnUpdate}
      />
    );

    expect(await screen.findByText('alice')).toBeInTheDocument();

    let answerSearch: () => void = () => undefined;
    fetchOptions.mockReturnValueOnce(
      new Promise((resolve) => {
        answerSearch = () =>
          resolve({
            data: [{ displayName: 'bob', id: '2', name: 'bob' }],
            paging: { total: 1 },
          });
      })
    );
    const { onSearch } = (Searchbar as unknown as jest.Mock).mock.calls.at(
      -1
    )[0];
    act(() => onSearch('bo'));

    expect(fetchOptions).not.toHaveBeenCalledWith('bo');
    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(screen.queryByText('alice')).not.toBeInTheDocument();

    await act(async () => {
      jest.advanceTimersByTime(500);
    });

    expect(fetchOptions).toHaveBeenLastCalledWith('bo');

    await act(async () => answerSearch());

    expect(screen.getByText('bob')).toBeInTheDocument();
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });

  it('should keep the list body at its full height while empty so the popover is placed at its final size', async () => {
    render(
      <SelectableList
        multiSelect
        fetchOptions={mockFetchOptions}
        height={200}
        selectedItems={[]}
        onCancel={mockOnCancel}
        onUpdate={mockOnUpdate}
      />
    );

    expect(screen.getByTestId('selectable-list-body')).toHaveStyle({
      minHeight: '200px',
    });

    expect(
      await screen.findByText('message.no-data-available')
    ).toBeInTheDocument();
    expect(screen.getByTestId('selectable-list-body')).toHaveStyle({
      minHeight: '200px',
    });
  });

  it('tells the parent about a multi-select pick from the click, not while rendering', async () => {
    const consoleError = jest.spyOn(console, 'error').mockImplementation();
    const option = { id: '1', name: 'alpha', type: 'user' };
    mockFetchOptions.mockResolvedValueOnce({
      data: [option],
      paging: { total: 1 },
    });

    const Parent = () => {
      const [picked, setPicked] = useState<EntityReference[]>([]);

      return (
        <>
          <span data-testid="picked">{picked.map((p) => p.id).join(',')}</span>
          <SelectableList
            multiSelect
            fetchOptions={mockFetchOptions}
            selectedItems={[]}
            onCancel={mockOnCancel}
            onChange={setPicked}
            onUpdate={mockOnUpdate}
          />
        </>
      );
    };

    render(<Parent />);

    fireEvent.click(await screen.findByTestId('owner-option'));

    expect(screen.getByTestId('picked')).toHaveTextContent('1');
    expect(
      consoleError.mock.calls.some((args) =>
        args.join(' ').includes('Cannot update a component')
      )
    ).toBe(false);

    consoleError.mockRestore();
  });

  it('keeps both picks when two multi-select toggles land before a re-render', async () => {
    const onChange = jest.fn();
    mockFetchOptions.mockResolvedValueOnce({
      data: [
        { id: '1', name: 'alpha', type: 'user' },
        { id: '2', name: 'beta', type: 'user' },
      ],
      paging: { total: 2 },
    });

    render(
      <SelectableList
        multiSelect
        fetchOptions={mockFetchOptions}
        selectedItems={[]}
        onCancel={mockOnCancel}
        onChange={onChange}
        onUpdate={mockOnUpdate}
      />
    );

    await screen.findAllByTestId('owner-option');
    const [alpha, beta] = screen.getAllByTestId('owner-option');
    act(() => {
      fireEvent.click(alpha);
      fireEvent.click(beta);
    });

    expect(onChange).toHaveBeenLastCalledWith([
      expect.objectContaining({ id: '1' }),
      expect.objectContaining({ id: '2' }),
    ]);
  });
});
