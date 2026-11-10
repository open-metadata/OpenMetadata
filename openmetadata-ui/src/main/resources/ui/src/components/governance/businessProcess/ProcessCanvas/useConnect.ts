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
  MutableRefObject,
  PointerEvent as ReactPointerEvent,
  useCallback,
  useState,
} from 'react';
import { nodeIdAt, trackPointer } from './ProcessCanvas.pointer';
import { Connecting, ProcessCanvasEdit } from './ProcessCanvas.types';

const HANDLE_DRAG_TOLERANCE = 6;

interface ConnectOptions {
  edit?: ProcessCanvasEdit;
  selectedElementId?: string;
  stopTracking: MutableRefObject<(() => void) | undefined>;
}

/** Connecting two elements, by clicking Connect then the target or by dragging the pad's handle onto it. */
export const useConnect = ({
  edit,
  selectedElementId,
  stopTracking,
}: ConnectOptions) => {
  const [connecting, setConnecting] = useState<Connecting>();

  const finishConnect = useCallback(
    (targetId: string) => {
      if (connecting) {
        edit?.onConnect(connecting.from, targetId);
      }
      setConnecting(undefined);
    },
    [connecting, edit]
  );

  const cancelConnect = useCallback(() => setConnecting(undefined), []);

  const trackPointerTo = useCallback(
    (pointer: { x: number; y: number }) =>
      setConnecting((c) => c && { ...c, pointer }),
    []
  );

  const startHandleDrag = useCallback(
    (event: ReactPointerEvent<HTMLButtonElement>) => {
      if (!selectedElementId || event.button !== 0) {
        return;
      }
      event.preventDefault();
      event.stopPropagation();
      const from = selectedElementId;
      const start = { x: event.clientX, y: event.clientY };
      setConnecting({ from, pointer: start });
      stopTracking.current = trackPointer(
        (move) => trackPointerTo({ x: move.clientX, y: move.clientY }),
        (up) => {
          const distance =
            Math.abs(up.clientX - start.x) + Math.abs(up.clientY - start.y);
          if (distance <= HANDLE_DRAG_TOLERANCE) {
            return;
          }
          setConnecting(undefined);
          const target = nodeIdAt(up.clientX, up.clientY);
          if (target) {
            edit?.onConnect(from, target);
          }
        }
      );
    },
    [edit, selectedElementId, stopTracking, trackPointerTo]
  );

  return {
    connecting,
    setConnecting,
    cancelConnect,
    finishConnect,
    startHandleDrag,
    trackPointerTo,
  };
};
