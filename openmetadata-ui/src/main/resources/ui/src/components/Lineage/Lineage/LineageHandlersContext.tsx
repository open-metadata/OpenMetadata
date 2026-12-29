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
import { createContext, useContext } from 'react';
import type {
  Connection,
  Edge,
  Node,
  NodeProps,
  OnNodesChange,
  ReactFlowInstance,
} from 'reactflow';
import { ExportTypes } from '../../../constants/Export.constants';
import { EntityType } from '../../../enums/entity.enum';
import { AddLineage } from '../../../generated/api/lineage/addLineage';
import { LineageDirection } from '../../../generated/api/lineage/lineageDirection';
import { CSVExportResponse } from '../../../interface/entity/csv.interface';
import { LineageNodeType } from '../../../interface/lineage.interface';
import { SourceType } from '../../SearchedData/SearchedData.interface';

// The subset of `<Lineage />`'s internal handlers that cannot be plain,
// store-driven functions because they close over React-tree state (ELK
// relayout, JSX node labels, transactional REST awaits, router-aware
// pagination). Everything else a descendant needs is read directly off
// `useLineageStore`.
export type LineageHandlersValue = {
  loadChildNodesHandler: (
    node: LineageNodeType,
    direction: LineageDirection,
    depth?: number
  ) => Promise<void>;
  removeNodeHandler: (node: Node | NodeProps) => Promise<void>;
  onNodeClick: (node: Node) => void;
  onNodeCollapse: (node: Node | NodeProps, direction: LineageDirection) => void;
  onConnect: (connection: Edge | Connection) => void;
  onEdgeDetailsUpdate: (updatedEdgeDetails: AddLineage) => Promise<void>;
  updateEntityData: (
    entityType: EntityType,
    entity?: SourceType,
    isPlatformLineage?: boolean
  ) => void;
  handleEntityUpdate: (updatedEntity: Partial<SourceType>) => void;
  onExportClick: (
    exportTypes?: ExportTypes[],
    onExportCallback?: (_: string) => Promise<CSVExportResponse>
  ) => void;
  onInitReactFlow: (instance: ReactFlowInstance) => void;
  // The user pressed or scrolled on the canvas. A redraw that finishes after
  // that leaves the view where the user put it.
  onCanvasInteraction: () => void;
  onNodesChange: OnNodesChange;
  refetchLineage: () => void;
  // Loads the node with `fqn` and its path from the root into the graph, for
  // a search match that is not drawn yet. Resolves to whether it was drawn: a
  // failed request, a stale result or a node the filter leaves out is not.
  revealNode: (fqn: string) => Promise<boolean>;
};

const noop = () => undefined;
const noopAsync = () => Promise.resolve();

export const LineageHandlersContext = createContext<LineageHandlersValue>({
  loadChildNodesHandler: noopAsync,
  removeNodeHandler: noopAsync,
  onNodeClick: noop,
  onNodeCollapse: noop,
  onConnect: noop,
  onEdgeDetailsUpdate: noopAsync,
  updateEntityData: noop,
  handleEntityUpdate: noop,
  onExportClick: noop,
  onInitReactFlow: noop,
  onCanvasInteraction: noop,
  onNodesChange: noop,
  refetchLineage: noop,
  revealNode: () => Promise.resolve(false),
});

export const useLineageHandlers = () => useContext(LineageHandlersContext);
