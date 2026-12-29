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
import { act, fireEvent, render, screen } from '@testing-library/react';
import { SelectableList } from './SelectableList.component';

jest.mock('../UserTag/UserTag.component', () => ({
  UserTag: jest.fn().mockImplementation(({ name }) => <>{name}</>),
}));

describe('SelectableList search through the real search bar', () => {
  it('shows loading as soon as the user types, not after the search bar debounce', async () => {
    const fetchOptions = jest
      .fn()
      .mockResolvedValueOnce({
        data: [{ displayName: 'alice', id: '1', name: 'alice' }],
        paging: { total: 1 },
      })
      .mockReturnValue(new Promise(() => undefined));
    render(
      <SelectableList
        fetchOptions={fetchOptions}
        selectedItems={[]}
        onCancel={jest.fn()}
        onUpdate={jest.fn()}
      />
    );

    expect(await screen.findByText('alice')).toBeInTheDocument();

    fireEvent.change(screen.getByTestId('searchbar'), {
      target: { value: 'bo' },
    });
    await act(async () => {
      jest.advanceTimersByTime(1);
    });

    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(screen.queryByText('alice')).not.toBeInTheDocument();

    await act(async () => {
      jest.advanceTimersByTime(500);
    });

    expect(fetchOptions).toHaveBeenLastCalledWith('bo');
  });
});
