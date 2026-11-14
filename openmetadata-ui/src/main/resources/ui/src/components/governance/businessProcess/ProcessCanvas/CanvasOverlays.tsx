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
  PointerEvent as ReactPointerEvent,
  RefObject,
  useLayoutEffect,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { ReactFlowState, useStore } from 'reactflow';
import { shallow } from 'zustand/shallow';
import {
  BpmnDiagram,
  BpmnModel,
  EdgeInfo,
  Point,
  ShapeInfo,
} from './bpmn.types';
import { AddKind, FLOW_NODE_KINDS } from './bpmnEdit.constants';
import { BRAND_500 } from './BpmnGlyphs.constants';
import ContextPad from './ContextPad';
import ElementRename from './ElementRename';
import { Connecting, ProcessCanvasEdit, Renaming } from './ProcessCanvas.types';
import {
  accessibleName,
  renameAnchor,
  RenamePlacement,
  toScreen,
  Viewport,
} from './ProcessCanvas.utils';

const CONNECT_HINT = [
  'tw:pointer-events-none tw:absolute tw:top-3.5 tw:left-1/2 tw:-translate-x-1/2 tw:whitespace-nowrap',
  'tw:rounded-lg tw:bg-primary-solid tw:px-3 tw:py-1.5 tw:text-[13px]/5 tw:font-medium tw:text-white tw:shadow-lg',
].join(' ');
const MIN_RENAME_WIDTH = 160;
const LANE_RENAME_WIDTH = 200;

const viewportSelector = (state: ReactFlowState): Viewport => state.transform;

/** Only the overlays that place themselves on screen follow the viewport, so a zoom or pan re-renders them alone. */
const useViewport = () => useStore(viewportSelector, shallow);

const RENAME_PLACEMENT_CLASS: Record<RenamePlacement, string> = {
  center: 'tw:-translate-x-1/2 tw:-translate-y-1/2',
  below: 'tw:-translate-x-1/2 tw:mt-1',
  lane: '',
  edge: 'tw:-translate-x-1/2 tw:-translate-y-1/2',
};

interface PadOverlayProps {
  onAppend: (sourceId: string, kind: AddKind) => void;
  onDelete: (id: string) => void;
  model: BpmnModel;
  diagram: BpmnDiagram;
  selectedId: string;
  onConnect: () => void;
  onHandleDown: (event: ReactPointerEvent<HTMLButtonElement>) => void;
}

/** The context pad beside the selected shape; edges and elements without a shape have none. */
export const PadOverlay = ({
  onAppend,
  onDelete,
  model,
  diagram,
  selectedId,
  onConnect,
  onHandleDown,
}: PadOverlayProps) => {
  const viewport = useViewport();
  const shape = diagram.shapes.find((s) => s.elementId === selectedId);
  const info = model.shapes.get(selectedId);
  if (!shape || !info) {
    return null;
  }
  const { x, y, width, height } = shape.bounds;
  const corner = toScreen({ x: x + width, y }, viewport);

  return (
    <ContextPad
      canConnect={FLOW_NODE_KINDS.has(info.kind) && info.kind !== 'endEvent'}
      height={height * viewport[2]}
      right={corner.x}
      top={corner.y}
      zoom={viewport[2]}
      onAppend={(kind: AddKind) => onAppend(selectedId, kind)}
      onConnect={onConnect}
      onDelete={() => onDelete(selectedId)}
      onHandleDown={onHandleDown}
    />
  );
};

interface ConnectOverlayProps {
  connecting: Connecting;
  diagram: BpmnDiagram;
  hostRef: RefObject<HTMLElement>;
}

/** While connecting: a line from the source to the pointer and the hint on what to click. */
export const ConnectOverlay = ({
  connecting,
  diagram,
  hostRef,
}: ConnectOverlayProps) => {
  const { t } = useTranslation();
  const viewport = useViewport();
  const [host, setHost] = useState<Point>();
  useLayoutEffect(() => {
    const rect = hostRef.current?.getBoundingClientRect();
    setHost(rect && { x: rect.left, y: rect.top });
  }, [hostRef]);
  const source = diagram.shapes.find((s) => s.elementId === connecting.from);
  const { pointer } = connecting;
  const center: Point | undefined =
    source &&
    toScreen(
      {
        x: source.bounds.x + source.bounds.width / 2,
        y: source.bounds.y + source.bounds.height / 2,
      },
      viewport
    );

  return (
    <>
      {center && host && pointer && (
        <svg
          aria-hidden
          className="tw:pointer-events-none tw:absolute tw:inset-0 tw:size-full"
          data-testid="process-connect-preview">
          <line
            stroke={BRAND_500}
            strokeDasharray="5 4"
            strokeWidth={1.5}
            x1={center.x}
            x2={pointer.x - host.x}
            y1={center.y}
            y2={pointer.y - host.y}
          />
        </svg>
      )}
      <div className={CONNECT_HINT} data-testid="process-connect-hint">
        {t('message.bpmn-connect-hint')}
      </div>
    </>
  );
};

interface RenameOverlayProps {
  renaming: Renaming;
  model: BpmnModel;
  diagram: BpmnDiagram;
  onRename: (id: string, name: string) => void;
  onDone: () => void;
  onFocusReturn: (id: string) => void;
}

const renameWidth = (
  anchor: { placement: RenamePlacement; width: number },
  zoom: number
) =>
  anchor.placement === 'lane'
    ? LANE_RENAME_WIDTH
    : Math.max(MIN_RENAME_WIDTH, anchor.width * zoom);

/** The rename field over the element; Enter or blur commits a changed name, Esc cancels. */
export const RenameOverlay = ({
  renaming,
  model,
  diagram,
  onRename,
  onDone,
  onFocusReturn,
}: RenameOverlayProps) => {
  const viewport = useViewport();
  const anchor = renameAnchor(model, diagram, renaming.id);
  if (!anchor) {
    return null;
  }
  const at = toScreen(anchor.anchor, viewport);

  return (
    <ElementRename
      className={RENAME_PLACEMENT_CLASS[anchor.placement]}
      key={renaming.id}
      name={renaming.name}
      style={{
        left: at.x,
        top: at.y,
        width: renameWidth(anchor, viewport[2]),
      }}
      onCancel={onDone}
      onCommit={(name) => {
        if (name.trim() !== renaming.name) {
          onRename(renaming.id, name.trim());
        }
        onDone();
      }}
      onFocusReturn={() => onFocusReturn(renaming.id)}
    />
  );
};

/** What a diagram with no shapes shows; only an editor is told how to fill it. */
export const EmptyDiagram = ({ canEdit }: { canEdit: boolean }) => {
  const { t } = useTranslation();

  return (
    <div
      className="tw:pointer-events-none tw:absolute tw:inset-0 tw:flex tw:items-center tw:justify-center"
      data-testid="process-canvas-empty">
      <div className="tw:flex tw:flex-col tw:items-center tw:gap-1.5 tw:text-center">
        <div className="tw:text-md tw:font-semibold tw:text-primary">
          {t('label.empty-diagram')}
        </div>
        {canEdit && (
          <div className="tw:max-w-75 tw:text-sm tw:text-tertiary">
            {t('message.bpmn-empty-diagram')}
          </div>
        )}
      </div>
    </div>
  );
};

/** Says the selected element's type and name to a screen reader as the selection changes. */
export const SelectionAnnouncement = ({
  selected,
}: {
  selected?: ShapeInfo | EdgeInfo;
}) => {
  const { t } = useTranslation();

  return (
    <div
      aria-live="polite"
      className="tw:sr-only"
      data-testid="process-selection-announcement">
      {selected
        ? t('label.selected-entity', { entity: accessibleName(selected, t) })
        : ''}
    </div>
  );
};

interface CanvasOverlaysProps {
  edit?: ProcessCanvasEdit;
  model: BpmnModel;
  diagram: BpmnDiagram;
  selectedId?: string;
  connecting?: Connecting;
  renaming?: Renaming;
  isDragging: boolean;
  hostRef: RefObject<HTMLElement>;
  onAppend: (sourceId: string, kind: AddKind) => void;
  onConnectStart: (from: string) => void;
  onDelete: (id: string) => void;
  onHandleDown: (event: ReactPointerEvent<HTMLButtonElement>) => void;
  onRenameDone: () => void;
  onRenameFocusReturn: (id: string) => void;
}

/** Everything drawn over the canvas while editing: the pad, the connect preview and the rename field. */
export const CanvasOverlays = ({
  edit,
  model,
  diagram,
  selectedId,
  connecting,
  renaming,
  isDragging,
  hostRef,
  onAppend,
  onConnectStart,
  onDelete,
  onHandleDown,
  onRenameDone,
  onRenameFocusReturn,
}: CanvasOverlaysProps) => {
  const isIdle = !isDragging && !connecting && !renaming;

  return (
    <>
      {edit && selectedId && isIdle && (
        <PadOverlay
          diagram={diagram}
          model={model}
          selectedId={selectedId}
          onAppend={onAppend}
          onConnect={() => onConnectStart(selectedId)}
          onDelete={onDelete}
          onHandleDown={onHandleDown}
        />
      )}
      {connecting && (
        <ConnectOverlay
          connecting={connecting}
          diagram={diagram}
          hostRef={hostRef}
        />
      )}
      {edit && renaming && (
        <RenameOverlay
          diagram={diagram}
          model={model}
          renaming={renaming}
          onDone={onRenameDone}
          onFocusReturn={onRenameFocusReturn}
          onRename={edit.onRename}
        />
      )}
    </>
  );
};
