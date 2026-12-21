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
  INITIAL_PAGING_VALUE,
  NO_DATA_PLACEHOLDER,
} from '../../../../../constants/constants';
import { MCPConnection } from '../../../../../generated/api/mcp/mcpConnection';
import { Paging } from '../../../../../generated/type/paging';
import { formatDateTime } from '../../../../../utils/date-time/DateTimeUtils';

/** The server lists one row per user and OAuth client, and one per user and client label. */
export const getConnectionRowId = (connection: MCPConnection) =>
  [
    connection.userName,
    connection.kind,
    connection.clientId ?? connection.clientName,
    // One user can have a row per bot that called as them.
    connection.botName,
  ].join('|');

/** An OAuth row carries calls only when its grant made some in the window. */
export const getConnectionCalls = (connection: MCPConnection) =>
  connection.calls ?? NO_DATA_PLACEHOLDER;

export const getConnectionClient = (connection?: MCPConnection) =>
  connection?.clientName ?? connection?.clientId ?? NO_DATA_PLACEHOLDER;

export const formatConnectionTime = (timestamp?: number) =>
  timestamp == null ? NO_DATA_PLACEHOLDER : formatDateTime(timestamp);

/**
 * The pager for the page shown. A page that failed to load has no paging, but past the first page
 * Previous must still lead back, so it gets one that ends at the current page and offers no Next.
 */
export const getConnectionsPaging = (
  paging: Paging | undefined,
  currentPage: number,
  pageSize: number
): Paging | undefined =>
  paging ??
  (currentPage > INITIAL_PAGING_VALUE
    ? { total: currentPage * pageSize }
    : undefined);
