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

import { AgentExecution } from '../generated/entity/ai/agentExecution';
import { MCPExecution } from '../generated/entity/ai/mcpExecution';
import { PagingResponse } from '../interface/common/paging.interface';
import APIClient from './axiosClient';

export const getRegistryExecutions = async (
  type: 'aiApplication' | 'mcpServer',
  id: string,
  signal: AbortSignal
) => {
  const isAgent = type === 'aiApplication';
  const { data } = await APIClient.get<
    PagingResponse<(AgentExecution | MCPExecution)[]>
  >(isAgent ? '/agentExecutions' : '/mcpExecutions', {
    params: { [isAgent ? 'agentId' : 'serverId']: id, limit: 25 },
    signal,
  });

  return data.data;
};
