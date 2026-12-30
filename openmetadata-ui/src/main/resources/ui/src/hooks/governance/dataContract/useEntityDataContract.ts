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
import { useQuery } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { HTTP_STATUS_CODE } from '../../../constants/Auth.constants';
import { EntityType, TabSpecificField } from '../../../enums/entity.enum';
import { DataContract } from '../../../generated/entity/data/dataContract';
import { ContractExecutionStatus } from '../../../generated/type/contractExecutionStatus';
import { getContractByEntityId } from '../../../rest/contractAPI';

export const ENTITY_DATA_CONTRACT_QUERY_KEY = 'entity-data-contract';
export const CONTRACT_RUN_POLL_INTERVAL_MS = 5000;
export const CONTRACT_RUN_SLOW_POLL_INTERVAL_MS = 30 * 1000;
const CONTRACT_RUN_FAST_POLL_WINDOW_MS = 5 * 60 * 1000;

// A result can stay Running for good (the DQ pipeline never reports back), so
// polling gives up after this; a reload still shows whatever it became.
// ADR:2026-12-01-a-running-data-contract-is-polled-for-at-most-an-hour
export const CONTRACT_RUN_POLL_LIMIT_MS = 60 * 60 * 1000;

// The header and the Contract tab read one cached contract, so both ask for the
// fields the tab shows.
const CONTRACT_FIELDS = [TabSpecificField.OWNERS, TabSpecificField.REVIEWERS];

export const getEntityDataContractQueryKey = (
  entityId?: string,
  entityType?: EntityType
) => [ENTITY_DATA_CONTRACT_QUERY_KEY, entityType, entityId] as const;

// An asset without a contract answers 404; that is "no contract", not a failure,
// and resolving to null lets a deleted contract replace the cached one.
const fetchEntityDataContract = async (
  entityId: string,
  entityType: EntityType
): Promise<DataContract | null> => {
  try {
    return await getContractByEntityId(entityId, entityType, CONTRACT_FIELDS);
  } catch (error) {
    if ((error as AxiosError).response?.status === HTTP_STATUS_CODE.NOT_FOUND) {
      return null;
    }

    throw error;
  }
};

/** The asset is visible but its contract is not: the user lacks ViewAll on the asset. */
export const isContractForbidden = (error: unknown) =>
  (error as AxiosError | null)?.response?.status === HTTP_STATUS_CODE.FORBIDDEN;

export const isContractRunning = (contract?: DataContract | null) =>
  contract?.latestResult?.status === ContractExecutionStatus.Running;

/** How often to re-read a contract: often just after a run starts, rarely later, never once it is old or finished. */
export const getContractRunPollInterval = (
  contract: DataContract | null | undefined,
  now: number
): number | false => {
  const startedAt = contract?.latestResult?.timestamp;
  const runAge = startedAt === undefined ? Infinity : now - startedAt;
  let interval: number | false = false;

  if (isContractRunning(contract) && runAge < CONTRACT_RUN_POLL_LIMIT_MS) {
    interval =
      runAge < CONTRACT_RUN_FAST_POLL_WINDOW_MS
        ? CONTRACT_RUN_POLL_INTERVAL_MS
        : CONTRACT_RUN_SLOW_POLL_INTERVAL_MS;
  }

  return interval;
};

/**
 * The data contract that applies to an asset. While its latest run is Running
 * (the backend keeps it so until the DQ pipeline reports back) the contract is
 * polled, so every reader of this query sees the run start and finish without
 * a reload.
 */
export const useEntityDataContract = (
  entityId?: string,
  entityType?: EntityType
) =>
  useQuery({
    queryKey: getEntityDataContractQueryKey(entityId, entityType),
    queryFn: () =>
      fetchEntityDataContract(entityId ?? '', entityType ?? EntityType.TABLE),
    enabled: Boolean(entityId && entityType),
    refetchInterval: (query) =>
      getContractRunPollInterval(query.state.data, Date.now()),
  });
