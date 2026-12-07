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
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import APIClient from '../../../rest/axiosClient';
import SuggestionsProvider, {
  useSuggestionsContext,
} from './SuggestionsProvider';

jest.mock('@tanstack/react-query', () => ({
  useQueryClient: () => ({ invalidateQueries: jest.fn() }),
}));

jest.mock('../../../hooks/useFqn', () => ({
  useFqn: jest
    .fn()
    .mockReturnValue({ fqn: 'db.schema.t', entityFqn: 'db.schema.t' }),
}));

jest.mock('../../../utils/useRequiredParams', () => ({
  useRequiredParams: jest.fn().mockReturnValue({ entityType: 'table' }),
}));

jest.mock('../../../hooks/usePubSub', () => ({
  usePub: jest.fn().mockReturnValue(jest.fn()),
}));

jest.mock('../../../rest/axiosClient', () => ({
  __esModule: true,
  default: { get: jest.fn() },
}));

jest.mock('../../../context/PermissionProvider/PermissionProvider', () => {
  const stablePermissions = { View: true };

  return {
    usePermissionProvider: jest
      .fn()
      .mockReturnValue({ permissions: stablePermissions }),
  };
});

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

const task = (id: string, suggestionType: string) => ({
  id,
  about: { type: 'table', fullyQualifiedName: 'db.schema.t' },
  payload: {
    fieldPath:
      suggestionType === 'TableConstraint'
        ? 'tableConstraints'
        : `columns.${id}.description`,
    suggestionType,
    newDescription: `description for ${id}`,
  },
  status: 'Open',
  createdBy: { id: 'user-1', name: 'User 1', type: 'user' },
});

const SERVER_TASKS = [
  task('c1', 'TableConstraint'),
  task('c2', 'TableConstraint'),
  ...Array.from({ length: 12 }, (_, i) => task(`d${i}`, 'Description')),
];

// A task list that honours `suggestionType` and `limit`, and counts what matches its filter.
const serveTasks = (
  _url: string,
  config: { params: Record<string, unknown> }
) => {
  const types = config.params.suggestionType as string | undefined;
  const matching = SERVER_TASKS.filter(
    (t) => !types || types.split(',').includes(t.payload.suggestionType)
  );

  return Promise.resolve({
    data: {
      data: matching.slice(0, config.params.limit as number),
      paging: { total: matching.length },
    },
  });
};

function Probe() {
  const {
    suggestions,
    suggestionLimit,
    suggestionPendingCount,
    fetchSuggestions,
  } = useSuggestionsContext();

  return (
    <>
      <button onClick={() => fetchSuggestions()}>Load more</button>
      <div data-testid="count">{suggestions.length}</div>
      <div data-testid="limit">{suggestionLimit}</div>
      <div data-testid="pending">{suggestionPendingCount}</div>
    </>
  );
}

describe('SuggestionsProvider paging with a suggestion type that has no card', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (APIClient.get as jest.Mock).mockImplementation(serveTasks);
  });

  it('loads every suggestion with a card and reaches a pending count of 0', async () => {
    render(
      <SuggestionsProvider>
        <Probe />
      </SuggestionsProvider>
    );

    await waitFor(() =>
      expect(screen.getByTestId('count')).toHaveTextContent('10')
    );

    expect(screen.getByTestId('limit')).toHaveTextContent('12');
    expect(screen.getByTestId('pending')).toHaveTextContent('2');

    fireEvent.click(screen.getByText('Load more'));

    await waitFor(() =>
      expect(screen.getByTestId('count')).toHaveTextContent('12')
    );

    expect(screen.getByTestId('limit')).toHaveTextContent('12');
    expect(screen.getByTestId('pending')).toHaveTextContent('0');
    expect(APIClient.get).toHaveBeenCalledTimes(2);
  });
});
