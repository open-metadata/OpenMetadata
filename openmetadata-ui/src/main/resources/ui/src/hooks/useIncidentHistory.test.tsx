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
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { useState } from 'react';
import TaskTabIncidentManagerHeaderNewFromTask from '../components/Entity/Task/TaskTabIncidentManagerHeader/TasktabIncidentManagerHeaderNewFromTask';
import { TestCaseResolutionStatusTypes } from '../generated/tests/testCaseResolutionStatus';
import { getListTestCaseIncidentByStateId } from '../rest/incidentManagerAPI';
import { Task, TaskEntityType } from '../rest/tasksAPI';
import { renderWithQueryClient } from '../test/unit/test-utils';
import { showErrorToast } from '../utils/ToastUtils';
import {
  getIncidentStateId,
  INCIDENT_HISTORY_QUERY_KEY,
  useIncidentHistory,
} from './useIncidentHistory';

jest.mock('../rest/incidentManagerAPI', () => ({
  getListTestCaseIncidentByStateId: jest.fn(),
}));

jest.mock('../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

jest.mock(
  '../components/DataQuality/IncidentManager/Severity/Severity.component',
  () => () => null
);

jest.mock(
  '../components/common/RichTextEditor/RichTextEditorPreviewerV1',
  () => () => null
);

const history = getListTestCaseIncidentByStateId as jest.Mock;

const IncidentHistoryConsumer = ({ readOnly }: { readOnly?: boolean }) => {
  const [stateId, setStateId] = useState<string>();
  const { statuses, hasMore, loadMore, addStatuses } = useIncidentHistory(
    stateId,
    !readOnly
  );
  const latest = statuses[statuses.length - 1];

  return (
    <>
      <button onClick={() => setStateId('first')}>first</button>
      <button onClick={() => setStateId('second')}>second</button>
      <button onClick={() => setStateId(undefined)}>clear</button>
      <button
        onClick={() =>
          addStatuses([
            {
              ...latest,
              testCaseResolutionStatusType:
                TestCaseResolutionStatusTypes.Resolved,
            },
          ])
        }>
        resolve
      </button>
      {hasMore && <button onClick={loadMore}>older</button>}
      <output data-testid="incident-latest-status">
        {latest?.testCaseResolutionStatusType}
      </output>
      <output data-testid="incident-rows">
        {statuses.map((row) => row.id).join(',')}
      </output>
    </>
  );
};

describe('getIncidentStateId', () => {
  it('reads the stateId of an incident task only', () => {
    expect(
      getIncidentStateId({
        id: 'task',
        type: TaskEntityType.TestCaseResolution,
      } as Task)
    ).toBe('task');
    expect(
      getIncidentStateId({
        id: 'task',
        type: TaskEntityType.TestCaseResolution,
        payload: { testCaseResolutionStatusId: 'state' },
      } as unknown as Task)
    ).toBe('state');
    expect(
      getIncidentStateId({
        id: 'task',
        type: TaskEntityType.DescriptionUpdate,
      } as Task)
    ).toBeUndefined();
    expect(getIncidentStateId()).toBeUndefined();
  });
});

describe('useIncidentHistory', () => {
  beforeEach(() => {
    history.mockReset();
    (showErrorToast as jest.Mock).mockReset();
  });

  it('loads older steps through the header control while keeping the latest status', async () => {
    let finishOlder: (value: unknown) => void = () => {};
    history
      .mockResolvedValueOnce({
        data: [
          {
            id: 'resolved',
            timestamp: 300,
            testCaseResolutionStatusType:
              TestCaseResolutionStatusTypes.Resolved,
            testCaseResolutionStatusDetails: {
              testCaseFailureReason: 'FalsePositive',
            },
          },
          {
            id: 'assigned',
            timestamp: 200,
            testCaseResolutionStatusType:
              TestCaseResolutionStatusTypes.Assigned,
          },
        ],
        paging: { after: 'older', total: 4 },
      })
      .mockReturnValueOnce(
        new Promise((resolve) => {
          finishOlder = resolve;
        })
      );
    renderWithQueryClient(
      <TaskTabIncidentManagerHeaderNewFromTask
        task={
          {
            id: 'incident-history',
            type: TaskEntityType.TestCaseResolution,
          } as Task
        }
      />
    );
    const steps = screen.getByTestId('task-resolution-steps');
    await waitFor(() =>
      expect(
        within(steps)
          .getAllByText(/^(Assigned|Resolved)$/)
          .map((node) => node.textContent)
      ).toEqual(['Assigned', 'Resolved'])
    );

    expect(screen.getByTestId('failure-reason')).toHaveTextContent(
      'FalsePositive'
    );

    const loadMore = screen.getByRole('button', { name: 'label.load-more' });
    fireEvent.click(loadMore);
    await waitFor(() => expect(loadMore).toBeDisabled());

    expect(history).toHaveBeenLastCalledWith(
      'incident-history',
      expect.objectContaining({ after: 'older' })
    );

    await act(async () =>
      finishOlder({
        data: [
          {
            id: 'ack',
            timestamp: 100,
            testCaseResolutionStatusType: TestCaseResolutionStatusTypes.ACK,
          },
          {
            id: 'new',
            timestamp: 0,
            testCaseResolutionStatusType: TestCaseResolutionStatusTypes.New,
          },
        ],
        paging: { total: 4 },
      })
    );
    await waitFor(() =>
      expect(
        within(steps)
          .getAllByText(/^(New|Ack|Assigned|Resolved)$/)
          .map((node) => node.textContent)
      ).toEqual(['New', 'Ack', 'Assigned', 'Resolved'])
    );

    expect(screen.getByTestId('failure-reason')).toHaveTextContent(
      'FalsePositive'
    );
    expect(
      screen.queryByRole('button', { name: 'label.load-more' })
    ).not.toBeInTheDocument();
  });

  it('orders older pages chronologically and drops repeated records', async () => {
    history
      .mockResolvedValueOnce({
        data: [
          { id: 'd', timestamp: 4 },
          { id: 'c', timestamp: 3 },
        ],
        paging: { after: 'older-page', total: 4 },
      })
      .mockResolvedValueOnce({
        data: [
          { id: 'c', timestamp: 3 },
          { id: 'b', timestamp: 2 },
          { id: 'a', timestamp: 1 },
        ],
        paging: { total: 4 },
      });
    renderWithQueryClient(<IncidentHistoryConsumer />);
    fireEvent.click(screen.getByText('first'));
    await waitFor(() =>
      expect(screen.getByTestId('incident-rows')).toHaveTextContent('c,d')
    );
    fireEvent.click(screen.getByText('older'));
    await waitFor(() =>
      expect(screen.getByTestId('incident-rows')).toHaveTextContent('a,b,c,d')
    );

    expect(screen.queryByText('older')).not.toBeInTheDocument();
  });

  it('keeps the added status when it repeats an existing record id', async () => {
    history.mockResolvedValueOnce({
      data: [
        {
          id: 'r',
          timestamp: 3,
          testCaseResolutionStatusType: TestCaseResolutionStatusTypes.Assigned,
        },
      ],
      paging: { total: 1 },
    });
    renderWithQueryClient(<IncidentHistoryConsumer />);
    fireEvent.click(screen.getByText('first'));
    await waitFor(() =>
      expect(screen.getByTestId('incident-latest-status')).toHaveTextContent(
        'Assigned'
      )
    );
    fireEvent.click(screen.getByText('resolve'));
    await waitFor(() =>
      expect(screen.getByTestId('incident-latest-status')).toHaveTextContent(
        'Resolved'
      )
    );

    expect(screen.getByTestId('incident-rows')).toHaveTextContent(/^r$/);
  });

  it('shows only the selected incident when an earlier one answers late', async () => {
    let resolveOld: (value: unknown) => void = () => {};
    history
      .mockReturnValueOnce(
        new Promise((resolve) => {
          resolveOld = resolve;
        })
      )
      .mockResolvedValueOnce({
        data: [{ id: 'new', timestamp: 3 }],
        paging: { total: 1 },
      });
    renderWithQueryClient(<IncidentHistoryConsumer />);
    fireEvent.click(screen.getByText('first'));
    fireEvent.click(screen.getByText('second'));
    await waitFor(() =>
      expect(screen.getByTestId('incident-rows')).toHaveTextContent('new')
    );
    await act(async () =>
      resolveOld({
        data: [{ id: 'stale', timestamp: 1 }],
        paging: { after: 'stale' },
      })
    );

    expect(screen.getByTestId('incident-rows')).toHaveTextContent('new');
    expect(screen.queryByText('older')).not.toBeInTheDocument();

    fireEvent.click(screen.getByText('clear'));

    expect(screen.getByTestId('incident-rows')).toBeEmptyDOMElement();
  });

  it('reads without fetching when disabled, and still takes added statuses', async () => {
    renderWithQueryClient(<IncidentHistoryConsumer readOnly />);
    fireEvent.click(screen.getByText('first'));
    fireEvent.click(screen.getByText('resolve'));

    await waitFor(() =>
      expect(screen.getByTestId('incident-latest-status')).toHaveTextContent(
        'Resolved'
      )
    );

    expect(history).not.toHaveBeenCalled();
  });

  it('drops added statuses when there is no incident to add them to', () => {
    const { queryClient } = renderWithQueryClient(
      <IncidentHistoryConsumer readOnly />
    );
    fireEvent.click(screen.getByText('resolve'));

    expect(
      queryClient.getQueryData([INCIDENT_HISTORY_QUERY_KEY, undefined])
    ).toBeUndefined();
  });

  it('shows one error toast when a page fails', async () => {
    const error = new Error('boom');
    history.mockRejectedValueOnce(error);
    renderWithQueryClient(<IncidentHistoryConsumer />);
    fireEvent.click(screen.getByText('first'));

    await waitFor(() => expect(showErrorToast).toHaveBeenCalledWith(error));

    expect(showErrorToast).toHaveBeenCalledTimes(1);
    expect(screen.getByTestId('incident-rows')).toBeEmptyDOMElement();
  });
});
