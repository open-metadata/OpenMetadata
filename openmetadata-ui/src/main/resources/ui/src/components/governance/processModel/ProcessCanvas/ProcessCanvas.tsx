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
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import ReactFlow, {
  applyNodeChanges,
  Background,
  Connection,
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
  ResizeParams,
  useReactFlow,
} from 'reactflow';
import 'reactflow/dist/style.css';
import {
  MAX_ZOOM_VALUE,
  MIN_ZOOM_VALUE,
} from '../../../../constants/Lineage.constants';
import { CustomControls } from '../../../WorkflowDefinitions/WorkflowBuilder/CustomControls';
import { Point, ShapeMove } from './bpmn.types';
import { AddKind } from './bpmnEdit.constants';
import {
  absolutePosition,
  containerAt,
  FlowEdgeData,
  FLOW_EDGE_TYPE,
  ShapeNodeData,
  SHAPE_NODE_TYPE,
  toFlowGraph,
} from './bpmnFlow.utils';
import { EdgeGlyph, ShapeGlyph } from './BpmnGlyphs';
import { parseBpmnXml } from './bpmnParse.utils';
import ElementRename from './ElementRename';
import ProcessPalette from './ProcessPalette';

const HIT_WIDTH = 14;
const NO_LINKS: readonly string[] = [];

const MIN_SHAPE_SIZE = 30;
const HIDDEN_HANDLE = 'tw:opacity-0 tw:pointer-events-none';
const EDIT_HANDLE = 'tw:size-2.5 tw:border-0 tw:bg-brand-solid';

const BpmnShapeNode = ({ data, id, selected }: NodeProps<ShapeNodeData>) => {
  const { getNode } = useReactFlow();
  const { width, height } = data.shape.bounds;
  const { isEditable = false } = data;
  const handleClass = isEditable ? EDIT_HANDLE : HIDDEN_HANDLE;

  const handleResizeEnd = (_: unknown, size: ResizeParams) => {
    const at = getNode(id)?.positionAbsolute;
    if (at) {
      data.onResize?.({ id, bounds: { ...at, ...size } });
    }
  };

  return (
    <>
      <NodeResizer
        isVisible={isEditable && selected}
        minHeight={MIN_SHAPE_SIZE}
        minWidth={MIN_SHAPE_SIZE}
        onResizeEnd={handleResizeEnd}
      />
      <Handle
        className={handleClass}
        isConnectable={isEditable}
        position={Position.Left}
        type="target"
      />
      <Handle
        className={handleClass}
        isConnectable={isEditable}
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
          isLinked={data.isLinked}
          isSelected={selected}
          shape={data.shape}
        />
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

export interface ProcessCanvasProps {
  xml: string;
  /** which diagram of a multi-diagram file to show, defaults to the first */
  diagramIndex?: number;
  /** elements that carry a link, drawn with a small badge */
  linkedElementIds?: readonly string[];
  selectedElementId?: string;
  /** called with the element id, or undefined when the background is clicked */
  onSelectElement?: (elementId: string | undefined) => void;
  /** turns on the edit mode; every change is reported here and applied to `xml` by the owner */
  edit?: ProcessCanvasEdit;
}

export interface ProcessCanvasEdit {
  canRedo: boolean;
  canUndo: boolean;
  onAdd: (kind: AddKind, at: Point, containerId?: string) => void;
  onConnect: (sourceId: string, targetId: string) => void;
  onMove: (moves: ShapeMove[]) => void;
  onRedo: () => void;
  onRename: (id: string, name: string) => void;
  onUndo: () => void;
}

/** BPMN diagram viewer, editable when given `edit`. Load it through `withSuspenseFallback(lazy(...))`. */
const ProcessCanvas = ({
  xml,
  diagramIndex = 0,
  linkedElementIds = NO_LINKS,
  selectedElementId,
  edit,
  onSelectElement,
}: ProcessCanvasProps) => {
  const { t } = useTranslation();
  const parsed = useMemo(() => parseBpmnXml(xml), [xml]);
  const linked = useMemo(() => new Set(linkedElementIds), [linkedElementIds]);

  const [renaming, setRenaming] = useState<{ id: string; name: string }>();

  const graph = useMemo(() => {
    const diagram = parsed.ok ? parsed.model.diagrams[diagramIndex] : undefined;
    if (!parsed.ok || !diagram) {
      return { nodes: [], edges: [] };
    }
    const flow = toFlowGraph(parsed.model, diagram, linked);

    return edit
      ? {
          ...flow,
          nodes: flow.nodes.map((n) => ({
            ...n,
            draggable: true,
            data: {
              ...n.data,
              isEditable: true,
              onResize: (move: ShapeMove) => edit.onMove([move]),
            },
          })),
        }
      : flow;
  }, [parsed, diagramIndex, linked, edit]);

  const [flowNodes, setFlowNodes] = useState(graph.nodes);
  useEffect(() => setFlowNodes(graph.nodes), [graph.nodes]);

  const nodes = useMemo(
    () =>
      flowNodes.map((n) => ({ ...n, selected: n.id === selectedElementId })),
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
          changes.filter(
            (c) => c.type === 'position' || c.type === 'dimensions'
          ),
          current
        )
      ),
    []
  );

  const handleNodeDragStop = useCallback(
    (_: unknown, __: Node, dragged: Node<ShapeNodeData>[]) => {
      const moves = dragged
        .filter((n) => !dragged.some((p) => p.id === n.parentNode))
        .flatMap((n) => {
          const { x, y, width, height } = n.data.shape.bounds;
          const at = absolutePosition(n, flowNodes);

          return at.x === x && at.y === y
            ? []
            : [{ id: n.id, bounds: { ...at, width, height } }];
        });
      if (moves.length > 0) {
        edit?.onMove(moves);
      }
    },
    [edit, flowNodes]
  );

  const handleConnect = useCallback(
    ({ source, target }: Connection) => {
      if (source && target) {
        edit?.onConnect(source, target);
      }
    },
    [edit]
  );

  const handleAdd = useCallback(
    (kind: AddKind, at: Point) => {
      if (!parsed.ok) {
        return;
      }
      const diagram = parsed.model.diagrams[diagramIndex];
      const selected = selectedElementId
        ? parsed.model.shapes.get(selectedElementId)
        : undefined;
      const selectedPool =
        selected && ['participant', 'lane'].includes(selected.kind)
          ? selected.id
          : undefined;
      const container = diagram
        ? containerAt(parsed.model, diagram, at)
        : undefined;
      edit?.onAdd(
        kind,
        at,
        kind === 'lane' ? selectedPool ?? container : container
      );
    },
    [edit, parsed, diagramIndex, selectedElementId]
  );

  const requestRename = useCallback(
    (_: unknown, element: Node | Edge) => {
      if (edit && parsed.ok) {
        const info =
          parsed.model.shapes.get(element.id) ??
          parsed.model.edges.get(element.id);
        setRenaming({ id: element.id, name: info?.name ?? '' });
      }
    },
    [edit, parsed]
  );

  const handleNodeClick = useCallback(
    (_: unknown, node: Node) => onSelectElement?.(node.id),
    [onSelectElement]
  );
  const handleEdgeClick = useCallback(
    (_: unknown, edge: Edge) => onSelectElement?.(edge.id),
    [onSelectElement]
  );
  const handlePaneClick = useCallback(
    () => onSelectElement?.(undefined),
    [onSelectElement]
  );

  if (!parsed.ok) {
    return (
      <Card className="tw:p-6" data-testid="process-canvas-error">
        <Typography as="p" size="text-sm">
          {t('server.unexpected-error')}
        </Typography>
        <Typography as="p" className="tw:text-secondary" size="text-xs">
          {parsed.error}
        </Typography>
      </Card>
    );
  }

  return (
    <Card
      className="tw:relative tw:flex-1 tw:min-h-0 tw:w-full tw:h-full tw:overflow-hidden tw:bg-surface"
      data-testid="process-canvas">
      <ReactFlowProvider>
        <ReactFlow
          elementsSelectable
          fitView
          connectionMode={ConnectionMode.Loose}
          deleteKeyCode={null}
          edgeTypes={edgeTypes}
          edges={edges}
          fitViewOptions={{ padding: 0.1 }}
          maxZoom={MAX_ZOOM_VALUE}
          minZoom={MIN_ZOOM_VALUE}
          nodeTypes={nodeTypes}
          nodes={nodes}
          nodesConnectable={Boolean(edit)}
          nodesDraggable={Boolean(edit)}
          onConnect={handleConnect}
          onEdgeClick={handleEdgeClick}
          onEdgeDoubleClick={requestRename}
          onNodeClick={handleNodeClick}
          onNodeDoubleClick={requestRename}
          onNodeDragStop={handleNodeDragStop}
          onNodesChange={edit ? handleNodesChange : undefined}
          onPaneClick={handlePaneClick}>
          <Background />
          {edit && <ProcessPalette onAdd={handleAdd} />}
          <CustomControls
            allowStructuralGraphEdits={false}
            canRedo={edit?.canRedo}
            canUndo={edit?.canUndo}
            isViewMode={!edit}
            onRedo={edit?.onRedo}
            onUndo={edit?.onUndo}
          />
        </ReactFlow>
        {renaming && (
          <ElementRename
            name={renaming.name}
            onCancel={() => setRenaming(undefined)}
            onCommit={(name) => {
              edit?.onRename(renaming.id, name.trim());
              setRenaming(undefined);
            }}
          />
        )}
      </ReactFlowProvider>
    </Card>
  );
};

export default ProcessCanvas;
