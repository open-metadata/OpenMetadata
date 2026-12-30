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

import { Paging } from '../../../../../generated/type/paging';

/**
 * The API pages forward only. Previous goes back through the cursors the table keeps, so
 * `before` just has to be set for NextPrevious to enable it. A page that failed to load has
 * no paging, and still gets one so Previous can leave it.
 */
export const withPreviousPage = (
  paging: Paging = { total: 0 },
  cursorDepth: number
): Paging => ({
  ...paging,
  before: cursorDepth > 1 ? String(cursorDepth - 1) : undefined,
});
