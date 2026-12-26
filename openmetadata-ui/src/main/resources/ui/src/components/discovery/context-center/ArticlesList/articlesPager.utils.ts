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
import { sortBy } from 'lodash';

/** A page number, or the gap before the number that follows. */
export type PagerItem = { page: number } | { gapBefore: number };

/** The first page, the last, and the ones around the open page, with gaps between them. */
export const getPagerItems = (
  page: number,
  totalPages: number
): PagerItem[] => {
  const around = [1, page - 1, page, page + 1, totalPages].filter(
    (number) => number >= 1 && number <= totalPages
  );
  const shown = sortBy([...new Set(around)]);

  return shown.flatMap((number, index) =>
    index > 0 && number - shown[index - 1] > 1
      ? [{ gapBefore: number }, { page: number }]
      : [{ page: number }]
  );
};
