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

export const isContractRunning = (contract?: DataContract | null) =>
  contract?.latestResult?.status === ContractExecutionStatus.Running;

/**
 * The data contract that applies to an asset. While its latest run is Running
 * (the backend keeps it so until the DQ pipeline reports back) the contract is
 * polled, so every reader sees the run start and finish without a reload.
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
      isContractRunning(query.state.data)
        ? CONTRACT_RUN_POLL_INTERVAL_MS
        : false,
  });
