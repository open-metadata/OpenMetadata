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
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import ReactFlow, {
  applyNodeChanges,
  Background,
  BackgroundVariant,
  ConnectionMode,
  Edge,
  EdgeProps,
  Handle,
  Node,
  NodeChange,
  NodeProps,
  NodeResizer,
  Position,
  ReactFlowProvider,
  ReactFlowState,
  useStore,
} from 'reactflow';
import 'reactflow/dist/style.css';
import { BpmnDiagram, BpmnModel } from './bpmn.types';
import { DRAG_THRESHOLD, MAX_ZOOM, MIN_ZOOM } from './bpmnEdit.constants';
import {
  FlowEdgeData,
  FLOW_EDGE_TYPE,
  ShapeNodeData,
  SHAPE_NODE_TYPE,
} from './bpmnFlow.utils';
import { EdgeGlyph, GlyphTextContext, ShapeGlyph } from './BpmnGlyphs';
import { BRAND_600, GRAY_300, PAPER, POOL_BAND } from './BpmnGlyphs.constants';
import { parseBpmnXml } from './bpmnParse.utils';
import CanvasControls from './CanvasControls';
import {
  CanvasOverlays,
  EmptyDiagram,
  SelectionAnnouncement,
} from './CanvasOverlays';
import { ContainerResizeHandle } from './ContainerResizeHandle';
import { LinkedDataContext } from './linkedData.constants';
import { LinkedDataMark } from './LinkedDataMark';
import {
  buildGraph,
  dragMoves,
  isContainerKind,
  isLayoutChange,
  snapChange,
} from './ProcessCanvas.graph';
import { ProcessCanvasEdit, ProcessCanvasProps } from './ProcessCanvas.types';
import { connectTargetId, parseFailureText } from './ProcessCanvas.utils';
import ProcessPalette from './ProcessPalette';
import { useAddElement } from './useAddElement';
import { useCanvasKeys } from './useCanvasKeys';
import { useConnect } from './useConnect';
import { useFitDiagram } from './useFitDiagram';
import { useFocusNewSelection } from './useFocusNewSelection';
import { useHeaderDrag } from './useHeaderDrag';
import { useRename } from './useRename';
import { useShapeResize } from './useShapeResize';

export type { ProcessCanvasEdit, ProcessCanvasProps };

const HIT_WIDTH = 14;
const NO_LINKS: Readonly<Record<string, number>> = {};
const MIN_SHAPE_SIZE = 30;
const HIDDEN_HANDLE = 'tw:opacity-0 tw:pointer-events-none';
const GRID_GAP = 20;
const DOT_SIZE = 2;
const RESIZE_HANDLE_STYLE = {
  background: PAPER,
  border: `1.5px solid ${BRAND_600}`,
  borderRadius: 2,
  height: 8,
  width: 8,
};
const RESIZE_LINE_STYLE = { borderColor: 'transparent' };

const sizeSelector =
  (id: string, key: 'width' | 'height') => (state: ReactFlowState) =>
    state.nodeInternals.get(id)?.[key];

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
  const resize = useShapeResize(id, data.onResize);
  const liveWidth = useStore(useMemo(() => sizeSelector(id, 'width'), [id]));
  const liveHeight = useStore(useMemo(() => sizeSelector(id, 'height'), [id]));
  const { bounds } = data.shape;
  const width = liveWidth ?? bounds.width;
  const height = liveHeight ?? bounds.height;
  const { isEditable = false, onHeaderDown } = data;
  const isContainer = isContainerKind(data.info.kind);
  const mark = useContext(LinkedDataContext)?.get(id);

  return (
    <>
      {isEditable && selected && !isContainer && (
        <NodeResizer
          isVisible
          handleStyle={RESIZE_HANDLE_STYLE}
          lineStyle={RESIZE_LINE_STYLE}
          minHeight={MIN_SHAPE_SIZE}
          minWidth={MIN_SHAPE_SIZE}
          onResizeEnd={resize.onResizeEnd}
          onResizeStart={resize.onResizeStart}
        />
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
          isConnectTarget={data.isConnectTarget}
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
      {mark && (
        <LinkedDataMark height={height} kind={data.info.kind} mark={mark} />
      )}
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
        isFromGateway={data.isFromGateway}
        isSelected={selected}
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
const proOptions = { hideAttribution: true };

interface ModelCanvasProps
  extends Omit<ProcessCanvasProps, 'xml' | 'diagramIndex'> {
  model: BpmnModel;
  diagram: BpmnDiagram;
}

const ModelCanvas = ({
  model,
  diagram,
  linkCounts = NO_LINKS,
  linkedData,
  linkedDataToggle,
  selectedElementId,
  edit,
  onSelectElement,
}: ModelCanvasProps) => {
  const { t } = useTranslation();
  const hostRef = useRef<HTMLDivElement>(null);
  const stopTracking = useRef<() => void>();

  const [isSnapOn, setSnapOn] = useState(true);
  const [isDragging, setDragging] = useState(false);
  const [hoveredId, setHoveredId] = useState<string>();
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

  const targetId = connectTargetId(connect.connecting, hoveredId);
  const nodes = useMemo(
    () =>
      flowNodes.map((n) => ({
        ...n,
        selected: n.id === selectedElementId,
        data: n.id === targetId ? { ...n.data, isConnectTarget: true } : n.data,
      })),
    [flowNodes, selectedElementId, targetId]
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

  const fit = useFitDiagram(hostRef, diagram);

  const selected =
    model.shapes.get(selectedElementId ?? '') ??
    model.edges.get(selectedElementId ?? '');

  return (
    <div
      className="tw:flex tw:h-full tw:min-h-0 tw:w-full"
      data-testid="process-canvas-layout">
      {edit && <ProcessPalette onAdd={handleAddAtCenter} />}
      <Card
        className="tw:relative tw:min-w-0 tw:flex-1 tw:h-full tw:overflow-hidden"
        data-testid="process-canvas">
        <div
          className="tw:relative tw:size-full tw:bg-secondary_subtle"
          ref={hostRef}
          role="presentation"
          onDragOver={(event) => edit && event.preventDefault()}
          onDrop={handleDrop}
          onPointerMove={(event) =>
            connect.trackPointerTo({ x: event.clientX, y: event.clientY })
          }
          onPointerUp={handleHostPointerUp}>
          <LinkedDataContext.Provider value={linkedData}>
            <ReactFlow
              disableKeyboardA11y
              elementsSelectable
              panOnDrag
              panOnScroll
              zoomOnPinch
              connectOnClick={false}
              connectionMode={ConnectionMode.Loose}
              deleteKeyCode={null}
              edgeTypes={edgeTypes}
              edges={edges}
              elevateNodesOnSelect={false}
              maxZoom={MAX_ZOOM}
              minZoom={MIN_ZOOM}
              multiSelectionKeyCode={null}
              nodeDragThreshold={DRAG_THRESHOLD}
              nodeTypes={nodeTypes}
              nodes={nodes}
              nodesConnectable={false}
              nodesDraggable={Boolean(edit)}
              proOptions={proOptions}
              selectionKeyCode={null}
              zoomActivationKeyCode={['Meta', 'Control']}
              zoomOnDoubleClick={false}
              zoomOnScroll={false}
              onEdgeClick={handleEdgeClick}
              onEdgeDoubleClick={handleRenameRequest}
              onInit={fit}
              onNodeClick={handleNodeClick}
              onNodeDoubleClick={handleRenameRequest}
              onNodeDragStart={handleNodeDragStart}
              onNodeDragStop={handleNodeDragStop}
              onNodeMouseEnter={(_, node) =>
                connect.connecting && setHoveredId(node.id)
              }
              onNodeMouseLeave={() => setHoveredId(undefined)}
              onNodesChange={edit ? handleNodesChange : undefined}
              onPaneClick={handlePaneClick}>
              <Background
                color={GRAY_300}
                gap={GRID_GAP}
                size={DOT_SIZE}
                variant={BackgroundVariant.Dots}
              />
              <ContainerResizeHandle
                edit={edit}
                shape={model.shapes.get(selectedElementId ?? '')}
              />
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
                linkedData={linkedDataToggle}
                onFit={() => fit()}
              />
            </ReactFlow>
          </LinkedDataContext.Provider>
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
          {diagram.shapes.length === 0 && (
            <EmptyDiagram canEdit={Boolean(edit)} />
          )}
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
