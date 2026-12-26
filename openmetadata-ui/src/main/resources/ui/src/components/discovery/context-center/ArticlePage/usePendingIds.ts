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

import { useMemo, useRef } from 'react';

/** What is being stored right now, so that a second click does not store it again. */
export const usePendingIds = () => {
  const pending = useRef(new Set<string>());

  return useMemo(
    () => ({
      leaveOut: (ids: string[]) => ids.filter((id) => !pending.current.has(id)),
      run: async (ids: string[], store: () => Promise<void>) => {
        ids.forEach((id) => pending.current.add(id));
        try {
          await store();
        } finally {
          ids.forEach((id) => pending.current.delete(id));
        }
      },
    }),
    []
  );
};
