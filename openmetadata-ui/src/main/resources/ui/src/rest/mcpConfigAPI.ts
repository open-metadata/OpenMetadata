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

import { MCPToolPolicy } from '../generated/api/mcp/mcpToolPolicy';
import { MCPToolStatus } from '../generated/api/mcp/mcpToolStatus';
import { OauthClient } from '../generated/api/mcp/oauthClient';
import { MCPConfiguration } from '../generated/configuration/mcpConfiguration';
import axiosClient from './axiosClient';

/**
 * The MCP server reads its configuration from the `mcpConfiguration` system setting, not from the
 * MCP app entity. These dedicated endpoints are used instead of the generic `/system/settings`
 * route because only they validate, audit, invalidate the settings cache, and reload the security
 * system without a server restart.
 *
 * Reads return the server's `ETag` as `version`; passing it back on a save sends `If-Match`, so a
 * save based on a stale read fails with 412 instead of overwriting another admin's change.
 */
export interface Versioned<T> {
  data: T;
  version?: string;
}

const versionOf = (headers: unknown): string | undefined => {
  const etag = (headers as Record<string, unknown> | undefined)?.etag;

  return typeof etag === 'string' ? etag : undefined;
};

const ifMatch = (version?: string) =>
  version ? { headers: { 'If-Match': version } } : undefined;

export const getMcpConfigWithVersion = async (): Promise<
  Versioned<MCPConfiguration>
> => {
  const response = await axiosClient.get<MCPConfiguration>(
    '/system/mcp/config'
  );

  return { data: response.data, version: versionOf(response.headers) };
};

export const getMcpConfig = async (): Promise<MCPConfiguration> =>
  (await getMcpConfigWithVersion()).data;

export const getMcpTools = async () => {
  const response = await axiosClient.get<string[]>('/system/mcp/tools');

  return response.data;
};

export const getMcpToolStatuses = async (): Promise<
  Versioned<MCPToolStatus[]>
> => {
  const response = await axiosClient.get<MCPToolStatus[]>(
    '/system/mcp/tools/status'
  );

  return { data: response.data, version: versionOf(response.headers) };
};

export const getMcpToolPolicy = async (): Promise<Versioned<MCPToolPolicy>> => {
  const response = await axiosClient.get<MCPToolPolicy>(
    '/system/mcp/tools/policy'
  );

  return { data: response.data, version: versionOf(response.headers) };
};

export interface McpToolPolicyState {
  policy: MCPToolPolicy;
  statuses: MCPToolStatus[];
  version?: string;
}

/**
 * Loads the effective tool policy with its `version`, then the tool statuses. The order is what
 * makes `version` safe to echo: the statuses are never older than the version, so if another admin
 * saved in between, the save answers 412 rather than overwriting their change. The policy carries
 * `disabledTools` entries for tools this panel does not list (not offered, or RDF tools with RDF
 * off), so a save keeps them.
 */
export const getMcpToolPolicyState = async (): Promise<McpToolPolicyState> => {
  const { data: policy, version } = await getMcpToolPolicy();
  const { data: statuses } = await getMcpToolStatuses();

  return { policy, statuses, version };
};

export const updateMcpToolPolicy = async (
  payload: MCPToolPolicy,
  version?: string
): Promise<Versioned<MCPToolPolicy>> => {
  const response = await axiosClient.put<MCPToolPolicy>(
    '/system/mcp/tools/policy',
    payload,
    ifMatch(version)
  );

  return { data: response.data, version: versionOf(response.headers) };
};

export const updateMcpConfigWithVersion = async (
  payload: MCPConfiguration,
  version?: string
): Promise<Versioned<MCPConfiguration>> => {
  const response = await axiosClient.put<MCPConfiguration>(
    '/system/mcp/config',
    payload,
    ifMatch(version)
  );

  return { data: response.data, version: versionOf(response.headers) };
};

export const updateMcpConfig = async (
  payload: MCPConfiguration
): Promise<MCPConfiguration> =>
  (await updateMcpConfigWithVersion(payload)).data;

export const getMcpClients = async (after = '', limit = 25) => {
  const response = await axiosClient.get<OauthClient[]>('/mcp/clients', {
    params: { after, limit },
  });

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
