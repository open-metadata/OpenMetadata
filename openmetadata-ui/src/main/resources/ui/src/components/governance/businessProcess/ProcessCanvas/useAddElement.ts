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

import { DragEvent, useCallback } from 'react';
import { useReactFlow, useStoreApi } from 'reactflow';
import { BpmnDiagram, BpmnModel, Point } from './bpmn.types';
import { AddKind, ADD_KIND_SIZES } from './bpmnEdit.constants';
import { containerAt } from './bpmnFlow.utils';
import { isContainerKind } from './ProcessCanvas.graph';
import { ProcessCanvasEdit } from './ProcessCanvas.types';
import { PALETTE_DRAG_TYPE } from './ProcessPalette';

const isAddKind = (kind: string): kind is AddKind => kind in ADD_KIND_SIZES;

interface AddElementOptions {
  edit?: ProcessCanvasEdit;
  model: BpmnModel;
  diagram: BpmnDiagram;
  selectedElementId?: string;
  /** called just before an element is added, so the owner can follow the new selection */
  onBeforeAdd?: () => void;
}

/** A new lane goes into the selected pool when there is one; anything else into the container under the point. */
const containerFor = (
  model: BpmnModel,
  diagram: BpmnDiagram,
  selectedElementId: string | undefined,
  kind: AddKind,
  center: Point
) => {
  const container = containerAt(model, diagram, center);
  const selected = model.shapes.get(selectedElementId ?? '');
  const selectedPool =
    selected && isContainerKind(selected.kind) ? selected.id : undefined;

  return kind === 'lane' ? selectedPool ?? container : container;
};

/** Adding from the palette: a drop lands centred on the pointer, a click at the centre of the visible canvas. */
export const useAddElement = ({
  edit,
  model,
  diagram,
  selectedElementId,
  onBeforeAdd,
}: AddElementOptions) => {
  const { screenToFlowPosition } = useReactFlow();
  const store = useStoreApi();

  const addAt = useCallback(
    (kind: AddKind, at: Point) => {
      const center = { x: Math.round(at.x), y: Math.round(at.y) };
      onBeforeAdd?.();
      edit?.onAdd(
        kind,
        center,
        containerFor(model, diagram, selectedElementId, kind, center)
      );
    },
    [edit, model, diagram, selectedElementId, onBeforeAdd]
  );

  const handleAddAtCenter = useCallback(
    (kind: AddKind) => {
      const {
        width,
        height,
        transform: [x, y, zoom],
      } = store.getState();
      addAt(kind, { x: (width / 2 - x) / zoom, y: (height / 2 - y) / zoom });
    },
    [addAt, store]
  );

  const handleDrop = (event: DragEvent<HTMLElement>) => {
    const kind = event.dataTransfer.getData(PALETTE_DRAG_TYPE);
    if (edit && isAddKind(kind)) {
      event.preventDefault();
      addAt(kind, screenToFlowPosition({ x: event.clientX, y: event.clientY }));
    }
  };

  return { handleAddAtCenter, handleDrop };
};
