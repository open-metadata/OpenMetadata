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
import { act, renderHook } from '@testing-library/react';
import { AxiosError } from 'axios';
import { ReactNode } from 'react';
import { EntityType } from '../../../enums/entity.enum';
import { DataContract } from '../../../generated/entity/data/dataContract';
import { ContractExecutionStatus } from '../../../generated/type/contractExecutionStatus';
import { getContractByEntityId } from '../../../rest/contractAPI';
import { runQueryNotificationsSynchronously } from '../../../test/unit/test-utils';
import {
  CONTRACT_RUN_POLL_INTERVAL_MS,
  CONTRACT_RUN_POLL_LIMIT_MS,
  CONTRACT_RUN_SLOW_POLL_INTERVAL_MS,
  getContractRunPollInterval,
  useEntityDataContract,
} from './useEntityDataContract';

jest.mock('../../../rest/contractAPI', () => ({
  getContractByEntityId: jest.fn(),
}));

const mockGetContract = getContractByEntityId as jest.Mock;

const contractWithStatus = (
  status: ContractExecutionStatus,
  timestamp = Date.now()
): DataContract =>
  ({
    id: 'contract-1',
    name: 'contract',
    latestResult: { resultId: `result-${status}`, status, timestamp },
  } as DataContract);

const renderUseEntityDataContract = (entityId?: string) => {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  });
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
  );

  return renderHook(() => useEntityDataContract(entityId, EntityType.TABLE), {
    wrapper,
  });
};

const settle = () =>
  act(async () => {
    await jest.advanceTimersByTimeAsync(0);
  });

const advancePollInterval = () =>
  act(async () => {
    await jest.advanceTimersByTimeAsync(CONTRACT_RUN_POLL_INTERVAL_MS);
  });

describe('useEntityDataContract', () => {
  runQueryNotificationsSynchronously();

  beforeEach(() => {
    mockGetContract.mockReset();
  });

  it('polls a running contract until its run finishes, then stops', async () => {
    mockGetContract
      .mockResolvedValueOnce(
        contractWithStatus(ContractExecutionStatus.Running)
      )
      .mockResolvedValueOnce(
        contractWithStatus(ContractExecutionStatus.Running)
      )
      .mockResolvedValue(contractWithStatus(ContractExecutionStatus.Success));

    const { result } = renderUseEntityDataContract('table-1');
    await settle();

    expect(result.current.data?.latestResult?.status).toBe(
      ContractExecutionStatus.Running
    );

    await advancePollInterval();

    expect(result.current.data?.latestResult?.status).toBe(
      ContractExecutionStatus.Running
    );

    await advancePollInterval();

    expect(result.current.data?.latestResult?.status).toBe(
      ContractExecutionStatus.Success
    );

    await advancePollInterval();
    await advancePollInterval();

    expect(mockGetContract).toHaveBeenCalledTimes(3);
    expect(mockGetContract).toHaveBeenCalledWith('table-1', EntityType.TABLE, [
      'owners',
      'reviewers',
    ]);
  });

  it('does not poll a contract whose latest run has finished', async () => {
    mockGetContract.mockResolvedValue(
      contractWithStatus(ContractExecutionStatus.Failed)
    );

    renderUseEntityDataContract('table-1');
    await settle();
    await advancePollInterval();
    await advancePollInterval();

    expect(mockGetContract).toHaveBeenCalledTimes(1);
  });

  it('stops polling a result that has been Running past the limit', async () => {
    mockGetContract.mockResolvedValue(
      contractWithStatus(
        ContractExecutionStatus.Running,
        Date.now() - CONTRACT_RUN_POLL_LIMIT_MS
      )
    );

    renderUseEntityDataContract('table-1');
    await settle();
    await advancePollInterval();
    await advancePollInterval();

    expect(mockGetContract).toHaveBeenCalledTimes(1);
  });

  it('reads an asset without a contract as null, not as an error', async () => {
    mockGetContract.mockRejectedValue(
      new AxiosError('Not found', '404', undefined, undefined, {
        status: 404,
      } as AxiosError['response'])
    );

    const { result } = renderUseEntityDataContract('table-1');
    await settle();

    expect(result.current.isError).toBe(false);
    expect(result.current.data).toBeNull();
  });

  it('reports any other failure as an error', async () => {
    mockGetContract.mockRejectedValue(
      new AxiosError('Server error', '500', undefined, undefined, {
        status: 500,
      } as AxiosError['response'])
    );

    const { result } = renderUseEntityDataContract('table-1');
    await settle();

    expect(result.current.isError).toBe(true);
    expect(result.current.data).toBeUndefined();
  });

  it('does not fetch before the asset id is known', async () => {
    renderUseEntityDataContract(undefined);
    await settle();

    expect(mockGetContract).not.toHaveBeenCalled();
  });
});

describe('getContractRunPollInterval', () => {
  const now = 10 * CONTRACT_RUN_POLL_LIMIT_MS;
  const runningFor = (ms: number) =>
    contractWithStatus(ContractExecutionStatus.Running, now - ms);

  it('polls often just after a run starts', () => {
    expect(getContractRunPollInterval(runningFor(1000), now)).toBe(
      CONTRACT_RUN_POLL_INTERVAL_MS
    );
  });

  it('backs off once a run has been going for a while', () => {
    expect(getContractRunPollInterval(runningFor(10 * 60 * 1000), now)).toBe(
      CONTRACT_RUN_SLOW_POLL_INTERVAL_MS
    );
  });

  it('gives up on a run older than the limit', () => {
    expect(
      getContractRunPollInterval(runningFor(CONTRACT_RUN_POLL_LIMIT_MS), now)
    ).toBe(false);
  });

  it('does not poll a finished run, a run without a start time, or no contract', () => {
    expect(
      getContractRunPollInterval(
        contractWithStatus(ContractExecutionStatus.Success, now),
        now
      )
    ).toBe(false);
    expect(
      getContractRunPollInterval(
        {
          latestResult: { status: ContractExecutionStatus.Running },
        } as DataContract,
        now
      )
    ).toBe(false);
    expect(getContractRunPollInterval(null, now)).toBe(false);
  });
});
