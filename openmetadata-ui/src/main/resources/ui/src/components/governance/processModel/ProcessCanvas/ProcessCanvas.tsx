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
import { useCallback, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import ReactFlow, {
  Background,
  Edge,
  EdgeProps,
  Handle,
  Node,
  NodeProps,
  Position,
  ReactFlowProvider,
} from 'reactflow';
import 'reactflow/dist/style.css';
import {
  MAX_ZOOM_VALUE,
  MIN_ZOOM_VALUE,
} from '../../../../constants/Lineage.constants';
import { CustomControls } from '../../../WorkflowDefinitions/WorkflowBuilder/CustomControls';
import {
  FlowEdgeData,
  FLOW_EDGE_TYPE,
  ShapeNodeData,
  SHAPE_NODE_TYPE,
  toFlowGraph,
} from './bpmnFlow.utils';
import { EdgeGlyph, ShapeGlyph } from './BpmnGlyphs';
import { parseBpmnXml } from './bpmnParse.utils';

const HIT_WIDTH = 14;
const NO_LINKS: readonly string[] = [];

const BpmnShapeNode = ({ data, selected }: NodeProps<ShapeNodeData>) => {
  const { width, height } = data.shape.bounds;

  return (
    <>
      <Handle
        className="tw:opacity-0 tw:pointer-events-none"
        isConnectable={false}
        position={Position.Top}
        type="target"
      />
      <Handle
        className="tw:opacity-0 tw:pointer-events-none"
        isConnectable={false}
        position={Position.Bottom}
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
}

/** Read-only BPMN diagram viewer. Load it through `withSuspenseFallback(lazy(...))`. */
const ProcessCanvas = ({
  xml,
  diagramIndex = 0,
  linkedElementIds = NO_LINKS,
  selectedElementId,
  onSelectElement,
}: ProcessCanvasProps) => {
  const { t } = useTranslation();
  const parsed = useMemo(() => parseBpmnXml(xml), [xml]);
  const linked = useMemo(() => new Set(linkedElementIds), [linkedElementIds]);

  const graph = useMemo(() => {
    const diagram = parsed.ok ? parsed.model.diagrams[diagramIndex] : undefined;

    return parsed.ok && diagram
      ? toFlowGraph(parsed.model, diagram, linked)
      : { nodes: [], edges: [] };
  }, [parsed, diagramIndex, linked]);

  const nodes = useMemo(
    () =>
      graph.nodes.map((n) => ({ ...n, selected: n.id === selectedElementId })),
    [graph, selectedElementId]
  );
  const edges = useMemo(
    () =>
      graph.edges.map((e) => ({ ...e, selected: e.id === selectedElementId })),
    [graph, selectedElementId]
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
          edgeTypes={edgeTypes}
          edges={edges}
          fitViewOptions={{ padding: 0.1 }}
          maxZoom={MAX_ZOOM_VALUE}
          minZoom={MIN_ZOOM_VALUE}
          nodeTypes={nodeTypes}
          nodes={nodes}
          nodesConnectable={false}
          nodesDraggable={false}
          onEdgeClick={handleEdgeClick}
          onNodeClick={handleNodeClick}
          onPaneClick={handlePaneClick}>
          <Background />
          <CustomControls isViewMode allowStructuralGraphEdits={false} />
        </ReactFlow>
      </ReactFlowProvider>
    </Card>
  );
};

export default ProcessCanvas;
