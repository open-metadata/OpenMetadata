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
import { fireEvent, screen } from '@testing-library/react';
import { searchQuery } from '../../../../../../rest/searchAPI';
import { renderWithQueryClient } from '../../../../../../test/unit/test-utils';
import AccessControlAuditLogFilters from './AccessControlAuditLogFilters';

jest.mock('../../../../../../rest/searchAPI', () => ({
  searchQuery: jest.fn(),
}));

const mockSearchQuery = searchQuery as jest.Mock;

const usersResponse = (...names: string[]) => ({
  hits: {
    hits: names.map((name) => ({
      _source: { id: name, name, displayName: name },
    })),
  },
});

describe('AccessControlAuditLogFilters', () => {
  beforeEach(() => {
    mockSearchQuery.mockReset();
  });

  it('should show loading instead of the previous users while a search is pending', async () => {
    mockSearchQuery.mockResolvedValue(usersResponse('aaron'));
    renderWithQueryClient(
      <AccessControlAuditLogFilters
        activeFilters={[]}
        onFiltersChange={jest.fn()}
      />
    );

    fireEvent.click(screen.getByRole('button', { name: 'label.user' }));

    expect(await screen.findByTestId('aaron')).toBeInTheDocument();
    expect(mockSearchQuery).toHaveBeenLastCalledWith(
      expect.objectContaining({ query: '' })
    );

    mockSearchQuery.mockResolvedValue(usersResponse('zoe'));
    fireEvent.change(screen.getByTestId('search-input'), {
      target: { value: 'zo' },
    });

    // Before the debounce fires, so a user of the previous search cannot be picked.
    expect(mockSearchQuery).toHaveBeenCalledTimes(1);
    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(screen.queryByTestId('aaron')).not.toBeInTheDocument();

    expect(await screen.findByTestId('zoe')).toBeInTheDocument();
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
    expect(mockSearchQuery).toHaveBeenLastCalledWith(
      expect.objectContaining({ query: 'zo' })
    );
  });

  it('should not search users before the filter is opened', () => {
    renderWithQueryClient(
      <AccessControlAuditLogFilters
        activeFilters={[]}
        onFiltersChange={jest.fn()}
      />
    );

    expect(mockSearchQuery).not.toHaveBeenCalled();
  });
});
