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
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { isEmpty, isEqual, isUndefined, uniqBy, uniqWith } from 'lodash';
import { LoadingState } from 'Models';
import QueryString from 'qs';
import {
  ReactNode,
  useCallback,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  type SetStateAction,
} from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import {
  Connection,
  Edge,
  getConnectedEdges,
  Node,
  NodeProps,
  ReactFlowInstance,
} from 'reactflow';
import 'reactflow/dist/style.css';
import { FULLSCREEN_QUERY_PARAM_KEY } from '../../../constants/constants';
import {
  ExportTypes,
  LINEAGE_EXPORT_SELECTOR,
} from '../../../constants/Export.constants';
import {
  ELEMENT_DELETE_STATE,
  ZOOM_TRANSITION_DURATION,
} from '../../../constants/Lineage.constants';
import { EntityLineageNodeType, EntityType } from '../../../enums/entity.enum';
import { AddLineage } from '../../../generated/api/lineage/addLineage';
import { LineageDirection } from '../../../generated/api/lineage/lineageDirection';
import {
  LineageBand,
  LineageSceneNode,
} from '../../../generated/api/lineage/lineageScene';
import { LineageSettings } from '../../../generated/configuration/lineageSettings';
import { Table } from '../../../generated/entity/data/table';
import { LineageLayer } from '../../../generated/settings/settings';
import {
  ColumnLineage,
  EntityReference,
  LineageDetails,
} from '../../../generated/type/entityLineage';
import { useCurrentUserPreferences } from '../../../hooks/currentUserStore/useCurrentUserStore';
import {
  LineagePlatformView,
  LineageTimeRange,
} from '../../../hooks/lineage/types';
import { useArchitectureLayers } from '../../../hooks/lineage/useArchitectureLayers';
import { useFullScreenBounds } from '../../../hooks/lineage/useFullScreenBounds';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import useCustomLocation from '../../../hooks/useCustomLocation/useCustomLocation';
import { useDomainStore } from '../../../hooks/useDomainStore';
import { useLineageStore } from '../../../hooks/useLineageStore';
import { useMapBasedNodesEdges } from '../../../hooks/useMapBasedNodesEdges';
import { CSVExportResponse } from '../../../interface/entity/csv.interface';
import {
  EdgeDetails,
  EntityLineageResponse,
  LineageData,
  LineageNodeType,
  NodeData,
} from '../../../interface/lineage.interface';
import { queryClient } from '../../../queryClient';
import {
  exportLineageAsync,
  updateLineageEdge,
} from '../../../rest/lineageAPI';
import {
  dataQualityLineageQuery,
  invalidateLineageQueries,
  lineageGraphQuery,
} from '../../../rest/queries/lineageQuery';
import { getLineagePngExportOptions } from '../../../utils/CanvasUtils';
import {
  createColumnEdges,
  createEdgesAndEdgeMaps,
  createEntityEdgesAndMaps,
  createNewEdge,
  getAllDownstreamEdges,
  getAllTracedColumnEdge,
  getClassifiedEdge,
  getEdgeDataFromEdge,
  getLineageEdge,
  getLineageEdgeForAPI,
  getNewLineageConnectionDetails,
  getUpdatedColumnsFromEdge,
} from '../../../utils/EntityLineageEdgeUtils';
import { centerNodePosition } from '../../../utils/EntityLineageLayoutUtils';
import {
  createNodes,
  getConnectedNodesEdges,
  removeUnconnectedNodes,
} from '../../../utils/EntityLineageNodeUtils';
import {
  addLineageHandler,
  applyTempTableVisibility,
  dropUnreachableNodes,
  parseLineageData,
  pruneTempLineage,
  removeLineageHandler,
  withoutLineageEdges,
} from '../../../utils/EntityLineagePureUtils';
import { updateNodeType } from '../../../utils/EntityPureUtils';
import { getEntityReferenceFromEntity } from '../../../utils/EntityReferenceUtils';
import {
  getLayerIndexById,
  hasAssetChangedLayer,
} from '../../../utils/Lineage/architectureLayerLayout.utils';
import {
  updateCanvasEdgesOfStoredEdge,
  updateLineageEdgesOfStoredEdge,
  withSavedEdgeDetails,
} from '../../../utils/Lineage/edgeDetailsUpdate.utils';
import { positionNodesUsingElk } from '../../../utils/Lineage/Layout/ElkLayoutUtils';
import {
  getLineageQueryFilter,
  getLoadMoreRequest,
  getQueryFilterWithFqn,
  getRevealAdditions,
} from '../../../utils/Lineage/LineageQuery.utils';
import {
  addBaseNodeDepthToNodes,
  getLineageDomainScope,
} from '../../../utils/Lineage/LineageUtils';
import { applyEntityUpdateToLineage } from '../../../utils/Lineage/nodeDetailsUpdate.utils';
import tableClassBase from '../../../utils/TableClassBase';
import { showErrorToast } from '../../../utils/ToastUtils';
import { useEntityExportModalProvider } from '../../Entity/EntityExportModalProvider/EntityExportModalProvider.component';
import '../../Entity/EntityLineage/entity-lineage.style.less';
import { LineageConfig } from '../../Entity/EntityLineage/EntityLineage.interface';
import { SourceType } from '../../SearchedData/SearchedData.interface';
import { getRealEntityRef } from '../LineageMap/LineageMapEdit.utils';
import {
  LineageOverlays,
  LineageOverlaysHandlers,
} from '../LineageOverlays/LineageOverlays';
import { getTracedNodeIds } from './Lineage.utils';
import {
  LineageHandlersContext,
  LineageHandlersValue,
} from './LineageHandlersContext';

const LINEAGE_START_TIME_PARAM = 'lineageStartTime';
const LINEAGE_END_TIME_PARAM = 'lineageEndTime';

// `toLineageNode` overwrites the entity's own id with the scene node id so
// React Flow can key on it, which leaves `data.node.id` looking like
// `container:<uuid>` rather than the entity's UUID. The drawer this feeds is
// generic and fetches permissions by id, so that scene id reaches
// /api/v1/permissions/<type>/<type>:<uuid>, 404s, and the panel tells the user
// they lack View Data Asset on an entity they can read -- an admin included.
// `handleEntityUpdate` reads the same id as its entity fallback. Hand both the
// real id whenever the scene carries one, and leave legacy nodes, which have no
// sceneNode, exactly as they were.
const toDrawerEntity = (node: Node): SourceType => {
  const details = node.data?.node as SourceType;
  const sceneNode = (node.data as { sceneNode?: LineageSceneNode } | undefined)
    ?.sceneNode;
  const entityId = getRealEntityRef(sceneNode)?.id;

  return entityId ? ({ ...details, id: entityId } as SourceType) : details;
};

const NO_LAYER_INDEXES = new Map<string, number>();

const parseEpochParam = (value: string | null): number | undefined => {
  if (!value) {
    return undefined;
  }
  const parsed = Number(value);

  return Number.isFinite(parsed) ? parsed : undefined;
};

const getLineageFetchKey = (
  fqn: string,
  entityType: string,
  config: LineageConfig | undefined,
  queryFilter: string,
  timeFilter: LineageTimeRange
) =>
  JSON.stringify({
    downstreamDepth: config?.downstreamDepth,
    endTime: timeFilter.endTime,
    entityType,
    fqn,
    nodesPerLayer: config?.nodesPerLayer,
    pipelineViewMode: config?.pipelineViewMode,
    queryFilter,
    startTime: timeFilter.startTime,
    upstreamDepth: config?.upstreamDepth,
  });

interface LineageNodesEdgesResult {
  updatedEdges: Edge[];
  initialNodes: Node[];
  columnsLineageSet: Map<string, Set<string>>;
}

// Reuses the cached edges/nodes when nothing changed, otherwise recomputes
// them from the incoming lineage payload.
const computeLineageNodesAndEdges = (
  isSameLineageData: boolean,
  isFirstTime: boolean,
  cachedEdgesAndMaps: {
    edges: Edge[];
    columnsHavingLineage: Map<string, Set<string>>;
  },
  cachedNodes: Node[],
  allNodes: LineageNodeType[],
  lineageDataEdges: EdgeDetails[] | undefined,
  entityFqn: string,
  isColumnLevelLineage: boolean
): LineageNodesEdgesResult => {
  if (isSameLineageData) {
    const updatedEdges = isFirstTime
      ? cachedEdgesAndMaps.edges.map((edge) => ({ ...edge, hidden: true }))
      : cachedEdgesAndMaps.edges;

    const initialNodes = isFirstTime
      ? cachedNodes.map((node) => ({ ...node, hidden: true }))
      : cachedNodes;

    return {
      updatedEdges,
      initialNodes,
      columnsLineageSet: cachedEdgesAndMaps.columnsHavingLineage,
    };
  }

  const edgesAndMaps = createEdgesAndEdgeMaps(
    allNodes,
    lineageDataEdges ?? [],
    entityFqn,
    isColumnLevelLineage,
    isFirstTime ? true : undefined
  );

  const initialNodes = createNodes(
    allNodes,
    lineageDataEdges ?? [],
    entityFqn,
    edgesAndMaps.incomingMap,
    edgesAndMaps.outgoingMap,
    isColumnLevelLineage,
    isFirstTime ? true : undefined
  );

  return {
    updatedEdges: edgesAndMaps.edges,
    initialNodes,
    columnsLineageSet: edgesAndMaps.columnsHavingLineage,
  };
};

// Centers the viewport on the requested node (by fqn) or falls back to the
// first visible node.
const focusRecenterNode = (
  fqn: string,
  visibleNodes: Node[],
  activeReactFlowInstance: ReactFlowInstance | undefined,
  zoomValue: number
): void => {
  const nodeToFocus =
    visibleNodes.find((n) => n.data.node.fullyQualifiedName === fqn) ??
    visibleNodes[0];

  if (nodeToFocus) {
    centerNodePosition(nodeToFocus, activeReactFlowInstance, zoomValue);
  }
};

// Fits the whole graph once React Flow has the new positions, capped at the
// default zoom so a small graph is not blown up.
const fitLineageIntoView = async (
  activeReactFlowInstance: ReactFlowInstance | undefined,
  maxZoom: number
): Promise<void> => {
  await new Promise((resolve) =>
    requestAnimationFrame(() => requestAnimationFrame(resolve))
  );
  activeReactFlowInstance?.fitView({
    padding: 0.2,
    maxZoom,
    duration: ZOOM_TRANSITION_DURATION,
  });
};

// The lineage's nodes and its root entity, each once.
const getUniqueLineageNodes = (lineage: EntityLineageResponse) =>
  uniqBy(
    [...(lineage.nodes ?? []), ...(lineage.entity ? [lineage.entity] : [])],
    'id'
  );

// A graph large enough for a preview is far too tall to fit at the minimum
// zoom, so after a preview the view keeps the zoom the preview fitted and
// follows the root to where the whole layout placed it.
const getRecenterAfterLayout = (
  recenter: string | boolean | undefined,
  isPreviewDrawn: boolean,
  layoutedNodes: Node[]
) => {
  const rootFqn: string | undefined = layoutedNodes.find(
    (node) => node.data?.isRootNode
  )?.data.node.fullyQualifiedName;

  return isPreviewDrawn && recenter === true && rootFqn ? rootFqn : recenter;
};

type PendingRedraw = {
  lineageData: EntityLineageResponse;
  recenter?: string | boolean;
  isFirstTime: boolean;
  activeReactFlowInstance?: ReactFlowInstance;
  done: Promise<void>;
};

// Centers on the requested node (by fqn), or fits the drawn graph when
// `recenter` is true. Hidden nodes are not drawn yet, so they are skipped.
const recenterLineage = async (
  recenter: string | boolean | undefined,
  drawnNodes: Node[],
  activeReactFlowInstance: ReactFlowInstance | undefined,
  zoomValue: number
): Promise<void> => {
  if (typeof recenter === 'string') {
    focusRecenterNode(
      recenter,
      drawnNodes.filter((node) => !node.hidden),
      activeReactFlowInstance,
      zoomValue
    );
  } else if (recenter === true) {
    await fitLineageIntoView(activeReactFlowInstance, zoomValue);
  }
};

// Only the depth in the requested direction is fetched; the opposite
// direction is capped at 0 so the API returns a single level of children.
const getDirectionalDepthConfig = (
  direction: LineageDirection,
  depth: number
): { upstreamDepth: number; downstreamDepth: number } => ({
  upstreamDepth: direction === LineageDirection.Upstream ? depth : 0,
  downstreamDepth: direction === LineageDirection.Downstream ? depth : 0,
});

const mapNodesByFqn = (
  nodesList: LineageNodeType[]
): Record<string, NodeData> => {
  const result: Record<string, NodeData> = {};
  for (const node of nodesList) {
    result[node.fullyQualifiedName ?? ''] = {
      entity: node,
      paging: node.paging ?? {
        entityDownstreamCount: 0,
        entityUpstreamCount: 0,
      },
    };
  }

  return result;
};

const computeUniqueNodes = (
  existingNodes: LineageNodeType[] | undefined,
  newNodes: LineageNodeType[] | undefined
): LineageNodeType[] => {
  const existingFqnSet = new Set(
    (existingNodes ?? []).map((n) => n.fullyQualifiedName)
  );

  return [
    ...(existingNodes ?? []),
    ...(newNodes ?? []).filter(
      (nNode) => !existingFqnSet.has(nNode.fullyQualifiedName)
    ),
  ];
};

const markExpandPerformed = (
  currentNode: LineageNodeType | undefined,
  direction: LineageDirection
): void => {
  if (!currentNode) {
    return;
  }
  if (direction === LineageDirection.Upstream) {
    currentNode.upstreamExpandPerformed = true;
  } else {
    currentNode.downstreamExpandPerformed = true;
  }
};

const trackColumnConnectionHandles = (
  params: Edge | Connection,
  tracedColumns: Set<string>,
  addTracedColumns: (column: string) => void
): void => {
  if (!tracedColumns.has(params.sourceHandle as string)) {
    addTracedColumns(params.sourceHandle as string);
  }
  if (!tracedColumns.has(params.targetHandle as string)) {
    addTracedColumns(params.targetHandle as string);
  }
};

const buildColumnLineageDetails = (
  params: Edge | Connection,
  currentEdge: EdgeDetails | undefined,
  columnConnection: boolean
): {
  updatedColumns: ColumnLineage[];
  lineageDetails: LineageDetails | undefined;
} => {
  if (!columnConnection || !currentEdge) {
    return { updatedColumns: [], lineageDetails: undefined };
  }

  const updatedColumns = getUpdatedColumnsFromEdge(params, currentEdge);

  const lineageDetails: LineageDetails = {
    pipeline: currentEdge.pipeline
      ? getEntityReferenceFromEntity(
          currentEdge.pipeline,
          currentEdge.pipelineEntityType ?? EntityType.PIPELINE
        )
      : undefined,
    columnsLineage: updatedColumns,
    description: currentEdge?.description ?? '',
    sqlQuery: currentEdge?.sqlQuery,
    tempLineageTables: currentEdge.tempLineageTables,
  };

  return { updatedColumns, lineageDetails };
};

interface PlatformViewFetchArgs {
  fqn: string;
  type: string;
}

interface EntityFetchContext {
  entity: SourceType;
  entityFqn: string;
  entityType: string;
}

const resolveEntityFetchContext = (
  entity: SourceType | undefined,
  entityFqn: string | undefined,
  entityType: string | undefined
): EntityFetchContext | undefined =>
  entity && entityFqn && entityType
    ? { entity, entityFqn, entityType }
    : undefined;

const resolveServiceFetchArgs = (
  entity: SourceType | undefined
): PlatformViewFetchArgs | undefined => {
  if (!entity?.service) {
    return undefined;
  }

  return {
    fqn: entity.service.fullyQualifiedName ?? '',
    type: entity.service.type,
  };
};

const resolveDomainFetchArgs = (
  entity: SourceType | undefined
): PlatformViewFetchArgs | undefined => {
  if (isEmpty(entity?.domains)) {
    return undefined;
  }

  return {
    fqn: entity?.domains?.[0]?.fullyQualifiedName ?? '',
    type: entity?.domains?.[0]?.type ?? '',
  };
};

const resolveDataProductFetchArgs = (
  entity: SourceType | undefined
): PlatformViewFetchArgs | undefined => {
  const dataProducts = (entity as Table)?.dataProducts ?? [];
  if (dataProducts.length === 0) {
    return undefined;
  }

  return {
    fqn: dataProducts[0]?.fullyQualifiedName ?? '',
    type: dataProducts[0]?.type ?? '',
  };
};

// Only one of Service / Domain / DataProduct platform views is active at a
// time; resolves the fetch args for whichever one is currently selected.
const resolvePlatformViewEntityFetchArgs = (
  platformView: LineagePlatformView,
  entity: SourceType | undefined
): PlatformViewFetchArgs | undefined => {
  if (platformView === LineagePlatformView.Service) {
    return resolveServiceFetchArgs(entity);
  }
  if (platformView === LineagePlatformView.Domain) {
    return resolveDomainFetchArgs(entity);
  }
  if (platformView === LineagePlatformView.DataProduct) {
    return resolveDataProductFetchArgs(entity);
  }

  return undefined;
};

interface LineageProps {
  entity?: SourceType;
  entityType?: EntityType;
  entityFqn: string;
  isPlatformLineage: boolean;
  children?: ReactNode;
}

export const Lineage = ({
  entity: entityProp,
  entityType: entityTypeProp,
  entityFqn: entityFqnProp,
  isPlatformLineage: isPlatformLineageProp,
  children,
}: LineageProps) => {
  const { t } = useTranslation();
  const location = useCustomLocation();
  const { appPreferences } = useApplicationStore();
  const { activeDomain, isDomainRestricted } = useDomainStore();
  const defaultLineageConfig = appPreferences?.lineageConfig as LineageSettings;
  const isLineageSettingsLoaded = !isUndefined(defaultLineageConfig);
  const [reactFlowInstance, setReactFlowInstance] =
    useState<ReactFlowInstance>();
  const reactFlowInstanceRef = useRef<ReactFlowInstance>();
  const lastFetchedLineageKeyRef = useRef<string>();
  const lineageFetchIdRef = useRef(0);

  const {
    lineageConfig,
    setSavedLineageConfig,
    tracedColumns,
    setTracedColumns,
    addTracedColumns,
    tracedNodes,
    setTracedNodes,
    zoomValue,
    setColumnsHavingLineage,
    setActiveLayer,
    updateActiveLayer,
    platformView,
    setPlatformView,
    isPlatformLineage,
    setIsPlatformLineage,
    activeNode,
    setActiveNode,
    selectedNode,
    setSelectedNode,
    selectedEdge,
    setSelectedEdge,
    isColumnLevelLineage,
    selectedColumn,
    sceneBand,
    setIsRepositioning,
    isDQEnabled,
    bumpLineageMutationTick,
    reset,
    setDeletionState,
    openDrawer,
    closeDrawer,
    closeAddEdgeModal,
    closeDeleteModal,
  } = useLineageStore();

  const [entityLineage, setEntityLineageState] =
    useState<EntityLineageResponse>({
      nodes: [],
      edges: [],
      entity: {} as LineageNodeType,
    });
  // Every write is pruned so an edit made with temp tables shown or hidden
  // also updates the other view (see pruneTempLineage).
  const setEntityLineage = useCallback(
    (next: SetStateAction<EntityLineageResponse>) =>
      setEntityLineageState((prev) =>
        pruneTempLineage(typeof next === 'function' ? next(prev) : next)
      ),
    []
  );
  const [lineageData, setLineageData] = useState<LineageData>();
  const [entity, setEntity] = useState<SourceType | undefined>(entityProp);
  const navigate = useNavigate();
  const [dataQualityLineage, setDataQualityLineage] =
    useState<EntityLineageResponse>();
  const [updatedEntityLineage, setUpdatedEntityLineage] =
    useState<EntityLineageResponse | null>(null);
  const {
    nodes,
    edges,
    columnEdges,
    setNodes,
    setEdges,
    removeNodeById,
    removeEdgeById,
    removeEdgesBySourceTarget,
    removeEdgesByDocId,
    onNodesChange,
  } = useMapBasedNodesEdges([], []);
  const [loading, setLoading] = useState(true);
  const [init, setInit] = useState(false);
  const [status, setStatus] = useState<LoadingState>('initial');
  const selectedQuickFilters = useLineageStore((s) => s.selectedQuickFilters);
  const [entityType, setEntityType] = useState<EntityType | undefined>(
    entityTypeProp
  );
  const queryParams = new URLSearchParams(location.search);
  // Full screen is an asset-lineage view only; the platform page has no toggle.
  const isFullScreen =
    !isPlatformLineageProp &&
    queryParams.get(FULLSCREEN_QUERY_PARAM_KEY) === 'true';
  const { ref: fullScreenRef, bounds: fullScreenBounds } =
    useFullScreenBounds(isFullScreen);
  const { showModal } = useEntityExportModalProvider();
  const [dqHighlightedEdges, setDqHighlightedEdges] = useState<Set<string>>();

  const [entityFqn, setEntityFqn] = useState<string>(entityFqnProp);

  // The URL range is read on mount and used until the store is seeded with it, so the
  // first fetch already carries the saved range. Seeding happens in a layout effect
  // (before paint) because writing the store during render updates its other
  // subscribers mid-render. Children mount only once it is seeded, because they
  // fetch on mount from the store (LineageTable in impact analysis).
  const [urlTimeFilter, setUrlTimeFilter] = useState<
    LineageTimeRange | undefined
  >(() => {
    const searchData = new URLSearchParams(location.search);

    return {
      endTime: parseEpochParam(searchData.get(LINEAGE_END_TIME_PARAM)),
      startTime: parseEpochParam(searchData.get(LINEAGE_START_TIME_PARAM)),
    };
  });
  useLayoutEffect(() => {
    if (urlTimeFilter) {
      useLineageStore.getState().setTimeFilter(urlTimeFilter);
      setUrlTimeFilter(undefined);
    }
  }, [urlTimeFilter]);
  const storeTimeFilter = useLineageStore((s) => s.timeFilter);
  const timeFilter = urlTimeFilter ?? storeTimeFilter;

  const locationSearchRef = useRef(location.search);
  locationSearchRef.current = location.search;

  useEffect(() => {
    const params = QueryString.parse(locationSearchRef.current, {
      ignoreQueryPrefix: true,
    });
    const nextStart = timeFilter.startTime?.toString();
    const nextEnd = timeFilter.endTime?.toString();
    if (
      params[LINEAGE_START_TIME_PARAM] === nextStart &&
      params[LINEAGE_END_TIME_PARAM] === nextEnd
    ) {
      return;
    }
    if (nextStart === undefined) {
      delete params[LINEAGE_START_TIME_PARAM];
    } else {
      params[LINEAGE_START_TIME_PARAM] = nextStart;
    }
    if (nextEnd === undefined) {
      delete params[LINEAGE_END_TIME_PARAM];
    } else {
      params[LINEAGE_END_TIME_PARAM] = nextEnd;
    }
    navigate(
      {
        search: QueryString.stringify(params, {
          addQueryPrefix: true,
          encode: false,
        }),
      },
      { replace: true }
    );
  }, [timeFilter.startTime, timeFilter.endTime, navigate]);

  const queryFilter = useMemo(
    () =>
      getLineageQueryFilter(
        selectedQuickFilters,
        getLineageDomainScope(isDomainRestricted, activeDomain)
      ),
    [selectedQuickFilters, activeDomain, isDomainRestricted]
  );

  // Keep local entity/entityType/entityFqn state in sync with the props the
  // mount point (EntityLineageTab / PlatformLineage) supplies; `updateEntityData`
  // can still change them imperatively afterwards without waiting on a new prop.
  useEffect(() => {
    setEntity(entityProp);
    setEntityType(entityTypeProp);
    setEntityFqn(entityFqnProp);
  }, [entityProp, entityTypeProp, entityFqnProp]);

  // Publish the entity context + platform-lineage flag to the store so
  // store-only consumers (LineageOverlays, LineageHandlersContext consumers)
  // observe the same values `<Lineage />` was supplied with.
  useEffect(() => {
    useLineageStore.getState().setEntityContext({
      entity: entityProp,
      entityType: entityTypeProp,
      entityFqn: entityFqnProp,
    });
    useLineageStore.getState().setIsPlatformLineage(isPlatformLineageProp);
  }, [entityProp, entityTypeProp, entityFqnProp, isPlatformLineageProp]);

  const { lineageLayer, lineageMode } = useMemo(() => {
    const searchData = QueryString.parse(location.search, {
      ignoreQueryPrefix: true,
    });

    return {
      lineageLayer: searchData.layers as LineageLayer[] | undefined,
      lineageMode: searchData.mode ?? 'lineage',
    };
  }, [location.search]);

  const {
    preferences: { showLineageTempTables = true },
  } = useCurrentUserPreferences();
  // What the canvas draws. `entityLineage` holds both the stored edges and the
  // temp-table hops expanded from them; edits read it, and every write is
  // pruned so both views stay consistent.
  const visibleLineage = useMemo(
    () => applyTempTableVisibility(entityLineage, showLineageTempTables),
    [entityLineage, showLineageTempTables]
  );

  const cachedEntityEdgesAndMaps = useMemo(() => {
    const seen = new Set<string>();
    const allNodes = [
      ...(visibleLineage.nodes ?? []),
      ...(visibleLineage.entity ? [visibleLineage.entity] : []),
    ].filter((n) => {
      if (seen.has(n.id)) {
        return false;
      }
      seen.add(n.id);

      return true;
    });

    return {
      allNodes,
      ...createEntityEdgesAndMaps(
        allNodes,
        visibleLineage.edges ?? [],
        entityFqn
      ),
    };
  }, [visibleLineage, entityFqn]);

  const cachedColumnEdges = useMemo(() => {
    if (!isColumnLevelLineage) {
      return {
        columnEdges: [],
        columnsHavingLineage: new Map<string, Set<string>>(),
      };
    }

    return createColumnEdges(
      cachedEntityEdgesAndMaps.allNodes,
      visibleLineage.edges ?? []
    );
  }, [
    cachedEntityEdgesAndMaps.allNodes,
    visibleLineage.edges,
    isColumnLevelLineage,
  ]);

  const cachedEdgesAndMaps = useMemo(() => {
    return {
      allNodes: cachedEntityEdgesAndMaps.allNodes,
      edges: [
        ...cachedEntityEdgesAndMaps.entityEdges,
        ...cachedColumnEdges.columnEdges,
      ],
      incomingMap: cachedEntityEdgesAndMaps.incomingMap,
      outgoingMap: cachedEntityEdgesAndMaps.outgoingMap,
      columnsHavingLineage: cachedColumnEdges.columnsHavingLineage,
    };
  }, [cachedEntityEdgesAndMaps, cachedColumnEdges]);

  const cachedNodes = useMemo(() => {
    const { allNodes, incomingMap, outgoingMap } = cachedEdgesAndMaps;

    return createNodes(
      allNodes,
      visibleLineage.edges ?? [],
      entityFqn,
      incomingMap,
      outgoingMap,
      isColumnLevelLineage
    );
  }, [
    cachedEdgesAndMaps,
    visibleLineage.edges,
    entityFqn,
    isColumnLevelLineage,
  ]);

  const fetchDataQualityLineage = async (
    fqn: string,
    type?: EntityType,
    config?: LineageConfig
  ) => {
    if (!tableClassBase.getAlertEnableStatus()) {
      return;
    }
    try {
      const dqLineageResp = await queryClient.fetchQuery(
        dataQualityLineageQuery({
          fqn,
          type,
          upstreamDepth: config?.upstreamDepth,
          queryFilter,
        })
      );
      setDataQualityLineage(dqLineageResp);
    } catch {
      setDataQualityLineage(undefined);
    }
  };

  // Counts redraws, so a layout that finishes after a newer redraw started is
  // dropped instead of drawing over the newer graph.
  const redrawCountRef = useRef(0);

  const drawLineage = useCallback(
    async (
      lineageData: EntityLineageResponse,
      recenter?: string | boolean,
      isFirstTime = false,
      activeReactFlowInstance = reactFlowInstanceRef.current
    ) => {
      if (!activeReactFlowInstance?.viewportInitialized) {
        return;
      }
      redrawCountRef.current += 1;
      const redrawId = redrawCountRef.current;
      const isLatestRedraw = () => redrawId === redrawCountRef.current;

      const lineageToDraw = applyTempTableVisibility(
        pruneTempLineage(lineageData),
        showLineageTempTables
      );
      const allNodes = getUniqueLineageNodes(lineageToDraw);

      const isSameLineageData =
        lineageData === entityLineage &&
        allNodes.length === cachedEdgesAndMaps.allNodes.length &&
        cachedEdgesAndMaps.columnsHavingLineage.size === 0 &&
        isColumnLevelLineage;

      const { updatedEdges, initialNodes, columnsLineageSet } =
        computeLineageNodesAndEdges(
          isSameLineageData,
          isFirstTime,
          cachedEdgesAndMaps,
          cachedNodes,
          allNodes,
          lineageToDraw.edges,
          entityFqn,
          isColumnLevelLineage
        );

      if (isFirstTime) {
        setNodes(initialNodes);
        setEdges(updatedEdges);

        await new Promise((resolve) => requestAnimationFrame(resolve));
      }

      // A newer redraw that finished during the frame above owns the canvas
      // and has already cleared `isRepositioning`.
      if (!isLatestRedraw()) {
        return;
      }

      setIsRepositioning(true);

      let isPreviewDrawn = false;
      const drawPreview = (preview: { nodes: Node[]; edges: Edge[] }) => {
        if (!isLatestRedraw()) {
          return;
        }
        isPreviewDrawn = true;
        setNodes(preview.nodes);
        setEdges(preview.edges);
        recenterLineage(
          recenter,
          preview.nodes,
          activeReactFlowInstance,
          zoomValue
        );
      };

      const positionedNodesEdges = await positionNodesUsingElk(
        initialNodes,
        updatedEdges,
        columnsLineageSet,
        drawPreview
      );

      // No layout means a newer redraw's layout replaced this one.
      if (!positionedNodesEdges || !isLatestRedraw()) {
        return;
      }

      setIsRepositioning(false);

      const visibleNodes = positionedNodesEdges.nodes.map((node) => ({
        ...node,
        ...(isFirstTime && { hidden: undefined }),
      }));

      const visibleEdges = positionedNodesEdges.edges.map((edge) => ({
        ...edge,
        ...(isFirstTime && { hidden: undefined }),
      }));

      setNodes(visibleNodes);
      setEdges(visibleEdges);
      setColumnsHavingLineage(columnsLineageSet);

      await recenterLineage(
        getRecenterAfterLayout(recenter, isPreviewDrawn, visibleNodes),
        visibleNodes,
        activeReactFlowInstance,
        zoomValue
      );
    },
    [
      entityLineage,
      cachedEdgesAndMaps,
      isColumnLevelLineage,
      cachedNodes,
      entityFqn,
      setIsRepositioning,
      setNodes,
      setEdges,
      setColumnsHavingLineage,
      showLineageTempTables,
      zoomValue,
    ]
  );

  // Redraws asked for in the same task (the effects of one commit, a handler
  // and an effect) run once with the newest data, since only the last one is
  // drawn. Redraws in later tasks cancel the layout still running instead.
  const drawLineageRef = useRef(drawLineage);
  drawLineageRef.current = drawLineage;
  const pendingRedrawRef = useRef<PendingRedraw>();

  const redrawLineage = useCallback(
    (
      lineageData: EntityLineageResponse,
      recenter?: string | boolean,
      isFirstTime = false,
      activeReactFlowInstance?: ReactFlowInstance
    ): Promise<void> => {
      const pending = pendingRedrawRef.current;
      if (pending) {
        pending.lineageData = lineageData;
        pending.recenter = recenter ?? pending.recenter;
        pending.isFirstTime ||= isFirstTime;
        pending.activeReactFlowInstance =
          activeReactFlowInstance ?? pending.activeReactFlowInstance;

        return pending.done;
      }

      const next: PendingRedraw = {
        lineageData,
        recenter,
        isFirstTime,
        activeReactFlowInstance,
        done: Promise.resolve(),
      };
      next.done = new Promise<void>((resolve, reject) =>
        queueMicrotask(() => {
          pendingRedrawRef.current = undefined;
          drawLineageRef
            .current(
              next.lineageData,
              next.recenter,
              next.isFirstTime,
              next.activeReactFlowInstance ?? reactFlowInstanceRef.current
            )
            .then(resolve, reject);
        })
      );
      pendingRedrawRef.current = next;

      return next.done;
    },
    []
  );

  // Showing or hiding temp tables redraws what is loaded: no refetch, so
  // expanded nodes and loaded pages stay.
  const drawnTempTablesRef = useRef(showLineageTempTables);
  useEffect(() => {
    if (drawnTempTablesRef.current === showLineageTempTables) {
      return;
    }
    drawnTempTablesRef.current = showLineageTempTables;
    redrawLineage(entityLineage);
  }, [entityLineage, redrawLineage, showLineageTempTables]);

  const updateLineageData = useCallback(
    (
      newLineageData: EntityLineageResponse,
      options: {
        shouldRedraw?: boolean;
        centerNode?: string;
        isFirstTime?: boolean;
      } = {}
    ) => {
      const { shouldRedraw = false, centerNode, isFirstTime = false } = options;

      setEntityLineage(newLineageData);

      if (shouldRedraw) {
        redrawLineage(newLineageData, centerNode, isFirstTime);
      }
    },
    [setEntityLineage, redrawLineage]
  );

  const fetchLineageData = useCallback(
    async (fqn: string, entityType: string, config?: LineageConfig) => {
      if (lineageMode === 'impact_analysis') {
        return;
      }

      // Claim the key before the request so a second trigger for the same
      // graph while this one is in flight does not fetch it again. A late
      // duplicate response redraws with the layers captured at its call and
      // wipes column rows the user has switched on since.
      lastFetchedLineageKeyRef.current = getLineageFetchKey(
        fqn,
        entityType,
        config,
        queryFilter,
        timeFilter
      );
      const fetchId = ++lineageFetchIdRef.current;
      const isSuperseded = () => fetchId !== lineageFetchIdRef.current;

      setLoading(true);
      setInit(false);

      setNodes([]);
      setEdges([]);

      try {
        const res = await queryClient.fetchQuery(
          lineageGraphQuery({
            fqn,
            entityType,
            config,
            queryFilter,
            startTime: timeFilter.startTime,
            endTime: timeFilter.endTime,
          })
        );
        if (isSuperseded()) {
          return;
        }
        setLineageData(res);

        const { nodes, edges, entity } = parseLineageData(
          res,
          fqn,
          entityFqn,
          config?.pipelineViewMode
        );
        const updatedEntityLineage = {
          nodes,
          edges,
          entity,
        };

        setEntityLineage(updatedEntityLineage);
        await redrawLineage(updatedEntityLineage, true);
      } catch (err) {
        if (isSuperseded()) {
          return;
        }
        lastFetchedLineageKeyRef.current = undefined;
        showErrorToast(
          err as AxiosError,
          t('server.entity-fetch-error', {
            entity: t('label.lineage-data-lowercase'),
          })
        );
      } finally {
        if (!isSuperseded()) {
          setInit(true);
          setLoading(false);
        }
      }
    },
    [
      setEntityLineage,
      lineageMode,
      setNodes,
      setEdges,
      queryFilter,
      timeFilter,
      entityFqn,
      redrawLineage,
      t,
    ]
  );

  const onPlatformViewChange = useCallback(
    (view: LineagePlatformView) => {
      setPlatformView(view);
      if (view !== LineagePlatformView.None) {
        setActiveLayer([]);
      }

      if (isPlatformLineage) {
        const searchData = QueryString.parse(location.search, {
          ignoreQueryPrefix: true,
        });
        navigate({
          search: QueryString.stringify({
            ...searchData,
            platformView: view === LineagePlatformView.None ? undefined : view,
          }),
        });
      }
    },
    [
      isPlatformLineage,
      location.search,
      navigate,
      setActiveLayer,
      setPlatformView,
    ]
  );

  const exportLineageData = useCallback(async () => {
    return exportLineageAsync(
      entityFqn,
      entityType ?? '',
      lineageConfig,
      queryFilter,
      timeFilter.startTime,
      timeFilter.endTime
    );
  }, [
    entityType,
    entityFqn,
    lineageConfig,
    queryFilter,
    timeFilter.startTime,
    timeFilter.endTime,
  ]);

  const onExportClick = useCallback(
    (
      exportTypes: ExportTypes[] = [ExportTypes.CSV, ExportTypes.PNG],
      onExportCallback?: (_: string) => Promise<CSVExportResponse>
    ) => {
      // The Lineage page exports the lineage map from its own header button
      // (LineageExportButton), so this serves the asset Lineage tab only.
      if (!entityFqn) {
        return;
      }

      showModal({
        name: entityFqn,
        exportTypes,
        title: t('label.lineage'),
        documentSelector: LINEAGE_EXPORT_SELECTOR,
        ...(exportTypes.includes(ExportTypes.PNG) &&
          getLineagePngExportOptions(nodes, edges)),
        onExport: onExportCallback ?? exportLineageData,
      });
    },
    [entityFqn, nodes, edges, showModal, t, exportLineageData]
  );

  const loadChildNodesHandler = useCallback(
    async (node: LineageNodeType, direction: LineageDirection, depth = 1) => {
      try {
        const res = await queryClient.fetchQuery(
          lineageGraphQuery({
            fqn: node.fullyQualifiedName ?? '',
            entityType: node.entityType ?? '',
            config: {
              ...getDirectionalDepthConfig(direction, depth),
              nodesPerLayer: lineageConfig.nodesPerLayer,
              pipelineViewMode: lineageConfig.pipelineViewMode,
            }, // load only one level of child nodes
            queryFilter,
            direction,
            startTime: timeFilter.startTime,
            endTime: timeFilter.endTime,
          })
        );

        const currentNodes = mapNodesByFqn(entityLineage.nodes ?? []);

        const updatedNodes = addBaseNodeDepthToNodes(
          node.nodeDepth ?? 0,
          res.nodes
        );

        const concatenatedLineageData = {
          nodes: {
            ...currentNodes,
            ...updatedNodes,
          },
          downstreamEdges: {
            ...lineageData?.downstreamEdges,
            ...res.downstreamEdges,
          },
          upstreamEdges: {
            ...lineageData?.upstreamEdges,
            ...res.upstreamEdges,
          },
          crossEdges: { ...lineageData?.crossEdges, ...res.crossEdges },
        };

        const { nodes: newNodes, edges: newEdges } = parseLineageData(
          concatenatedLineageData,
          node.fullyQualifiedName ?? '',
          entityFqn
        );

        const uniqueNodes = computeUniqueNodes(entityLineage.nodes, newNodes);

        const updatedEntityLineage = {
          entity: entityLineage.entity,
          nodes: uniqueNodes,
          edges: uniqWith(
            [...(entityLineage.edges ?? []), ...newEdges],
            isEqual
          ),
        };

        // remove the nodes and edges from the lineageData
        const currentNode = updatedEntityLineage.nodes.find(
          (n) => n.fullyQualifiedName === node.fullyQualifiedName
        );

        markExpandPerformed(currentNode, direction);

        updateLineageData(updatedEntityLineage, {
          shouldRedraw: true,
          centerNode: currentNode?.fullyQualifiedName,
          isFirstTime: false,
        });

        // Update only the edges in lineageData. These edges are further used in
        // processing the nodes when node is expanded.
        setLineageData((prev) => {
          return {
            nodes: prev?.nodes ?? {},
            downstreamEdges: concatenatedLineageData.downstreamEdges,
            upstreamEdges: concatenatedLineageData.upstreamEdges,
            crossEdges: concatenatedLineageData.crossEdges,
          };
        });
      } catch (err) {
        showErrorToast(
          err as AxiosError,
          t('server.entity-fetch-error', {
            entity: t('label.lineage-data-lowercase'),
          })
        );
      }
    },
    [
      lineageConfig.nodesPerLayer,
      lineageConfig.pipelineViewMode,
      queryFilter,
      timeFilter.startTime,
      timeFilter.endTime,
      entityLineage.nodes,
      entityLineage.entity,
      entityLineage.edges,
      lineageData?.downstreamEdges,
      lineageData?.upstreamEdges,
      lineageData?.crossEdges,
      entityFqn,
      updateLineageData,
      t,
    ]
  );

  const handleLineageTracing = useCallback(
    (selectedNode: Node) => {
      if (activeNode?.id === selectedNode.id && tracedNodes.size > 0) {
        return;
      }
      const { normalEdge } = getClassifiedEdge(edges);
      const connectedNodeIds = getTracedNodeIds(
        selectedNode.id,
        nodes,
        normalEdge
      );

      setTracedNodes(connectedNodeIds);
      setTracedColumns(new Set());
    },
    [
      activeNode?.id,
      tracedNodes.size,
      edges,
      nodes,
      setTracedNodes,
      setTracedColumns,
    ]
  );

  const updateEntityData = useCallback(
    (
      entityType: EntityType,
      entity?: SourceType,
      isPlatformLineage: boolean = false
    ) => {
      // Not flushSync: the canvas and the table call this from an effect, where
      // React cannot flush and warns. The store write below is what has to be
      // synchronous.
      setEntity(entity);
      setEntityFqn(entity?.fullyQualifiedName ?? '');
      setEntityType(entityType);

      // The local -> store mirror effect only re-runs on the next render;
      // push the update synchronously here too so store-only consumers
      // (LineageOverlays) never read a stale entity context in between.
      useLineageStore.getState().setEntityContext({
        entity,
        entityType,
        entityFqn: entity?.fullyQualifiedName ?? '',
      });

      setIsPlatformLineage(isPlatformLineage);
      if (isPlatformLineage && !entity) {
        onPlatformViewChange(LineagePlatformView.Service);
      }
    },
    [onPlatformViewChange, setIsPlatformLineage]
  );

  useEffect(() => {
    if (!selectedColumn || sceneBand === LineageBand.Field) {
      return;
    }

    const { connectedColumnEdges } = getAllTracedColumnEdge(
      selectedColumn,
      columnEdges
    );

    setTracedColumns(connectedColumnEdges);
    setTracedNodes(new Set());
    setSelectedEdge(undefined);
  }, [
    selectedColumn,
    columnEdges,
    sceneBand,
    setTracedColumns,
    setTracedNodes,
    setSelectedEdge,
  ]);

  const removeEdgeHandler = useCallback(
    async (edge: Edge, confirmDelete: boolean): Promise<void> => {
      if (!confirmDelete || !entityLineage) {
        return;
      }

      const customPipelineEdge = edge.data.edge.extraInfo;

      const edgeData = getEdgeDataFromEdge(edge);

      await removeLineageHandler(edgeData);
      bumpLineageMutationTick();

      let filteredEdges: EdgeDetails[] = [];

      if (customPipelineEdge) {
        filteredEdges = (entityLineage.edges ?? []).filter(
          (item) => item.extraInfo?.docId !== customPipelineEdge.docId
        );

        removeEdgesByDocId(customPipelineEdge.docId);
      } else {
        filteredEdges = (entityLineage.edges ?? []).filter(
          (item) =>
            !(
              item.fromEntity.id === edgeData.fromId &&
              item.toEntity.id === edgeData.toId
            )
        );

        const updatedNodes = removeUnconnectedNodes(edgeData, nodes, edges);
        setNodes(updatedNodes);

        removeEdgesBySourceTarget(edgeData.fromId, edgeData.toId);
      }

      setUpdatedEntityLineage(() => {
        return {
          ...entityLineage,
          edges: filteredEdges,
        };
      });
    },
    [
      bumpLineageMutationTick,
      edges,
      entityLineage,
      nodes,
      removeEdgesByDocId,
      removeEdgesBySourceTarget,
      setNodes,
    ]
  );

  const removeColumnEdge = useCallback(
    async (edge: Edge, confirmDelete: boolean) => {
      if (!confirmDelete || !entityLineage) {
        return;
      }

      const { data } = edge;
      const selectedEdge = createNewEdge(edge);
      const updatedCols =
        selectedEdge.edge.lineageDetails?.columnsLineage ?? [];
      await addLineageHandler(selectedEdge);
      bumpLineageMutationTick();

      const updatedEdgeWithColumns = (entityLineage.edges ?? []).map((obj) => {
        if (
          obj.fromEntity.id === data.edge.fromEntity.id &&
          obj.toEntity.id === data.edge.toEntity.id
        ) {
          return {
            ...obj,
            columns: updatedCols,
          };
        }

        return obj;
      });

      setEntityLineage((prev) => {
        return {
          ...prev,
          edges: updatedEdgeWithColumns,
        };
      });

      removeEdgeById(edge.id);

      // Recompute columnsHavingLineage after removing the column edge
      const seenIds = new Set<string>();
      const allNodes: LineageNodeType[] = [
        ...(entityLineage.nodes ?? []),
        ...(entityLineage.entity ? [entityLineage.entity] : []),
      ].filter((n) => {
        if (seenIds.has(n.id)) {
          return false;
        }
        seenIds.add(n.id);

        return true;
      });

      const drawn = applyTempTableVisibility(
        { ...entityLineage, nodes: allNodes, edges: updatedEdgeWithColumns },
        showLineageTempTables
      );
      const { columnsHavingLineage: updatedColumnsHavingLineage } =
        createEdgesAndEdgeMaps(
          drawn.nodes,
          drawn.edges,
          entityFqn,
          isColumnLevelLineage
        );

      setColumnsHavingLineage(updatedColumnsHavingLineage);

      closeDeleteModal();
    },
    [
      setEntityLineage,
      bumpLineageMutationTick,
      closeDeleteModal,
      entityFqn,
      entityLineage,
      isColumnLevelLineage,
      removeEdgeById,
      setColumnsHavingLineage,
      showLineageTempTables,
    ]
  );

  const removeNodeHandler = useCallback(
    async (node: Node | NodeProps) => {
      if (!entityLineage) {
        return;
      }
      // Filter column edges, as main edge will automatically remove column
      // edge on delete
      const nodeEdges = edges.filter(
        (item) => item?.data?.isColumnLineage === false
      );

      const edgesToRemove = getConnectedEdges([node as Node], nodeEdges);

      const removedEdges = await Promise.all(
        edgesToRemove.map(async (edge) => {
          const edgeData = getEdgeDataFromEdge(edge);
          await removeLineageHandler(edgeData);
          removeEdgesBySourceTarget(edgeData.fromId, edgeData.toId);

          return edgeData;
        })
      );

      const filteredEdges = withoutLineageEdges(
        entityLineage.edges ?? [],
        removedEdges
      );

      const updatedNodes = (entityLineage.nodes ?? []).filter(
        (previousNode) => previousNode.id !== node.id
      );

      removeNodeById(node.id);

      setUpdatedEntityLineage(() => {
        return {
          ...entityLineage,
          edges: filteredEdges,
          nodes: updatedNodes,
        };
      });
    },
    [entityLineage, edges, removeNodeById, removeEdgesBySourceTarget]
  );

  // A search match outside the drawn nodes: ask the root's lineage narrowed to
  // that node, which comes back with its path, and draw it on what is there.
  // Only what is not drawn is added, marked so Load more keeps its offset.
  const revealRequestRef = useRef(0);
  const revealNode = useCallback(
    async (fqn: string): Promise<boolean> => {
      // A refetch (new filter, time window or root) or a newer reveal while
      // this one is in flight makes its result stale: it is dropped.
      const fetchId = lineageFetchIdRef.current;
      const revealId = ++revealRequestRef.current;
      const isStale = () =>
        fetchId !== lineageFetchIdRef.current ||
        revealId !== revealRequestRef.current;
      try {
        const res = await queryClient.fetchQuery(
          lineageGraphQuery({
            fqn: entityFqn,
            entityType: entityType ?? '',
            config: lineageConfig,
            queryFilter: getQueryFilterWithFqn(queryFilter, fqn),
            startTime: timeFilter.startTime,
            endTime: timeFilter.endTime,
          })
        );
        if (isStale()) {
          return false;
        }
        // The drawn graph, without its Load more nodes: parsing below makes
        // fresh ones from the counts, as a Load more does.
        const drawnNodes = mapNodesByFqn(
          (entityLineage.nodes ?? []).filter(
            (node) => node.type !== EntityLineageNodeType.LOAD_MORE
          )
        );
        const downstream = getRevealAdditions(
          { nodes: drawnNodes, edges: lineageData?.downstreamEdges ?? {} },
          { nodes: res.nodes, edges: res.downstreamEdges }
        );
        const upstream = getRevealAdditions(
          { nodes: drawnNodes, edges: lineageData?.upstreamEdges ?? {} },
          { nodes: {}, edges: res.upstreamEdges }
        );
        const merged = {
          nodes: { ...drawnNodes, ...downstream.nodes },
          downstreamEdges: {
            ...lineageData?.downstreamEdges,
            ...downstream.edges,
          },
          upstreamEdges: {
            ...lineageData?.upstreamEdges,
            ...upstream.edges,
          },
          crossEdges: { ...lineageData?.crossEdges, ...res.crossEdges },
        };
        const { nodes: newNodes, edges: newEdges } = parseLineageData(
          merged,
          entityFqn,
          entityFqn
        );
        const updatedEntityLineage = {
          entity: entityLineage.entity,
          nodes: Array.from(
            new Map(newNodes.map((node) => [node.id, node])).values()
          ),
          edges: uniqWith(newEdges, isEqual),
        };
        setLineageData(merged);
        setEntityLineage(updatedEntityLineage);
        await redrawLineage(updatedEntityLineage, fqn);

        return Boolean(merged.nodes[fqn]);
      } catch (error) {
        showErrorToast(
          error as AxiosError,
          t('server.entity-fetch-error', {
            entity: t('label.lineage-data-lowercase'),
          })
        );

        return false;
      }
    },
    [
      entityFqn,
      entityType,
      lineageConfig,
      queryFilter,
      timeFilter.startTime,
      timeFilter.endTime,
      entityLineage,
      lineageData?.downstreamEdges,
      lineageData?.upstreamEdges,
      lineageData?.crossEdges,
      setEntityLineage,
      redrawLineage,
      t,
    ]
  );

  const selectLoadMoreNode = useCallback(
    async (node: Node) => {
      const { pagination_data, direction } = node.data.node;
      const { parentId, index: from } = pagination_data;

      // Find parent node to get its details
      const parentNode = nodes.find((n) => n.id === parentId);
      if (!parentNode) {
        return;
      }

      try {
        const request = getLoadMoreRequest({
          lineageConfig,
          direction,
          isFiltered: !isEmpty(queryFilter),
          root: { fqn: entityFqn, entityType: entityType ?? '' },
          parent: {
            fqn: parentNode.data.node.fullyQualifiedName,
            entityType: parentNode.data.node.entityType,
          },
          parentDepth: parentNode.data.node.nodeDepth ?? 0,
        });

        const res = await queryClient.fetchQuery(
          lineageGraphQuery({
            fqn: request.fqn,
            entityType: request.entityType,
            parentFqn: request.parentFqn,
            config: request.config,
            queryFilter,
            from,
            direction,
            startTime: timeFilter.startTime,
            endTime: timeFilter.endTime,
          })
        );

        const concatenatedLineageData = {
          nodes: {
            ...lineageData?.nodes,
            ...addBaseNodeDepthToNodes(request.baseDepth, res.nodes),
          },
          downstreamEdges: {
            ...lineageData?.downstreamEdges,
            ...res.downstreamEdges,
          },
          upstreamEdges: {
            ...lineageData?.upstreamEdges,
            ...res.upstreamEdges,
          },
          crossEdges: { ...lineageData?.crossEdges, ...res.crossEdges },
        };

        setLineageData(concatenatedLineageData);

        const { nodes: newNodes, edges: newEdges } = parseLineageData(
          concatenatedLineageData,
          parentNode.data.node.fullyQualifiedName,
          entityFqn
        );

        const uniqueNodeMap = new Map<string, (typeof newNodes)[0]>();
        newNodes.forEach((n) => uniqueNodeMap.set(n.id, n));

        const uniqueEdgeMap = new Map<string, (typeof newEdges)[0]>();
        newEdges.forEach((e) => {
          // A temp hop can join the same two tables as its stored edge.
          const key = `${e.fromEntity.id}-${e.toEntity.id}-${
            e.tempHopOf ?? ''
          }`;
          uniqueEdgeMap.set(key, e);
        });

        updateLineageData(
          {
            ...entityLineage,
            nodes: Array.from(uniqueNodeMap.values()),
            edges: Array.from(uniqueEdgeMap.values()),
          },
          {
            shouldRedraw: true,
          }
        );
      } catch (error) {
        showErrorToast(
          error as AxiosError,
          t('server.entity-fetch-error', {
            entity: t('label.lineage-data-lowercase'),
          })
        );
      }
    },
    [
      entityFqn,
      entityType,
      entityLineage,
      lineageConfig,
      lineageData?.crossEdges,
      lineageData?.downstreamEdges,
      lineageData?.nodes,
      lineageData?.upstreamEdges,
      nodes,
      queryFilter,
      t,
      timeFilter.endTime,
      timeFilter.startTime,
      updateLineageData,
    ]
  );

  const updateNodeData = useCallback(
    (entityId: string, updatedEntity: Partial<SourceType>) => {
      setNodes((prevNodes) =>
        prevNodes.map((node) => {
          if (node.id !== entityId) {
            return node;
          }

          return {
            ...node,
            data: {
              ...node.data,
              node: { ...node.data.node, ...updatedEntity },
            },
          };
        })
      );
    },
    [setNodes]
  );

  const handleEntityUpdate = useCallback(
    (updatedEntity: Partial<SourceType>) => {
      // updateNodeData matches React Flow nodes by their scene id, so use the
      // active (clicked) node's id, not selectedNode's now-real entity id.
      // The drawer omits `id` from its partial payloads (owners/tags/extension),
      // so the fallback is what actually fires in practice.
      const entityId = updatedEntity.id ?? activeNode?.id ?? '';
      updateNodeData(entityId, updatedEntity);
      // Keep the stored lineage in step, so a redraw keeps the saved values.
      setEntityLineage((prev) =>
        applyEntityUpdateToLineage(prev, entityId, updatedEntity)
      );
      setSelectedNode({ ...selectedNode, ...updatedEntity } as SourceType);
    },
    [
      activeNode?.id,
      updateNodeData,
      setEntityLineage,
      setSelectedNode,
      selectedNode,
    ]
  );

  const onNodeClick = useCallback(
    (node: Node) => {
      if (!node) {
        return;
      }

      if (node.data?.node?.isTempTable) {
        return;
      }

      if (node.type === EntityLineageNodeType.LOAD_MORE) {
        selectLoadMoreNode(node);
      } else {
        setSelectedEdge(undefined);
        setActiveNode(node);
        setSelectedNode(toDrawerEntity(node));
        openDrawer();
        // Scene nodes are keyed by scene id (`table:<uuid>`) while scene edges
        // carry entity UUIDs, so tracing here would dim every edge.
        if (!isPlatformLineage) {
          handleLineageTracing(node);
        }
      }
    },
    [
      handleLineageTracing,
      isPlatformLineage,
      openDrawer,
      selectLoadMoreNode,
      setActiveNode,
      setSelectedEdge,
      setSelectedNode,
    ]
  );

  const redraw = useCallback(async () => {
    if (entityLineage) {
      await redrawLineage(entityLineage, true);
    }
  }, [entityLineage, redrawLineage]);

  const onCloseDrawer = useCallback(() => {
    closeDrawer();
  }, [closeDrawer]);

  const onRemove = useCallback(async () => {
    try {
      setDeletionState({ ...ELEMENT_DELETE_STATE, loading: true });

      if (selectedEdge?.data?.isColumnLineage) {
        await removeColumnEdge(selectedEdge, true);
      } else {
        await removeEdgeHandler(selectedEdge as Edge, true);
      }

      // Close the modal and drop the selection in the same batch. Doing
      // this here (rather than inside the handlers) keeps `selectedEdge`
      // populated while the confirmation
      // modal is still mounted — getModalBodyText() destructures it
      // during render and would crash the tree if `selectedEdge` were
      // cleared before the modal unmounts.
      closeDeleteModal();
      setSelectedEdge(undefined);
    } catch (err) {
      showErrorToast(err as AxiosError);
    } finally {
      const { deletionState: currentDeletionState } =
        useLineageStore.getState();
      setDeletionState({
        ...currentDeletionState,
        status: 'initial',
        loading: false,
      });
    }
  }, [
    closeDeleteModal,
    removeColumnEdge,
    removeEdgeHandler,
    selectedEdge,
    setDeletionState,
    setSelectedEdge,
  ]);

  const onConnect = useCallback(
    (params: Edge | Connection) => {
      const { target, source, sourceHandle, targetHandle } = params;

      if (target === source) {
        return;
      }

      const columnConnection =
        source !== sourceHandle && target !== targetHandle;

      // Decode the source and target handle. This contains column's fqn.
      // This is further used in the Lineage API for creating the column level lineage.
      if (columnConnection) {
        trackColumnConnectionHandles(params, tracedColumns, addTracedColumns);
      }

      setStatus('waiting');
      setLoading(true);

      const targetNode = nodes?.find((n) => target === n.id);
      const sourceNode = nodes?.find((n) => source === n.id);

      if (!isUndefined(sourceNode) && !isUndefined(targetNode)) {
        const currentEdge = (entityLineage.edges ?? []).find(
          (edge) => edge.fromEntity.id === source && edge.toEntity.id === target
        );

        const newEdgeWithFqn = getLineageEdge(
          sourceNode.data.node,
          targetNode.data.node
        );

        const newEdgeWithoutFqn = getLineageEdgeForAPI(
          sourceNode.data.node,
          targetNode.data.node
        );

        const { updatedColumns, lineageDetails } = buildColumnLineageDetails(
          params,
          currentEdge,
          columnConnection
        );

        if (lineageDetails) {
          newEdgeWithoutFqn.edge.lineageDetails =
            lineageDetails as AddLineage['edge']['lineageDetails'];
        }

        addLineageHandler(newEdgeWithoutFqn)
          .then(() => {
            if (!entityLineage) {
              return;
            }
            setStatus('success');
            setLoading(false);

            const existingNodeIds = new Set(
              (entityLineage.nodes ?? []).map((n) => n.id)
            );
            const nodesToAdd = [
              sourceNode?.data.node as LineageNodeType,
              targetNode?.data.node as LineageNodeType,
            ].filter((n) => !existingNodeIds.has(n.id));

            const allNodes = [...(entityLineage.nodes ?? []), ...nodesToAdd];

            const allEdges = isUndefined(currentEdge)
              ? [...(entityLineage.edges ?? []), newEdgeWithFqn.edge]
              : entityLineage.edges ?? [];

            if (currentEdge && columnConnection) {
              currentEdge.columns = updatedColumns; // update current edge with new columns
            }

            updateLineageData({
              ...entityLineage,
              nodes: allNodes,
              edges: allEdges,
            });

            const applyNodeTypeUpdate = (node: Node) =>
              updateNodeType(node, sourceNode?.id, targetNode?.id);

            setNodes((prev) => prev.map(applyNodeTypeUpdate));

            const drawn = applyTempTableVisibility(
              { ...entityLineage, nodes: allNodes, edges: allEdges },
              showLineageTempTables
            );
            const { edges: createdEdges, columnsHavingLineage } =
              createEdgesAndEdgeMaps(
                drawn.nodes,
                drawn.edges,
                entityFqn,
                isColumnLevelLineage
              );
            setEdges(createdEdges);
            setColumnsHavingLineage(columnsHavingLineage);
          })
          .catch((err) => {
            showErrorToast(err);
          })
          .finally(() => {
            setStatus('initial');
            setLoading(false);
            setTracedNodes(new Set());
          });
      }
    },
    [
      nodes,
      tracedColumns,
      addTracedColumns,
      entityLineage,
      updateLineageData,
      setNodes,
      entityFqn,
      isColumnLevelLineage,
      setEdges,
      setColumnsHavingLineage,
      setTracedNodes,
      showLineageTempTables,
    ]
  );

  const handleModalCancel = useCallback(() => {
    closeAddEdgeModal();
    setSelectedEdge(undefined);
  }, [closeAddEdgeModal, setSelectedEdge]);

  const onAddPipelineModalSave = useCallback(
    async (pipelineData?: EntityReference) => {
      if (!selectedEdge || !entityLineage) {
        return;
      }

      setStatus('waiting');
      setLoading(true);

      const { source, target } = selectedEdge;
      const existingEdge = (entityLineage.edges ?? []).find(
        (ed) => ed.fromEntity.id === source && ed.toEntity.id === target
      );

      const edgeIndex = existingEdge
        ? (entityLineage.edges ?? []).indexOf(existingEdge)
        : -1;
      // A copy: the stored edge is the cached response's object, which must
      // not change if the save below fails.
      const updatedEdge =
        existingEdge && pipelineData
          ? {
              ...existingEdge,
              pipeline: pipelineData,
              pipelineEntityType: pipelineData.type as
                | EntityType.PIPELINE
                | EntityType.STORED_PROCEDURE,
            }
          : existingEdge;

      const { newEdge } = getNewLineageConnectionDetails(
        selectedEdge,
        pipelineData
      );

      try {
        await addLineageHandler(newEdge);
        bumpLineageMutationTick();

        setStatus('success');
        setLoading(false);

        setEntityLineage((pre) => {
          if (!selectedEdge.data || !pre) {
            return pre;
          }

          const newEdges = [...(pre.edges ?? [])];

          if (newEdges[edgeIndex]) {
            newEdges[edgeIndex] = updatedEdge as EdgeDetails;
          }

          return {
            ...pre,
            edges: newEdges,
          };
        });

        const pipelineEntityType = pipelineData?.type as
          | EntityType.PIPELINE
          | EntityType.STORED_PROCEDURE
          | undefined;
        // The column edges of this entity edge carry their own copy of the
        // stored edge; an edge-drawer save from one of them sends its
        // pipeline, so they must all hold the new one.
        setEdges((prev) =>
          updateCanvasEdgesOfStoredEdge(
            prev,
            { fromEntity: { id: source }, toEntity: { id: target } },
            (edgeDetails) => ({
              ...edgeDetails,
              pipeline: pipelineData,
              pipelineEntityType,
            })
          ).map((edge) =>
            edge.id === selectedEdge.id
              ? { ...edge, animated: !isEmpty(pipelineData) }
              : edge
          )
        );
      } catch {
        setLoading(false);
      } finally {
        setStatus('initial');
        handleModalCancel();
      }
    },
    [
      setEntityLineage,
      selectedEdge,
      entityLineage,
      bumpLineageMutationTick,
      setEdges,
      handleModalCancel,
    ]
  );

  const onEdgeDetailsUpdate = useCallback(
    async (updatedEdgeDetails: AddLineage) => {
      const { description, sqlQuery } =
        updatedEdgeDetails.edge.lineageDetails ?? {};

      try {
        await updateLineageEdge(updatedEdgeDetails);
        void invalidateLineageQueries();
        bumpLineageMutationTick();
        const applySave = withSavedEdgeDetails(updatedEdgeDetails.edge);
        setEntityLineage((prev) => ({
          ...prev,
          edges: updateLineageEdgesOfStoredEdge(
            prev.edges ?? [],
            updatedEdgeDetails.edge,
            applySave
          ),
        }));
        const currentSelectedEdge = useLineageStore.getState().selectedEdge;
        if (currentSelectedEdge) {
          setSelectedEdge({
            ...currentSelectedEdge,
            data: {
              ...currentSelectedEdge.data,
              edge: {
                ...currentSelectedEdge.data?.edge,
                columns: updatedEdgeDetails.edge.lineageDetails?.columnsLineage,
                description,
                sqlQuery,
              },
            },
          } as Edge);
        }
        // Every column edge of this entity edge carries its own copy of the
        // stored edge, so refresh all of them, not just the selected one.
        setEdges((prev) =>
          updateCanvasEdgesOfStoredEdge(
            prev,
            updatedEdgeDetails.edge,
            applySave
          )
        );
      } catch (err) {
        showErrorToast(err as AxiosError);
      }
    },
    [setEntityLineage, bumpLineageMutationTick, setSelectedEdge, setEdges]
  );

  const onNodeCollapse = useCallback(
    (node: Node | NodeProps, direction: LineageDirection) => {
      const { nodeFqn, edges: connectedEdges } = getConnectedNodesEdges(
        node as Node,
        nodes,
        edges,
        direction
      );

      setActiveNode(node as Node);

      const updatedNodes = (entityLineage.nodes ?? []).filter(
        (item) => !nodeFqn.includes(item.fullyQualifiedName ?? '')
      );
      const updatedEdges = (entityLineage.edges ?? []).filter((val) => {
        return !connectedEdges.some((connectedEdge) =>
          isEqual(connectedEdge.data.edge, val)
        );
      });

      // Find the node in updatedNodes by ID and set expandPerformed: false
      const currentNodeId = (node as Node).id;
      const nodeToUpdate = updatedNodes.find((n) => n.id === currentNodeId);
      if (nodeToUpdate) {
        if (direction === LineageDirection.Upstream) {
          nodeToUpdate.upstreamExpandPerformed = false;
        } else {
          nodeToUpdate.downstreamExpandPerformed = false;
        }
      }

      updateLineageData(
        {
          ...entityLineage,
          nodes: updatedNodes,
          edges: updatedEdges,
        },
        {
          shouldRedraw: true,
          centerNode: node.data.node.fullyQualifiedName,
          isFirstTime: false,
        }
      );
    },
    [nodes, edges, setActiveNode, entityLineage, updateLineageData]
  );

  // Effects below fire on narrow triggers; read callbacks through refs so a
  // changing callback identity doesn't re-run them.
  const redrawRef = useRef(redraw);
  redrawRef.current = redraw;

  useEffect(() => {
    redrawRef.current();
  }, [isColumnLevelLineage]);

  // "Group by layer" changes the layout, so turning it on or off, turning the
  // overlay off, changing the layers, or an asset moving to another layer (its
  // tags edited in the drawer) while grouped lays the graph out again.
  const isGroupedByArchitectureLayer = useLineageStore(
    (s) => s.isGroupedByArchitectureLayer
  );
  const {
    isEnabled: isArchitectureLayerEnabled,
    layers: architectureLayers,
    matchLayer,
  } = useArchitectureLayers();
  const isGroupedLayout =
    isGroupedByArchitectureLayer && isArchitectureLayerEnabled;
  const layerIndexById = useMemo(
    () =>
      isGroupedLayout
        ? getLayerIndexById(
            [
              ...(entityLineage.nodes ?? []),
              ...(entityLineage.entity ? [entityLineage.entity] : []),
            ],
            matchLayer
          )
        : NO_LAYER_INDEXES,
    [isGroupedLayout, entityLineage, matchLayer]
  );
  const drawnGroupingRef = useRef({
    isGroupedLayout,
    architectureLayers,
    layerIndexById,
  });

  useEffect(() => {
    const drawn = drawnGroupingRef.current;
    drawnGroupingRef.current = {
      isGroupedLayout,
      architectureLayers,
      layerIndexById,
    };
    if (
      drawn.isGroupedLayout === isGroupedLayout &&
      (!isGroupedLayout ||
        (drawn.architectureLayers === architectureLayers &&
          !hasAssetChangedLayer(drawn.layerIndexById, layerIndexById)))
    ) {
      return;
    }
    redrawRef.current();
  }, [isGroupedLayout, architectureLayers, layerIndexById]);

  const onPlatformViewUpdate = useCallback(() => {
    // The main Lineage page is drawn from the scene API by LineageMap; this
    // provider only loads the classic lineage graph for asset pages.
    if (lineageMode === 'impact_analysis' || isPlatformLineage) {
      return;
    }

    const entityFetchContext = resolveEntityFetchContext(
      entity,
      entityFqn,
      entityType
    );
    const entityFetchArgs = entityFetchContext
      ? resolvePlatformViewEntityFetchArgs(platformView, entity)
      : undefined;

    if (entityFetchArgs) {
      fetchLineageData(
        entityFetchArgs.fqn,
        entityFetchArgs.type,
        lineageConfig
      );

      return;
    }

    if (entityFetchContext && platformView === LineagePlatformView.None) {
      const fetchKey = getLineageFetchKey(
        entityFetchContext.entityFqn,
        entityFetchContext.entityType,
        lineageConfig,
        queryFilter,
        timeFilter
      );
      if (lastFetchedLineageKeyRef.current !== fetchKey) {
        fetchLineageData(
          entityFetchContext.entityFqn,
          entityFetchContext.entityType,
          lineageConfig
        );
      }
    }
  }, [
    lineageMode,
    entity,
    entityFqn,
    entityType,
    platformView,
    isPlatformLineage,
    fetchLineageData,
    lineageConfig,
    queryFilter,
    timeFilter,
  ]);

  useEffect(() => {
    if (defaultLineageConfig) {
      setSavedLineageConfig({
        upstreamDepth: defaultLineageConfig.upstreamDepth,
        downstreamDepth: defaultLineageConfig.downstreamDepth,
        pipelineViewMode: defaultLineageConfig.pipelineViewMode,
        nodesPerLayer: 50,
      });
      setActiveLayer(
        defaultLineageConfig.lineageLayer === LineageLayer.EntityLineage
          ? []
          : [defaultLineageConfig.lineageLayer]
      );
    }
  }, [defaultLineageConfig, setActiveLayer, setSavedLineageConfig]);

  useEffect(() => {
    if (updatedEntityLineage !== null) {
      setEntityLineage(dropUnreachableNodes(updatedEntityLineage, entityFqn));
    }
  }, [setEntityLineage, updatedEntityLineage, entityFqn]);

  useEffect(() => {
    if (reactFlowInstance?.viewportInitialized) {
      redrawRef.current();
    }
  }, [reactFlowInstance?.viewportInitialized]);

  const onPlatformViewUpdateRef = useRef(onPlatformViewUpdate);
  onPlatformViewUpdateRef.current = onPlatformViewUpdate;

  useEffect(() => {
    onPlatformViewUpdateRef.current();
  }, [
    platformView,
    lineageConfig,
    queryFilter,
    entityType,
    entityFqn,
    isLineageSettingsLoaded,
    lineageMode,
    timeFilter.startTime,
    timeFilter.endTime,
  ]);

  useEffect(() => {
    if (lineageLayer) {
      updateActiveLayer(lineageLayer);
    }
  }, [lineageLayer, updateActiveLayer]);

  const fetchDataQualityLineageRef = useRef(fetchDataQualityLineage);
  fetchDataQualityLineageRef.current = fetchDataQualityLineage;

  useEffect(() => {
    if (isDQEnabled) {
      fetchDataQualityLineageRef.current(entityFqn, entityType, lineageConfig);
    }
  }, [isDQEnabled, entityFqn, entityType, lineageConfig]);

  useEffect(() => {
    if (
      dataQualityLineage?.nodes &&
      !isUndefined(edges) &&
      isUndefined(dqHighlightedEdges)
    ) {
      const edgesToHighlight = dataQualityLineage.nodes
        .flatMap((dqNode) => getAllDownstreamEdges(dqNode.id, edges ?? []))
        .map((edge) => edge.id);
      const edgesToHighlightSet = new Set(edgesToHighlight);
      setDqHighlightedEdges(edgesToHighlightSet);
    }
  }, [dataQualityLineage, edges, dqHighlightedEdges]);

  // flush store values
  useEffect(() => {
    return reset;
  }, [reset]);

  // Mirror the still-local graph state (`useMapBasedNodesEdges`) to the store
  // so store-only consumers (LineageOverlays, Phase-D-migrated components)
  // read the same nodes/edges `<Lineage />` is rendering instead of defaults.
  // On the Lineage page the lineage map renders the graph and publishes it
  // itself; the classic graph here stays empty and would overwrite it.
  useEffect(() => {
    if (isPlatformLineageProp) {
      return;
    }
    const store = useLineageStore.getState();
    store.setNodes(nodes);
    store.setEdges(edges);
    store.setColumnEdges(columnEdges);
  }, [isPlatformLineageProp, nodes, edges, columnEdges]);

  // Mirror the still-local fetch-lifecycle state to the store for the same
  // reason.
  useEffect(() => {
    useLineageStore.setState({ entityLineage, loading, status, init });
  }, [entityLineage, loading, status, init]);

  // Mirror the still-local entity context to the store. This covers both the
  // prop-driven mount path (also handled above) and imperative updates from
  // `updateEntityData`, which mutates local state without a new prop.
  useEffect(() => {
    useLineageStore
      .getState()
      .setEntityContext({ entity, entityType, entityFqn });
  }, [entity, entityType, entityFqn]);

  useEffect(() => {
    useLineageStore.setState({
      dataQualityLineage,
      dqHighlightedEdges: dqHighlightedEdges ?? new Set(),
    });
  }, [dataQualityLineage, dqHighlightedEdges]);

  const onInitReactFlow = useCallback((instance: ReactFlowInstance) => {
    reactFlowInstanceRef.current = instance;
    setReactFlowInstance(instance);
    useLineageStore.getState().setReactFlowInstance(instance);
  }, []);

  const refetchLineage = useCallback(() => {
    lastFetchedLineageKeyRef.current = undefined;
    void invalidateLineageQueries();
    onPlatformViewUpdateRef.current();
  }, []);

  // Stable wrappers over the latest handlers: several close over `nodes`, which
  // changes every drag frame, and must not re-render every context consumer.
  const currentHandlers: LineageHandlersValue = {
    loadChildNodesHandler,
    removeNodeHandler,
    onNodeClick,
    onNodeCollapse,
    onConnect,
    onEdgeDetailsUpdate,
    updateEntityData,
    handleEntityUpdate,
    onExportClick,
    onInitReactFlow,
    onNodesChange,
    refetchLineage,
    revealNode,
  };
  const latestHandlersRef = useRef(currentHandlers);
  latestHandlersRef.current = currentHandlers;
  const handlers = useMemo<LineageHandlersValue>(() => {
    const latest = () => latestHandlersRef.current;

    return {
      loadChildNodesHandler: (...args) =>
        latest().loadChildNodesHandler(...args),
      removeNodeHandler: (...args) => latest().removeNodeHandler(...args),
      onNodeClick: (...args) => latest().onNodeClick(...args),
      onNodeCollapse: (...args) => latest().onNodeCollapse(...args),
      onConnect: (...args) => latest().onConnect(...args),
      onEdgeDetailsUpdate: (...args) => latest().onEdgeDetailsUpdate(...args),
      updateEntityData: (...args) => latest().updateEntityData(...args),
      handleEntityUpdate: (...args) => latest().handleEntityUpdate(...args),
      onExportClick: (...args) => latest().onExportClick(...args),
      onInitReactFlow: (...args) => latest().onInitReactFlow(...args),
      onNodesChange: (...args) => latest().onNodesChange(...args),
      refetchLineage: (...args) => latest().refetchLineage(...args),
      revealNode: (...args) => latest().revealNode(...args),
    };
  }, []);

  const overlayHandlers = useMemo<LineageOverlaysHandlers>(
    () => ({
      onConfirmDelete: onRemove,
      onConfirmAddEdge: onAddPipelineModalSave,
      onEntityUpdate: async (updatedEntity: SourceType) => {
        handleEntityUpdate(updatedEntity);
      },
      onCloseDrawer,
      onEdgeDetailsUpdate,
    }),
    [
      onRemove,
      onAddPipelineModalSave,
      handleEntityUpdate,
      onCloseDrawer,
      onEdgeDetailsUpdate,
    ]
  );

  return (
    <LineageHandlersContext.Provider value={handlers}>
      <div
        className={classNames('lineage-root', {
          'full-screen-lineage': isFullScreen,
        })}
        ref={fullScreenRef}
        style={fullScreenBounds}>
        {urlTimeFilter ? null : children}
        <LineageOverlays handlers={overlayHandlers} />
      </div>
    </LineageHandlersContext.Provider>
  );
};

export default Lineage;
