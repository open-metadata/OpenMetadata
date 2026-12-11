/*
 *  Copyright 2023 Collate.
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
import { LoadingState } from 'Models';
import { Dispatch, DragEvent, ReactNode, SetStateAction } from 'react';
import type {
  Connection,
  Edge,
  EdgeChange,
  Node,
  NodeChange,
  NodeProps,
  ReactFlowInstance,
} from 'reactflow';
import { CSVExportResponse } from '../../components/Entity/EntityExportModalProvider/EntityExportModalProvider.interface';
import { LineageConfig } from '../../components/Entity/EntityLineage/EntityLineage.interface';
import { ExploreQuickFilterField } from '../../components/Explore/ExplorePage.interface';
import {
  EntityLineageResponse,
  LineageNodeType,
} from '../../components/Lineage/Lineage.interface';
import { SourceType } from '../../components/SearchedData/SearchedData.interface';
import { ExportTypes } from '../../constants/Export.constants';
import { EntityType } from '../../enums/entity.enum';
import { LineageDirection } from '../../generated/api/lineage/lineageDirection';

export interface LineageProviderProps {
  children: ReactNode;
}

export enum LineagePlatformView {
  None = 'None',
  Service = 'Service',
  Domain = 'Domain',
  DataProduct = 'DataProduct',
}

export interface LineageTimeRange {
  startTime?: number;
  endTime?: number;
}

export interface LineageContextType {
  reactFlowInstance?: ReactFlowInstance;
  dataQualityLineage?: EntityLineageResponse;
  nodes: Node[];
  edges: Edge[];
  init: boolean;
  status: LoadingState;
  entityLineage: EntityLineageResponse;
  entityFqn: string;
  timeFilter: LineageTimeRange;
  setTimeFilter: (range: LineageTimeRange) => void;
  entityType?: EntityType;
  // The graph's query filter: its quick filters, scoped to the user's domain.
  queryFilter: string;
  // Loads the node with `fqn` and its path from the root into the graph, for
  // a search match that is not drawn yet. Resolves to whether it was drawn: a
  // failed request, a stale result or a node the filter leaves out is not.
  revealNode: (fqn: string) => Promise<boolean>;
  exportLineageData: (_: string) => Promise<CSVExportResponse>;
  onInitReactFlow: (reactFlowInstance: ReactFlowInstance) => void;
  onPaneClick: () => void;
  onNodeClick: (node: Node) => void;
  onEdgeClick: (edge: Edge) => void;
  onColumnMouseEnter: (columnName: string) => void;
  selectedQuickFilters: ExploreQuickFilterField[];
  setSelectedQuickFilters: Dispatch<SetStateAction<ExploreQuickFilterField[]>>;
  onNodeDrop: (event: DragEvent, reactFlowBounds: DOMRect) => void;
  onNodeCollapse: (node: Node | NodeProps, direction: LineageDirection) => void;
  onNodesChange: (changes: NodeChange[]) => void;
  onEdgesChange: (changes: EdgeChange[]) => void;
  loadChildNodesHandler: (
    node: LineageNodeType,
    direction: LineageDirection,
    depth: number
  ) => Promise<void>;
  fetchLineageData: (
    entityFqn: string,
    entityType: string,
    lineageConfig: LineageConfig
  ) => void;
  onExportClick: (
    entityTypes?: ExportTypes[],
    callback?: (_: string) => Promise<CSVExportResponse>
  ) => void;
  removeNodeHandler: (node: Node | NodeProps) => void;
  onColumnEdgeRemove: () => void;
  onAddPipelineClick: () => void;
  onConnect: (connection: Edge | Connection) => void;
  updateEntityData: (
    entityType: EntityType,
    entity?: SourceType,
    isPlatformLineage?: boolean
  ) => void;
  redraw: () => Promise<void>;
  updateEntityFqn: (entityFqn: string) => void;
  dqHighlightedEdges?: Set<string>;
}
