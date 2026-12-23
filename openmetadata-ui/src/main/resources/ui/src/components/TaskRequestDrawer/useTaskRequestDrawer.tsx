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
import { lazy, Suspense, useCallback, useMemo, useState } from 'react';
import { TaskRequestTarget } from './TaskRequestDrawer.interface';

const TaskRequestDrawer = lazy(() => import('./TaskRequestDrawer'));

interface TaskRequestState {
  target: TaskRequestTarget;
  key: number;
  open: boolean;
}

export const useTaskRequestDrawer = () => {
  const [request, setRequest] = useState<TaskRequestState>();

  const openTaskRequest = useCallback(
    (target: TaskRequestTarget) =>
      setRequest((previous) => ({
        target,
        key: (previous?.key ?? 0) + 1,
        open: true,
      })),
    []
  );

  const handleClose = useCallback(
    () => setRequest((previous) => previous && { ...previous, open: false }),
    []
  );

  const taskRequestDrawer = useMemo(
    () =>
      request && (
        <Suspense fallback={null}>
          <TaskRequestDrawer
            key={request.key}
            open={request.open}
            target={request.target}
            onClose={handleClose}
          />
        </Suspense>
      ),
    [request, handleClose]
  );

  return { openTaskRequest, taskRequestDrawer };
};
