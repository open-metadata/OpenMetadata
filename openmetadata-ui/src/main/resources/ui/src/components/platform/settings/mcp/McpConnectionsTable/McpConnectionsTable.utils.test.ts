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

import { NO_DATA_PLACEHOLDER } from '../../../../../constants/constants';
import { ConnectionKind } from '../../../../../generated/api/mcp/mcpConnection';
import {
  formatConnectionTime,
  getConnectionCalls,
  getConnectionClient,
  getConnectionRowId,
  getConnectionsPaging,
} from './McpConnectionsTable.utils';

describe('McpConnectionsTable utils', () => {
  it('keeps an OAuth sign-in and the same users calls on separate rows', () => {
    const calls = {
      userName: 'alice',
      kind: ConnectionKind.Unknown,
      clientName: 'Claude',
    };

    expect(getConnectionRowId(calls)).not.toBe(
      getConnectionRowId({ ...calls, kind: ConnectionKind.OAuth })
    );
  });

  it('shows no call count where calls are not attributed', () => {
    const row = { userName: 'alice', kind: ConnectionKind.OAuth };

    expect(getConnectionCalls(row)).toBe(NO_DATA_PLACEHOLDER);
    expect(getConnectionCalls({ ...row, calls: 0 })).toBe(0);
  });

  it('names the client by its registered name, then its ID, else a placeholder', () => {
    const row = { userName: 'alice', kind: ConnectionKind.OAuth };

    expect(
      getConnectionClient({ ...row, clientId: 'c1', clientName: 'Claude' })
    ).toBe('Claude');
    expect(getConnectionClient({ ...row, clientId: 'c1' })).toBe('c1');
    expect(getConnectionClient(row)).toBe(NO_DATA_PLACEHOLDER);
  });

  it('shows a placeholder for a missing time', () => {
    expect(formatConnectionTime(undefined)).toBe(NO_DATA_PLACEHOLDER);
    expect(formatConnectionTime(1_700_000_000_000)).not.toBe(
      NO_DATA_PLACEHOLDER
    );
  });

  it('keeps a way back from a later page that failed, with no Next', () => {
    expect(getConnectionsPaging({ total: 40 }, 2, 25)).toEqual({ total: 40 });
    expect(getConnectionsPaging(undefined, 3, 25)).toEqual({ total: 75 });
    expect(getConnectionsPaging(undefined, 1, 25)).toBeUndefined();
  });
});
