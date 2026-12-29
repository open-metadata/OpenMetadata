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

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, renderHook, waitFor } from '@testing-library/react';
import { ReactNode } from 'react';
import { Task } from '../../../../generated/entity/tasks/task';
import { TaskEntityType } from '../../../../rest/tasksAPI';

const mockGetTestCaseByFqn = jest.fn();
const mockGetIncidents = jest.fn();
const mockGetTable = jest.fn();

jest.mock('../../../../rest/testAPI', () => ({
  getTestCaseByFqn: (...args: unknown[]) => mockGetTestCaseByFqn(...args),
}));

jest.mock('../../../../rest/incidentManagerAPI', () => ({
  getListTestCaseIncidentByStateId: (...args: unknown[]) =>
    mockGetIncidents(...args),
}));

jest.mock('../../../../rest/tableAPI', () => ({
  getTableDetailsByFQN: (...args: unknown[]) => mockGetTable(...args),
}));

const mockGetLineageCount = jest.fn();
const mockGetEntityByFqn = jest.fn();

jest.mock('../../../../rest/lineageAPI', () => ({
  getLineageByEntityCount: (...args: unknown[]) => mockGetLineageCount(...args),
}));

jest.mock('../../../../utils/EntityByFqnUtils', () => ({
  getEntityByFqnUtil: (...args: unknown[]) => mockGetEntityByFqn(...args),
}));

import { useTaskAboutEntity } from './useTaskAboutEntity';

const queryClient = new QueryClient({
  defaultOptions: { queries: { retry: false } },
});

const wrapper = ({ children }: { children: ReactNode }) => (
  <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
);

const INCIDENT_TASK = {
  id: 't1',
  type: TaskEntityType.TestCaseResolution,
  about: {
    id: 'tc1',
    type: 'testCase',
    fullyQualifiedName: 'svc.db.sch.orders.row_count',
  },
} as unknown as Task;

beforeEach(() => {
  queryClient.clear();
  mockGetTestCaseByFqn.mockResolvedValue({
    id: 'tc1',
    name: 'row_count',
    entityLink: '<#E::table::svc.db.sch.orders>',
    testDefinition: { id: 'd1', name: 'tableRowCountToEqual' },
  });
  mockGetIncidents.mockResolvedValue({ data: [] });
  mockGetTable.mockResolvedValue({ tags: [] });
});

describe('useTaskAboutEntity', () => {
  // A batch approval is about its workflow definition, which has no asset
  // context or lineage to fetch.
  it('fetches nothing for a batch approval', () => {
    const { result } = renderHook(
      () =>
        useTaskAboutEntity({
          id: 't2',
          type: 'BatchApproval',
          about: {
            id: 'wf1',
            type: 'workflowDefinition',
            fullyQualifiedName: 'CertifyTables',
          },
        } as unknown as Task),
      { wrapper }
    );

    expect(result.current).toEqual({ about: undefined, isLoading: false });
    expect(mockGetEntityByFqn).not.toHaveBeenCalled();
    expect(mockGetLineageCount).not.toHaveBeenCalled();
  });

  // The incident tiles name the test type, which only the test definition
  // carries; the generic fetch handler asks for owners alone.
  it('asks for the test definition when the task is about a test case', async () => {
    const { result } = renderHook(() => useTaskAboutEntity(INCIDENT_TASK), {
      wrapper,
    });

    await waitFor(() => expect(result.current.about).toBeDefined());

    expect(mockGetTestCaseByFqn).toHaveBeenCalledWith(
      'svc.db.sch.orders.row_count',
      { fields: ['owners', 'testDefinition'] }
    );
    expect(result.current.about?.testCase?.testDefinition?.name).toBe(
      'tableRowCountToEqual'
    );
    expect(result.current.about?.testCaseTableFqn).toBe('svc.db.sch.orders');
  });

  // A background refetch keeps the cached tiles instead of flashing skeletons.
  it('stays loaded while it refetches data it already has', async () => {
    const { result } = renderHook(() => useTaskAboutEntity(INCIDENT_TASK), {
      wrapper,
    });
    await waitFor(() => expect(result.current.about).toBeDefined());

    act(() => {
      queryClient.invalidateQueries();
    });

    expect(result.current.isLoading).toBe(false);

    await waitFor(() => expect(mockGetTestCaseByFqn).toHaveBeenCalledTimes(2));

    expect(result.current.isLoading).toBe(false);
  });

  // The task carries no severity; the incident's latest status record does.
  it('reads the severity from the latest incident status', async () => {
    mockGetIncidents.mockResolvedValue({
      data: [
        { id: 's2', timestamp: 2, severity: 'Severity1' },
        { id: 's1', timestamp: 1, severity: 'Severity4' },
      ],
    });

    const { result } = renderHook(() => useTaskAboutEntity(INCIDENT_TASK), {
      wrapper,
    });

    await waitFor(() => expect(result.current.about).toBeDefined());

    expect(mockGetIncidents).toHaveBeenCalledWith('t1');
    expect(result.current.about?.incidentSeverity).toBe('Severity1');
    // Kept oldest first: it is the incident's timeline.
    expect(
      result.current.about?.incidentStatuses?.map((status) => status.timestamp)
    ).toEqual([1, 2]);
  });

  // Pre-upgrade records sit under the payload id, later ones under the task id.
  describe('for an incident migrated from a thread', () => {
    const MIGRATED_TASK = {
      ...INCIDENT_TASK,
      payload: { testCaseResolutionStatusId: 'old-state' },
    } as unknown as Task;
    const user = (id: string) => ({ assignee: { id, type: 'user' } });
    const record = (timestamp: number, type: string, details?: object) => ({
      id: `s${timestamp}`,
      timestamp,
      testCaseResolutionStatusType: type,
      testCaseResolutionStatusDetails: details,
      severity: `Severity${timestamp}`,
    });
    const serveHistory = (before: object[], after: object[]) =>
      mockGetIncidents.mockImplementation(async (stateId: string) => ({
        data: [...(stateId === 't1' ? after : before)].reverse(),
      }));
    const OPENED = record(1, 'New');
    const ASSIGNED = record(2, 'Assigned', user('dana'));

    // The upgrade writes a second New, then repeats the last old step.
    it.each([
      ['an assigned incident', [OPENED, ASSIGNED], ASSIGNED],
      [
        'an acknowledged incident',
        [OPENED, record(2, 'Ack')],
        record(2, 'Ack'),
      ],
    ])(
      'hides the steps the upgrade repeated for %s',
      async (_, before, last) => {
        const resolved = record(5, 'Resolved');
        serveHistory(before, [
          record(3, 'New'),
          { ...last, id: 's4', timestamp: 4 },
          resolved,
        ]);

        const { result } = renderHook(() => useTaskAboutEntity(MIGRATED_TASK), {
          wrapper,
        });
        await waitFor(() => expect(result.current.about).toBeDefined());

        expect(result.current.about?.incidentStatuses).toEqual([
          ...before,
          resolved,
        ]);
      }
    );

    it('keeps a step a user made after the upgrade', async () => {
      const reassigned = record(4, 'Assigned', user('maria'));
      serveHistory([OPENED], [record(3, 'New'), reassigned]);

      const { result } = renderHook(() => useTaskAboutEntity(MIGRATED_TASK), {
        wrapper,
      });
      await waitFor(() => expect(result.current.about).toBeDefined());

      expect(result.current.about?.incidentStatuses).toEqual([
        OPENED,
        reassigned,
      ]);
    });

    it('reads the severity from the newest record, even a repeated one', async () => {
      serveHistory([OPENED], [record(3, 'New')]);

      const { result } = renderHook(() => useTaskAboutEntity(MIGRATED_TASK), {
        wrapper,
      });
      await waitFor(() => expect(result.current.about).toBeDefined());

      expect(result.current.about?.incidentStatuses).toEqual([OPENED]);
      expect(result.current.about?.incidentSeverity).toBe('Severity3');
    });

    it('shows no history rather than half of it when one read fails', async () => {
      mockGetIncidents.mockImplementation(async (stateId: string) => {
        if (stateId === 't1') {
          throw new Error('down');
        }

        return { data: [OPENED] };
      });

      const { result } = renderHook(() => useTaskAboutEntity(MIGRATED_TASK), {
        wrapper,
      });
      await waitFor(() => expect(result.current.about).toBeDefined());

      expect(result.current.about?.incidentStatuses).toBeUndefined();
      expect(result.current.about?.incidentSeverity).toBeUndefined();
    });
  });

  // A test case has no tier; the tested table's is the one that matters.
  it('takes the tier from the table the test runs against', async () => {
    mockGetTable.mockResolvedValue({ tags: [{ tagFQN: 'Tier.Tier1' }] });

    const { result } = renderHook(() => useTaskAboutEntity(INCIDENT_TASK), {
      wrapper,
    });

    await waitFor(() => expect(result.current.about).toBeDefined());

    expect(mockGetTable).toHaveBeenCalledWith('svc.db.sch.orders', {
      fields: 'tags',
    });
    expect(result.current.about?.tier?.tagFQN).toBe('Tier.Tier1');
  });

  it('still describes the test when the incident and table reads fail', async () => {
    mockGetIncidents.mockRejectedValue(new Error('down'));
    mockGetTable.mockRejectedValue(new Error('down'));

    const { result } = renderHook(() => useTaskAboutEntity(INCIDENT_TASK), {
      wrapper,
    });

    await waitFor(() => expect(result.current.about).toBeDefined());

    expect(result.current.about?.testCase?.name).toBe('row_count');
    expect(result.current.about?.incidentSeverity).toBeUndefined();
    expect(result.current.about?.tier).toBeUndefined();
  });
});
