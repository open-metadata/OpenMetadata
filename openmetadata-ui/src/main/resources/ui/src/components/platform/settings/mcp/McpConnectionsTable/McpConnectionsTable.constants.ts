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

import { ConnectionKind } from '../../../../../generated/api/mcp/mcpConnection';

export const MCP_CONNECTIONS_QUERY_KEY = 'mcp-connections';

export enum RevokeScope {
  CLIENT = 'client',
  USER = 'user',
  PERSONAL_ACCESS_TOKENS = 'personalAccessTokens',
}

export const REVOKE_ACTION_LABEL: Record<RevokeScope, string> = {
  [RevokeScope.CLIENT]: 'label.mcp-revoke-access',
  [RevokeScope.USER]: 'label.mcp-revoke-all-sign-ins',
  [RevokeScope.PERSONAL_ACCESS_TOKENS]:
    'label.mcp-revoke-personal-access-tokens',
};

export const REVOKE_CONFIRMATION: Record<
  RevokeScope,
  { header: string; body: string; done: string }
> = {
  [RevokeScope.CLIENT]: {
    header: 'label.mcp-revoke-access',
    body: 'message.mcp-revoke-connection-confirm',
    done: 'message.mcp-sign-in-revoked',
  },
  [RevokeScope.USER]: {
    header: 'label.mcp-revoke-all-sign-ins',
    body: 'message.mcp-revoke-user-confirm',
    done: 'message.mcp-sign-in-revoked',
  },
  [RevokeScope.PERSONAL_ACCESS_TOKENS]: {
    header: 'label.mcp-revoke-personal-access-tokens',
    body: 'message.mcp-revoke-personal-access-tokens-confirm',
    done: 'message.mcp-personal-access-tokens-revoked',
  },
};

export const CONNECTION_KIND_LABEL: Record<ConnectionKind, string> = {
  [ConnectionKind.OAuth]: 'label.oauth',
  [ConnectionKind.PersonalAccessToken]: 'label.personal-access-token',
  [ConnectionKind.Bot]: 'label.bot',
  [ConnectionKind.Unknown]: 'label.unknown',
};
