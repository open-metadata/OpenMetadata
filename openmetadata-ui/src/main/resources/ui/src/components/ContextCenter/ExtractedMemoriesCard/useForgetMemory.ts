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
import { AxiosError } from 'axios';
import { useCallback, useState } from 'react';
import { queryClient } from '../../../queryClient';
import {
  deleteContextMemory,
  restoreContextMemory,
} from '../../../rest/contextMemoryAPI';
import { CONTEXT_CENTER_MEMORIES_COUNT_QUERY_KEY } from '../../../utils/ContextCenterQueryKeys';
import { showErrorToast } from '../../../utils/ToastUtils';

/**
 * Forgetting a memory archives it, so agents stop using it; undoing restores it. The forgotten ids
 * are kept here so a row can offer Undo in place until the list is read again.
 */
export const useForgetMemory = () => {
  const [forgottenIds, setForgottenIds] = useState<ReadonlySet<string>>(
    new Set()
  );

  const apply = useCallback(
    async (write: Promise<unknown>, id: string, isForgotten: boolean) => {
      try {
        await write;
        setForgottenIds((current) => {
          const next = new Set(current);
          if (isForgotten) {
            next.add(id);
          } else {
            next.delete(id);
          }

          return next;
        });
        void queryClient.invalidateQueries({
          queryKey: CONTEXT_CENTER_MEMORIES_COUNT_QUERY_KEY,
        });
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    []
  );

  const forget = useCallback(
    (id: string) => apply(deleteContextMemory(id), id, true),
    [apply]
  );
  const undoForget = useCallback(
    (id: string) => apply(restoreContextMemory(id), id, false),
    [apply]
  );

  return { forgottenIds, forget, undoForget };
};
