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

import { MCPConnectionList } from '../generated/api/mcp/mcpConnectionList';
import { OauthClient } from '../generated/api/mcp/oauthClient';
import { MCPConfiguration } from '../generated/configuration/mcpConfiguration';
import { PagingResponse } from '../interface/common/paging.interface';
import axiosClient from './axiosClient';

/**
 * The MCP server reads its configuration from the `mcpConfiguration` system setting, not from the
 * MCP app entity. These dedicated endpoints are used instead of the generic `/system/settings`
 * route because only they invalidate the settings cache and call `reloadSecuritySystem()`, which
 * is what applies a change without a server restart.
 */
export const getMcpConfig = async () => {
  const response = await axiosClient.get<MCPConfiguration>(
    '/system/mcp/config'
  );

  return response.data;
};

export const getMcpTools = async () => {
  const response = await axiosClient.get<string[]>('/system/mcp/tools');

  return response.data;
};

export const updateMcpConfig = async (payload: MCPConfiguration) => {
  const response = await axiosClient.put<MCPConfiguration>(
    '/system/mcp/config',
    payload
  );

  return response.data;
};

export const getMcpClients = async (after = '', limit = 25) => {
  const response = await axiosClient.get<PagingResponse<OauthClient[]>>(
    '/mcp/clients',
    {
      params: { after, limit },
    }
  );

  return response.data;
};

export const revokeMcpClient = async (clientId: string) => {
  await axiosClient.delete(`/mcp/clients/${encodeURIComponent(clientId)}`);
};

export const revokeMcpClientTokens = async (clientId: string) => {
  await axiosClient.delete(
    `/mcp/clients/${encodeURIComponent(clientId)}/tokens`
  );
};

export const getMcpConnections = async (params: {
  limit: number;
  offset: number;
}) => {
  const response = await axiosClient.get<MCPConnectionList>(
    '/mcp/connections',
    { params }
  );

  return response.data;
};

export const revokeMcpUserGrants = async (userName: string) => {
  await axiosClient.delete(`/mcp/connections/${encodeURIComponent(userName)}`);
};

export const revokeMcpUserClientGrant = async (
  userName: string,
  clientId: string
) => {
  await axiosClient.delete(
    `/mcp/connections/${encodeURIComponent(
      userName
    )}/clients/${encodeURIComponent(clientId)}`
  );
};
