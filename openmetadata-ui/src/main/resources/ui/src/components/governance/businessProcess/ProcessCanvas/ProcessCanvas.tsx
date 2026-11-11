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
import { Card, Typography } from '@openmetadata/ui-core-components';
import {
  PointerEvent as ReactPointerEvent,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import ReactFlow, {
  applyNodeChanges,
  Background,
  ConnectionMode,
  Edge,
  EdgeProps,
  Handle,
  Node,
  NodeChange,
  NodeProps,
  NodeResizeControl,
  NodeResizer,
  Position,
  ReactFlowProvider,
  ReactFlowState,
  ResizeParams,
  useReactFlow,
  useStore,
} from 'reactflow';
import 'reactflow/dist/style.css';
import { BpmnDiagram, BpmnModel } from './bpmn.types';
import {
  DRAG_THRESHOLD,
  MAX_FIT_ZOOM,
  MAX_ZOOM,
  MIN_LANE_HEIGHT,
  MIN_LANE_WIDTH,
  MIN_ZOOM,
} from './bpmnEdit.constants';
import {
  FlowEdgeData,
  FLOW_EDGE_TYPE,
  ShapeNodeData,
  SHAPE_NODE_TYPE,
} from './bpmnFlow.utils';
import { EdgeGlyph, GlyphTextContext, ShapeGlyph } from './BpmnGlyphs';
import { POOL_BAND } from './BpmnGlyphs.constants';
import { parseBpmnXml } from './bpmnParse.utils';
import CanvasControls from './CanvasControls';
import { CanvasOverlays, SelectionAnnouncement } from './CanvasOverlays';
import {
  buildGraph,
  dragMoves,
  isContainerKind,
  isLayoutChange,
  snapChange,
} from './ProcessCanvas.graph';
import { ProcessCanvasEdit, ProcessCanvasProps } from './ProcessCanvas.types';
import { parseFailureText } from './ProcessCanvas.utils';
import ProcessPalette from './ProcessPalette';
import { useAddElement } from './useAddElement';
import { useCanvasKeys } from './useCanvasKeys';
import { useConnect } from './useConnect';
import { useFocusNewSelection } from './useFocusNewSelection';
import { useHeaderDrag } from './useHeaderDrag';
import { useRename } from './useRename';

export type { ProcessCanvasEdit, ProcessCanvasProps };

const HIT_WIDTH = 14;
const NO_LINKS: Readonly<Record<string, number>> = {};
const MIN_SHAPE_SIZE = 30;
/** One level: over the lane beside it, so its resize handle is reachable, and still under the flows. */
const SELECTED_CONTAINER_LIFT = 1;
const HIDDEN_HANDLE = 'tw:opacity-0 tw:pointer-events-none';

const sizeSelector =
  (id: string, key: 'width' | 'height') => (state: ReactFlowState) =>
    state.nodeInternals.get(id)?.[key];

interface ShapeResizerProps {
  isContainer: boolean;
  onResizeEnd: (event: unknown, size: ResizeParams) => void;
}

const ShapeResizer = ({ isContainer, onResizeEnd }: ShapeResizerProps) =>
  isContainer ? (
    <NodeResizeControl
      minHeight={MIN_LANE_HEIGHT}
      minWidth={MIN_LANE_WIDTH}
      position="bottom-right"
      onResizeEnd={onResizeEnd}
    />
  ) : (
    <NodeResizer
      isVisible
      minHeight={MIN_SHAPE_SIZE}
      minWidth={MIN_SHAPE_SIZE}
      onResizeEnd={onResizeEnd}
    />
  );

interface HeaderBandProps {
  id: string;
  isHorizontal?: boolean;
  width: number;
  height: number;
  onPointerDown: NonNullable<ShapeNodeData['onHeaderDown']>;
}

/** The transparent band over a lane's or pool's name; dragging it moves the container with its contents. */
const HeaderBand = ({
  id,
  isHorizontal,
  width,
  height,
  onPointerDown,
}: HeaderBandProps) => (
  <rect
    className="nopan nodrag tw:cursor-move"
    data-testid={`bpmn-header-${id}`}
    fill="transparent"
    height={isHorizontal ? height : POOL_BAND}
    width={isHorizontal ? POOL_BAND : width}
    onPointerDown={(event) => onPointerDown(id, event)}
  />
);

const BpmnShapeNode = ({ data, id, selected }: NodeProps<ShapeNodeData>) => {
  const { getNode } = useReactFlow();
  const liveWidth = useStore(useMemo(() => sizeSelector(id, 'width'), [id]));
  const liveHeight = useStore(useMemo(() => sizeSelector(id, 'height'), [id]));
  const { bounds } = data.shape;
  const width = liveWidth ?? bounds.width;
  const height = liveHeight ?? bounds.height;
  const { isEditable = false, onHeaderDown } = data;
  const isContainer = isContainerKind(data.info.kind);

  const handleResizeEnd = (_: unknown, size: ResizeParams) => {
    const at = getNode(id)?.positionAbsolute;
    if (at) {
      data.onResize?.({ id, bounds: { ...at, ...size } });
    }
  };

  return (
    <>
      {isEditable && selected && (
        <ShapeResizer isContainer={isContainer} onResizeEnd={handleResizeEnd} />
      )}
      <Handle
        className={HIDDEN_HANDLE}
        isConnectable={false}
        position={Position.Left}
        type="target"
      />
      <Handle
        className={HIDDEN_HANDLE}
        isConnectable={false}
        position={Position.Right}
        type="source"
      />
      <svg
        data-testid={`bpmn-node-${data.info.id}`}
        height={height}
        overflow="visible"
        width={width}>
        <ShapeGlyph
          info={data.info}
          isSelected={selected}
          linkCount={data.linkCount}
          shape={{ ...data.shape, bounds: { ...bounds, width, height } }}
        />
        {isEditable && isContainer && onHeaderDown && (
          <HeaderBand
            height={height}
            id={id}
            isHorizontal={data.shape.isHorizontal}
            width={width}
            onPointerDown={onHeaderDown}
          />
        )}
      </svg>
    </>
  );
};

const BpmnFlowEdge = ({ data, selected }: EdgeProps<FlowEdgeData>) => {
  if (!data) {
    return null;
  }

  return (
    <g data-testid={`bpmn-edge-${data.info.id}`}>
      <EdgeGlyph
        info={data.info}
        isSelected={selected}
        label={data.label}
        points={data.points}
      />
      <polyline
        fill="none"
        pointerEvents="stroke"
        points={data.points.map((p) => `${p.x},${p.y}`).join(' ')}
        stroke="transparent"
        strokeWidth={HIT_WIDTH}
      />
    </g>
  );
};

const nodeTypes = { [SHAPE_NODE_TYPE]: BpmnShapeNode };
const edgeTypes = { [FLOW_EDGE_TYPE]: BpmnFlowEdge };

interface ModelCanvasProps
  extends Omit<ProcessCanvasProps, 'xml' | 'diagramIndex'> {
  model: BpmnModel;
  diagram: BpmnDiagram;
}

const ModelCanvas = ({
  model,
  diagram,
  linkCounts = NO_LINKS,
  selectedElementId,
  edit,
  onSelectElement,
}: ModelCanvasProps) => {
  const { t } = useTranslation();
  const hostRef = useRef<HTMLDivElement>(null);
  const stopTracking = useRef<() => void>();

  const [isSnapOn, setSnapOn] = useState(true);
  const [isDragging, setDragging] = useState(false);
  const [flowNodes, setFlowNodes] = useState<Node<ShapeNodeData>[]>([]);

  const isSnapOnRef = useRef(isSnapOn);
  isSnapOnRef.current = isSnapOn;
  const editRef = useRef(edit);
  editRef.current = edit;

  const { renaming, startRename, stopRename, focusRenamed } = useRename(
    model,
    hostRef,
    edit
  );
  const connect = useConnect({ edit, selectedElementId, stopTracking });
  const focusNextSelection = useFocusNewSelection(
    hostRef,
    model,
    selectedElementId
  );
  const { handleAddAtCenter, handleDrop } = useAddElement({
    edit,
    model,
    diagram,
    selectedElementId,
    onBeforeAdd: focusNextSelection,
  });
  const handleHeaderDown = useHeaderDrag({
    editRef,
    isSnapOnRef,
    stopTracking,
    setFlowNodes,
    onSelectElement,
  });
  const { deleteElement } = useCanvasKeys({
    edit,
    hostRef,
    model,
    selectedElementId,
    isConnecting: Boolean(connect.connecting),
    onSelectElement,
    onConnect: connect.finishConnect,
    onRename: startRename,
    onEscape: connect.cancelConnect,
  });
  useEffect(() => () => stopTracking.current?.(), []);

  const graph = useMemo(
    () => buildGraph(model, diagram, linkCounts, edit, handleHeaderDown, t),
    [model, diagram, linkCounts, edit, handleHeaderDown, t]
  );
  useEffect(() => setFlowNodes(graph.nodes), [graph.nodes]);

  const nodes = useMemo(
    () =>
      flowNodes.map((n) => {
        const isSelected = n.id === selectedElementId;
        const isLifted = isSelected && isContainerKind(n.data.info.kind);

        return {
          ...n,
          selected: isSelected,
          zIndex: isLifted
            ? (n.zIndex ?? 0) + SELECTED_CONTAINER_LIFT
            : n.zIndex,
        };
      }),
    [flowNodes, selectedElementId]
  );
  const edges = useMemo(
    () =>
      graph.edges.map((e) => ({ ...e, selected: e.id === selectedElementId })),
    [graph, selectedElementId]
  );

  const handleNodesChange = useCallback(
    (changes: NodeChange[]) =>
      setFlowNodes((current) =>
        applyNodeChanges(
          changes
            .filter(isLayoutChange)
            .map((c) => snapChange(c, current, isSnapOnRef.current)),
          current
        )
      ),
    []
  );

  const handleNodeDragStart = useCallback(
    (_: unknown, node: Node) => {
      setDragging(true);
      if (!connect.connecting && node.id !== selectedElementId) {
        onSelectElement?.(node.id);
      }
    },
    [connect.connecting, selectedElementId, onSelectElement]
  );

  const handleNodeDragStop = useCallback(
    (_: unknown, __: Node, dragged: Node<ShapeNodeData>[]) => {
      setDragging(false);
      const moves = dragMoves(dragged, flowNodes, isSnapOn);
      if (moves.length > 0) {
        edit?.onMove(moves);
      }
    },
    [edit, flowNodes, isSnapOn]
  );

  const { connecting, finishConnect, cancelConnect } = connect;
  const handleNodeClick = useCallback(
    (_: unknown, node: Node) =>
      connecting ? finishConnect(node.id) : onSelectElement?.(node.id),
    [connecting, finishConnect, onSelectElement]
  );
  // A press that moves less than the drag threshold starts no drag, and the browser then sends no click
  // either, so the release is what selects the shape under the pointer.
  const handleHostPointerUp = (event: ReactPointerEvent<HTMLDivElement>) => {
    const id = (event.target as Element).closest<HTMLElement>(
      '.react-flow__node'
    )?.dataset.id;
    if (id && !isDragging && !connecting) {
      onSelectElement?.(id);
    }
  };
  const handleEdgeClick = useCallback(
    (_: unknown, edge: Edge) => {
      cancelConnect();
      onSelectElement?.(edge.id);
    },
    [cancelConnect, onSelectElement]
  );
  const handlePaneClick = useCallback(() => {
    cancelConnect();
    onSelectElement?.(undefined);
  }, [cancelConnect, onSelectElement]);
  const handleRenameRequest = useCallback(
    (_: unknown, element: Node | Edge) => startRename(element.id),
    [startRename]
  );

  const selected =
    model.shapes.get(selectedElementId ?? '') ??
    model.edges.get(selectedElementId ?? '');

  return (
    <div
      className="tw:flex tw:h-full tw:min-h-0 tw:w-full"
      data-testid="process-canvas-layout">
      {edit && <ProcessPalette onAdd={handleAddAtCenter} />}
      <Card
        className="tw:relative tw:min-w-0 tw:flex-1 tw:h-full tw:overflow-hidden tw:bg-surface"
        data-testid="process-canvas">
        <div
          className="tw:relative tw:size-full"
          ref={hostRef}
          role="presentation"
          onDragOver={(event) => edit && event.preventDefault()}
          onDrop={handleDrop}
          onPointerMove={(event) =>
            connect.trackPointerTo({ x: event.clientX, y: event.clientY })
          }
          onPointerUp={handleHostPointerUp}>
          <ReactFlow
            disableKeyboardA11y
            elementsSelectable
            fitView
            panOnDrag
            panOnScroll
            zoomOnPinch
            connectOnClick={false}
            connectionMode={ConnectionMode.Loose}
            deleteKeyCode={null}
            edgeTypes={edgeTypes}
            edges={edges}
            elevateNodesOnSelect={false}
            fitViewOptions={{ padding: 0.1, maxZoom: MAX_FIT_ZOOM }}
            maxZoom={MAX_ZOOM}
            minZoom={MIN_ZOOM}
            multiSelectionKeyCode={null}
            nodeDragThreshold={DRAG_THRESHOLD}
            nodeTypes={nodeTypes}
            nodes={nodes}
            nodesConnectable={false}
            nodesDraggable={Boolean(edit)}
            selectionKeyCode={null}
            zoomActivationKeyCode={['Meta', 'Control']}
            zoomOnDoubleClick={false}
            zoomOnScroll={false}
            onEdgeClick={handleEdgeClick}
            onEdgeDoubleClick={handleRenameRequest}
            onNodeClick={handleNodeClick}
            onNodeDoubleClick={handleRenameRequest}
            onNodeDragStart={handleNodeDragStart}
            onNodeDragStop={handleNodeDragStop}
            onNodesChange={edit ? handleNodesChange : undefined}
            onPaneClick={handlePaneClick}>
            <Background />
            <CanvasControls
              edit={
                edit && {
                  canRedo: edit.canRedo,
                  canUndo: edit.canUndo,
                  isSnapOn,
                  routing: edit.routing,
                  onRedo: edit.onRedo,
                  onRoutingChange: edit.onRoutingChange,
                  onSnapChange: setSnapOn,
                  onUndo: edit.onUndo,
                }
              }
            />
          </ReactFlow>
          <CanvasOverlays
            connecting={connect.connecting}
            diagram={diagram}
            edit={edit}
            hostRef={hostRef}
            isDragging={isDragging}
            model={model}
            renaming={renaming}
            selectedId={selectedElementId}
            onAppend={(sourceId, kind) => {
              focusNextSelection();
              edit?.onAppend(sourceId, kind);
            }}
            onConnectStart={(from) => connect.setConnecting({ from })}
            onDelete={deleteElement}
            onHandleDown={connect.startHandleDrag}
            onRenameDone={stopRename}
            onRenameFocusReturn={focusRenamed}
          />
          <SelectionAnnouncement selected={selected} />
        </div>
      </Card>
    </div>
  );
};

const CanvasError = ({ detail }: { detail?: string }) => {
  const { t } = useTranslation();

  return (
    <Card className="tw:p-6" data-testid="process-canvas-error">
      <Typography as="p" size="text-sm">
        {t('server.unexpected-error')}
      </Typography>
      <Typography as="p" color="secondary" size="text-xs">
        {detail}
      </Typography>
    </Card>
  );
};

const ProcessCanvasBody = ({
  xml,
  diagramIndex = 0,
  ...rest
}: ProcessCanvasProps) => {
  const { t } = useTranslation();
  const parsed = useMemo(() => parseBpmnXml(xml), [xml]);
  if (!parsed.ok) {
    return <CanvasError detail={parseFailureText(parsed, t)} />;
  }
  const diagram = parsed.model.diagrams[diagramIndex];

  return diagram ? (
    <ModelCanvas diagram={diagram} model={parsed.model} {...rest} />
  ) : (
    <CanvasError />
  );
};

/** BPMN diagram viewer, editable when given `edit`. Load it through `withSuspenseFallback(lazy(...))`. */
const ProcessCanvas = (props: ProcessCanvasProps) => (
  <ReactFlowProvider>
    <GlyphTextContext.Provider value="html">
      <ProcessCanvasBody {...props} />
    </GlyphTextContext.Provider>
  </ReactFlowProvider>
);

export default ProcessCanvas;
