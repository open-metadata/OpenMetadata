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

import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { ReactNode } from 'react';
import { DEFAULT_DOMAIN_VALUE } from '../../../../constants/constants';
import { TestCaseResolutionStatusTypes } from '../../../../generated/tests/testCaseResolutionStatus';
import { useDomainStore } from '../../../../hooks/useDomainStore';
import { postAggregateFieldOptions } from '../../../../rest/miscAPI';
import { searchQuery } from '../../../../rest/searchAPI';
import { getTeamByName } from '../../../../rest/teamsAPI';
import { getUserByName } from '../../../../rest/userAPI';
import { renderWithQueryClient } from '../../../../test/unit/test-utils';
import { IncidentGroupFilters } from './IncidentGroups.types';
import IncidentGroupsFilters from './IncidentGroupsFilters';

const mockSearchQuery = searchQuery as jest.Mock;
const mockPostAggregateFieldOptions = postAggregateFieldOptions as jest.Mock;
const mockGetUserByName = getUserByName as jest.Mock;
const mockGetTeamByName = getTeamByName as jest.Mock;
const mockOnChange = jest.fn();

jest.mock('../../../../rest/searchAPI', () => ({
  searchQuery: jest.fn(),
}));

jest.mock('../../../../rest/miscAPI', () => ({
  getUserAndTeamSearch: jest.fn(),
  postAggregateFieldOptions: jest.fn(),
}));

jest.mock('../../../../rest/userAPI', () => ({
  getUserByName: jest.fn(),
}));

jest.mock('../../../../rest/teamsAPI', () => ({
  getTeamByName: jest.fn(),
}));

// The shared user/team picker owns its tabs and searches; the filter only has
// to hand it the assignee and hear back the one picked.
jest.mock(
  '../../../common/UserTeamSelectableList/UserTeamSelectableList.component',
  () => ({
    UserTeamSelectableList: ({
      options,
      children,
      owner,
      onUpdate,
    }: {
      options?: { name?: string }[];
      children: ReactNode;
      owner?: { name?: string }[];
      onUpdate: (owners?: { id: string; type: string; name: string }[]) => void;
    }) => (
      <div data-testid="assignee-picker">
        <span data-testid="assignee-picker-options">
          {options?.map((option) => option.name).join(',') ?? 'everyone'}
        </span>
        <span data-testid="assignee-picker-owner">
          {owner?.map((assignee) => assignee.name).join(',')}
        </span>
        {children}
        <button
          aria-label="assignee-pick-team"
          data-testid="assignee-pick-team"
          onClick={() =>
            onUpdate([{ id: 'team-1', type: 'team', name: 'data-platform' }])
          }
        />
        <button
          aria-label="assignee-pick-none"
          data-testid="assignee-pick-none"
          onClick={() => onUpdate([])}
        />
      </div>
    ),
  })
);

interface MockFilterSelectProps {
  label: string;
  size?: string;
  options: { value: string; label: ReactNode }[];
  selectedValues: string[];
  'data-testid': string;
  isLoading?: boolean;
  resolveMissingLabel?: (value: string) => ReactNode;
  onChange: (values: string[]) => void;
  onOpenChange?: (open: boolean) => void;
  onSearch?: (text: string) => void;
}

// The core select is driven through its props: what this component owns is
// the mapping between those props and the filter set, not the menu itself.
jest.mock('@openmetadata/ui-core-components', () => ({
  ...jest.requireActual('@openmetadata/ui-core-components'),
  FilterSelect: jest
    .fn()
    .mockImplementation(
      ({
        label,
        size,
        options,
        selectedValues,
        'data-testid': testId,
        isLoading,
        resolveMissingLabel,
        onChange,
        onOpenChange,
        onSearch,
      }: MockFilterSelectProps) => (
        <div
          aria-busy={Boolean(isLoading)}
          aria-label={label}
          data-size={size}
          data-testid={testId}>
          <span data-testid={`${testId}-selected`}>
            {selectedValues.join(',')}
          </span>
          <span data-testid={`${testId}-selected-label`}>
            {selectedValues.map((value) => resolveMissingLabel?.(value))}
          </span>
          <button
            aria-label={`${testId}-open`}
            data-testid={`${testId}-open`}
            onClick={() => onOpenChange?.(true)}
          />
          <button
            aria-label={`${testId}-close`}
            data-testid={`${testId}-close`}
            onClick={() => onOpenChange?.(false)}
          />
          <button
            aria-label={`${testId}-search`}
            data-testid={`${testId}-search`}
            onClick={() => onSearch?.('query')}
          />
          <button
            aria-label={`${testId}-search-empty`}
            data-testid={`${testId}-search-empty`}
            onClick={() => onSearch?.('')}
          />
          <button
            aria-label={`${testId}-clear`}
            data-testid={`${testId}-clear`}
            onClick={() => onChange([])}
          />
          {options.map((option) => (
            <button
              data-testid={`${testId}-option-${option.value}`}
              key={option.value}
              onClick={() => onChange([...selectedValues, option.value])}>
              {option.label}
            </button>
          ))}
        </div>
      )
    ),
}));

jest.mock('../../../common/DateRangeFilter/DateRangeFilter', () => ({
  __esModule: true,
  default: jest
    .fn()
    .mockImplementation(
      ({
        startTs,
        endTs,
        size = 'md',
        onApply,
      }: {
        startTs?: number;
        endTs?: number;
        size?: string;
        onApply: (range: { startTs: number; endTs: number }) => void;
      }) => (
        <div data-size={size} data-testid="date-range-filter">
          <span data-testid="date-range-value">{`${startTs}-${endTs}`}</span>
          <button
            aria-label="date-range-apply"
            data-testid="date-range-apply"
            onClick={() => onApply({ startTs: 1, endTs: 2 })}
          />
        </div>
      )
    ),
}));

const NO_FILTERS: IncidentGroupFilters = {
  status: [],
  severity: [],
  dateField: 'timestamp',
};

const renderFilters = (filters: Partial<IncidentGroupFilters> = {}) =>
  renderWithQueryClient(
    <IncidentGroupsFilters
      filters={{ ...NO_FILTERS, ...filters }}
      onChange={mockOnChange}
    />
  );

describe('IncidentGroupsFilters', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockSearchQuery.mockResolvedValue({
      hits: {
        hits: [
          {
            _source: {
              name: 'row_count',
              displayName: 'Row count',
              fullyQualifiedName: 'svc.db.schema.orders.row_count',
            },
          },
        ],
      },
    });
    mockGetUserByName.mockResolvedValue({
      name: 'aaron',
      displayName: 'Aaron Johnson',
    });
    mockGetTeamByName.mockRejectedValue(new Error('not found'));
    mockPostAggregateFieldOptions.mockResolvedValue({
      data: {
        aggregations: {
          'sterms#testCaseResolutionStatusDetails.assignee.id': {
            buckets: [
              {
                'top_hits#top': {
                  hits: {
                    hits: [
                      {
                        _source: {
                          testCaseResolutionStatusDetails: {
                            assignee: {
                              id: 'user-1',
                              type: 'user',
                              name: 'zoe',
                              displayName: 'Zoe',
                              deleted: false,
                            },
                          },
                        },
                      },
                    ],
                  },
                },
              },
              {
                'top_hits#top': {
                  hits: {
                    hits: [
                      {
                        _source: {
                          testCaseResolutionStatusDetails: {
                            assignee: {
                              id: 'team-1',
                              type: 'team',
                              name: 'analytics',
                              displayName: 'Analytics',
                              deleted: false,
                            },
                          },
                        },
                      },
                    ],
                  },
                },
              },
              {
                'top_hits#top': {
                  hits: {
                    hits: [
                      {
                        _source: {
                          testCaseResolutionStatusDetails: {
                            assignee: {
                              id: 'user-2',
                              type: 'user',
                              name: 'gone',
                              displayName: 'Gone',
                              deleted: true,
                            },
                          },
                        },
                      },
                    ],
                  },
                },
              },
            ],
          },
        },
      },
    });
  });

  it('should offer only the users and teams some incident is assigned to', async () => {
    renderFilters();

    await waitFor(() =>
      expect(screen.getByTestId('assignee-picker-options')).toHaveTextContent(
        // By display name; a deleted assignee is not offered.
        /^analytics,zoe$/
      )
    );

    expect(mockPostAggregateFieldOptions).toHaveBeenCalledWith(
      expect.objectContaining({
        index: 'testCaseResolutionStatus',
        fieldName: 'testCaseResolutionStatusDetails.assignee.id',
        size: 1000,
        sourceFields: ['testCaseResolutionStatusDetails.assignee'],
        topHits: { size: 1, sortField: 'timestamp', sortOrder: 'desc' },
        deleted: null,
        query: undefined,
      })
    );
  });

  it('should offer no one while the assignees load or when their read fails', async () => {
    mockPostAggregateFieldOptions.mockRejectedValue(new Error('down'));
    renderFilters();

    expect(screen.getByTestId('assignee-picker-options')).toHaveTextContent('');

    await waitFor(() =>
      expect(mockPostAggregateFieldOptions).toHaveBeenCalled()
    );

    expect(screen.getByTestId('assignee-picker-options')).toHaveTextContent('');
  });

  it('should read the assignees of the active domain', async () => {
    useDomainStore.setState({ activeDomain: 'Finance' });
    renderFilters();

    await waitFor(() =>
      expect(mockPostAggregateFieldOptions).toHaveBeenCalled()
    );

    expect(
      JSON.parse(mockPostAggregateFieldOptions.mock.lastCall[0].query)
    ).toEqual({
      query: {
        bool: {
          must: [
            {
              bool: {
                should: [
                  { term: { 'domains.fullyQualifiedName': 'Finance' } },
                  { prefix: { 'domains.fullyQualifiedName': 'Finance.' } },
                ],
              },
            },
          ],
        },
      },
    });

    useDomainStore.setState({ activeDomain: DEFAULT_DOMAIN_VALUE });
  });

  it('should caption every filter of the design', () => {
    renderFilters();

    expect(screen.getByTestId('incident-groups-test-case')).toHaveAttribute(
      'aria-label',
      'label.test-case'
    );

    expect(screen.getByText('label.test-case')).toBeInTheDocument();
    expect(
      screen.getByRole('group', { name: 'label.assignee' })
    ).toContainElement(screen.getByTestId('incident-groups-assignee'));
    expect(screen.getByText('label.status')).toBeInTheDocument();
    expect(screen.getByText('label.date-filter')).toBeInTheDocument();
    expect(screen.getByText('label.date-range')).toBeInTheDocument();
  });

  it('should size every filter md, as tall as the date range', () => {
    renderFilters();

    for (const testId of [
      'incident-groups-test-case',
      'incident-groups-status',
      'incident-groups-severity',
      'incident-groups-date-field',
      'date-range-filter',
    ]) {
      expect(screen.getByTestId(testId)).toHaveAttribute('data-size', 'md');
    }

    // The assignee trigger is the core input trigger itself.
    expect(screen.getByTestId('incident-groups-assignee')).toHaveClass(
      'tw:py-2.5'
    );
  });

  it('should name the group of every control after its caption', () => {
    renderFilters({ status: [TestCaseResolutionStatusTypes.ACK] });

    expect(
      screen.getByRole('group', { name: 'label.status' })
    ).toContainElement(screen.getByTestId('incident-groups-status'));
    expect(
      screen.getByRole('group', { name: 'label.date-range' })
    ).toContainElement(screen.getByTestId('date-range-filter'));
  });

  it('should load test cases on open and search them as the user types', async () => {
    renderFilters();

    await act(async () => {
      fireEvent.click(screen.getByTestId('incident-groups-test-case-open'));
    });

    expect(mockSearchQuery).toHaveBeenLastCalledWith(
      expect.objectContaining({ query: '*' })
    );
    expect(
      await screen.findByTestId(
        'incident-groups-test-case-option-svc.db.schema.orders.row_count'
      )
    ).toHaveTextContent('Row count');

    const callsOnOpen = mockSearchQuery.mock.calls.length;
    fireEvent.click(screen.getByTestId('incident-groups-test-case-search'));
    fireEvent.click(screen.getByTestId('incident-groups-test-case-search'));

    // One search per pause in typing.
    expect(mockSearchQuery).toHaveBeenCalledTimes(callsOnOpen);

    await waitFor(() =>
      expect(mockSearchQuery).toHaveBeenCalledTimes(callsOnOpen + 1)
    );

    expect(mockSearchQuery).toHaveBeenLastCalledWith(
      expect.objectContaining({ query: 'query' })
    );

    fireEvent.click(
      screen.getByTestId('incident-groups-test-case-search-empty')
    );

    await waitFor(() =>
      expect(mockSearchQuery).toHaveBeenLastCalledWith(
        expect.objectContaining({ query: '*' })
      )
    );
  });

  it('should report loading from the keystroke until the search results arrive', async () => {
    renderFilters();

    await act(async () => {
      fireEvent.click(screen.getByTestId('incident-groups-test-case-open'));
    });
    await waitFor(() =>
      expect(screen.getByTestId('incident-groups-test-case')).toHaveAttribute(
        'aria-busy',
        'false'
      )
    );
    const callsOnOpen = mockSearchQuery.mock.calls.length;

    fireEvent.click(screen.getByTestId('incident-groups-test-case-search'));

    // Before the debounce fires, so the previous results are not offered.
    expect(mockSearchQuery).toHaveBeenCalledTimes(callsOnOpen);
    expect(screen.getByTestId('incident-groups-test-case')).toHaveAttribute(
      'aria-busy',
      'true'
    );

    await waitFor(() =>
      expect(screen.getByTestId('incident-groups-test-case')).toHaveAttribute(
        'aria-busy',
        'false'
      )
    );

    expect(mockSearchQuery).toHaveBeenCalledTimes(callsOnOpen + 1);
  });

  it('should keep the latest search when an older one resolves after it', async () => {
    const hitsFor = (name: string) => ({
      hits: {
        hits: [
          {
            _source: { name, displayName: name, fullyQualifiedName: name },
          },
        ],
      },
    });
    const pending: ((value: unknown) => void)[] = [];
    mockSearchQuery.mockImplementation(
      ({ query }: { query: string }) =>
        new Promise((resolve) =>
          pending.push(() => resolve(hitsFor(`${query}-result`)))
        )
    );
    renderFilters();

    await act(async () => {
      fireEvent.click(screen.getByTestId('incident-groups-test-case-open'));
    });
    await act(async () => pending.shift()?.(undefined));

    fireEvent.click(screen.getByTestId('incident-groups-test-case-search'));
    await waitFor(() => expect(pending).toHaveLength(1));
    const olderSearch = pending.shift();

    fireEvent.click(
      screen.getByTestId('incident-groups-test-case-search-empty')
    );
    await waitFor(() => expect(pending).toHaveLength(1));
    await act(async () => pending.shift()?.(undefined));
    await act(async () => olderSearch?.(undefined));

    expect(
      screen.getByTestId('incident-groups-test-case-option-*-result')
    ).toBeInTheDocument();
    expect(
      screen.queryByTestId('incident-groups-test-case-option-query-result')
    ).not.toBeInTheDocument();
  });

  it('should not search test cases when the menu closes', async () => {
    renderFilters();

    await act(async () => {
      fireEvent.click(screen.getByTestId('incident-groups-test-case-close'));
    });

    expect(mockSearchQuery).not.toHaveBeenCalled();
  });

  it('should filter by the picked test case and clear it again', async () => {
    renderFilters();

    await act(async () => {
      fireEvent.click(screen.getByTestId('incident-groups-test-case-open'));
    });
    fireEvent.click(
      await screen.findByTestId(
        'incident-groups-test-case-option-svc.db.schema.orders.row_count'
      )
    );

    expect(mockOnChange).toHaveBeenLastCalledWith({
      testCaseFQN: 'svc.db.schema.orders.row_count',
    });

    fireEvent.click(screen.getByTestId('incident-groups-test-case-clear'));

    expect(mockOnChange).toHaveBeenLastCalledWith({ testCaseFQN: undefined });
  });

  it('should name a test case restored from the URL by its FQN', () => {
    renderFilters({ testCaseFQN: 'svc.db.schema.orders.row_count' });

    expect(
      screen.getByTestId('incident-groups-test-case-selected')
    ).toHaveTextContent('svc.db.schema.orders.row_count');
    expect(
      screen.getByTestId('incident-groups-test-case-selected-label')
    ).toHaveTextContent('row_count');
  });

  it('should filter by the user or team picked, and by none once cleared', () => {
    renderFilters();

    expect(screen.getByTestId('incident-groups-assignee')).toHaveTextContent(
      'label.assignee'
    );

    fireEvent.click(screen.getByTestId('assignee-pick-team'));

    expect(mockOnChange).toHaveBeenLastCalledWith({
      assignee: 'data-platform',
    });

    fireEvent.click(screen.getByTestId('assignee-pick-none'));

    expect(mockOnChange).toHaveBeenLastCalledWith({ assignee: undefined });
  });

  it('should name an assignee restored from the URL by their display name', async () => {
    renderFilters({ assignee: 'aaron' });

    expect(screen.getByTestId('incident-groups-assignee')).toHaveTextContent(
      'aaron'
    );

    await waitFor(() =>
      expect(screen.getByTestId('incident-groups-assignee')).toHaveTextContent(
        'Aaron Johnson'
      )
    );

    expect(screen.getByTestId('assignee-picker-owner')).toHaveTextContent(
      'aaron'
    );
  });

  it('should name a team assignee from the URL, and an unknown one by its name', async () => {
    mockGetUserByName.mockRejectedValue(new Error('not found'));
    mockGetTeamByName.mockResolvedValueOnce({
      id: 'team-2',
      name: 'finance-data',
      displayName: 'Finance Data',
    });
    const { unmount } = renderFilters({ assignee: 'finance-data' });

    await waitFor(() =>
      expect(screen.getByTestId('incident-groups-assignee')).toHaveTextContent(
        'Finance Data'
      )
    );

    unmount();
    renderFilters({ assignee: 'ghost' });

    await waitFor(() =>
      expect(mockGetTeamByName).toHaveBeenLastCalledWith('ghost')
    );

    expect(screen.getByTestId('incident-groups-assignee')).toHaveTextContent(
      'ghost'
    );
  });

  it('should offer only the open statuses and add to the selection', () => {
    renderFilters({ status: [TestCaseResolutionStatusTypes.New] });

    expect(
      screen.getByTestId('incident-groups-status-option-New')
    ).toBeInTheDocument();
    expect(
      screen.getByTestId('incident-groups-status-option-Ack')
    ).toBeInTheDocument();
    expect(
      screen.getByTestId('incident-groups-status-option-Assigned')
    ).toBeInTheDocument();
    expect(
      screen.queryByTestId('incident-groups-status-option-Resolved')
    ).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('incident-groups-status-option-Ack'));

    expect(mockOnChange).toHaveBeenLastCalledWith({
      status: [
        TestCaseResolutionStatusTypes.New,
        TestCaseResolutionStatusTypes.ACK,
      ],
    });
  });

  it('should offer every severity and no severity, and add a picked one', () => {
    renderFilters({ severity: ['Severity1'] });

    [
      'Severity1',
      'Severity2',
      'Severity3',
      'Severity4',
      'Severity5',
      'none',
    ].forEach((severity) =>
      expect(
        screen.getByTestId(`incident-groups-severity-option-${severity}`)
      ).toBeInTheDocument()
    );

    fireEvent.click(screen.getByTestId('incident-groups-severity-option-none'));

    expect(mockOnChange).toHaveBeenLastCalledWith({
      severity: ['Severity1', 'none'],
    });
  });

  it('should switch the date field and fall back to the creation date', () => {
    renderFilters();

    expect(
      screen.getByTestId('incident-groups-date-field-selected')
    ).toHaveTextContent('timestamp');
    expect(
      screen.getByTestId('incident-groups-date-field-option-timestamp')
    ).toHaveTextContent('label.created-at');
    expect(
      screen.getByTestId('incident-groups-date-field-option-updatedAt')
    ).toHaveTextContent('label.updated-at');

    fireEvent.click(screen.getByTestId('incident-groups-date-field-clear'));

    expect(mockOnChange).toHaveBeenLastCalledWith({ dateField: 'timestamp' });
  });

  it('should report the applied date range', () => {
    renderFilters({ startTs: 10, endTs: 20 });

    expect(screen.getByTestId('date-range-value')).toHaveTextContent('10-20');

    fireEvent.click(screen.getByTestId('date-range-apply'));

    expect(mockOnChange).toHaveBeenLastCalledWith({ startTs: 1, endTs: 2 });
  });
});
