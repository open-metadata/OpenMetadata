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

import { withPreviousPage } from './McpClientsTable.utils';

describe('withPreviousPage', () => {
  it('enables Previous only past the first page and keeps the server paging', () => {
    expect(withPreviousPage({ after: 'c', total: 7 }, 1)).toEqual({
      after: 'c',
      total: 7,
      before: undefined,
    });
    expect(withPreviousPage({ total: 7 }, 3).before).toBeTruthy();
  });

  it('gives a failed later page a way back', () => {
    expect(withPreviousPage(undefined, 2)).toEqual({ total: 0, before: '1' });
  });
});
