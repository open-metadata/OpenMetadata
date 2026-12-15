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
import {
  Button,
  Dialog,
  Modal,
  ModalOverlay,
  SlideoutMenu,
} from '@openmetadata/ui-core-components';
import { Home02 } from '@untitledui/icons';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { isEmpty, isEqual, isUndefined, uniqueId, uniqWith } from 'lodash';
import { LoadingState } from 'Models';
import QueryString from 'qs';
import {
  createContext,
  DragEvent,
  lazy,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { flushSync } from 'react-dom';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import {
  Connection,
  Edge,
  getConnectedEdges,
  getIncomers,
  getOutgoers,
  Node,
  NodeProps,
  ReactFlowInstance,
  useKeyPress,
} from 'reactflow';
import 'reactflow/dist/style.css';
import withSuspenseFallback from '../../components/AppRouter/withSuspenseFallback';
import TitleBreadcrumb from '../../components/common/TitleBreadcrumb/TitleBreadcrumb.component';
import { useEntityExportModalProvider } from '../../components/Entity/EntityExportModalProvider/EntityExportModalProvider.component';
import { CSVExportResponse } from '../../components/Entity/EntityExportModalProvider/EntityExportModalProvider.interface';
import EdgeInfoDrawer from '../../components/Entity/EntityInfoDrawer/EdgeInfoDrawer.component';
import AddPipeLineModal from '../../components/Entity/EntityLineage/AppPipelineModel/AddPipeLineModal';
import '../../components/Entity/EntityLineage/entity-lineage.style.less';
import {
  ElementLoadingState,
  LineageConfig,
} from '../../components/Entity/EntityLineage/EntityLineage.interface';
import EntityLineageSidebar from '../../components/Entity/EntityLineage/EntityLineageSidebar.component';
import NodeSuggestions from '../../components/Entity/EntityLineage/NodeSuggestions.component';
import { ExploreQuickFilterField } from '../../components/Explore/ExplorePage.interface';
import {
  EdgeDetails,
  EntityLineageResponse,
  LineageData,
  LineageNodeType,
  NodeData,
} from '../../components/Lineage/Lineage.interface';
import LineageNodeRemoveButton from '../../components/Lineage/LineageNodeRemoveButton';
import { SourceType } from '../../components/SearchedData/SearchedData.interface';
import { FULLSCREEN_QUERY_PARAM_KEY } from '../../constants/constants';
import {
  ExportTypes,
  LINEAGE_EXPORT_SELECTOR,
} from '../../constants/Export.constants';
import { ELEMENT_DELETE_STATE } from '../../constants/Lineage.constants';
import { EntityLineageNodeType, EntityType } from '../../enums/entity.enum';
import { AddLineage } from '../../generated/api/lineage/addLineage';
import { LineageDirection } from '../../generated/api/lineage/lineageDirection';
import { LineageSettings } from '../../generated/configuration/lineageSettings';
import { Table } from '../../generated/entity/data/table';
import { LineageLayer } from '../../generated/settings/settings';
import {
  ColumnLineage,
  EntityReference,
  LineageDetails,
} from '../../generated/type/entityLineage';
import { useCurrentUserPreferences } from '../../hooks/currentUserStore/useCurrentUserStore';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import useCustomLocation from '../../hooks/useCustomLocation/useCustomLocation';
import { useDomainStore } from '../../hooks/useDomainStore';
import { useFqn } from '../../hooks/useFqn';
import { useLineageStore } from '../../hooks/useLineageStore';
import { useMapBasedNodesEdges } from '../../hooks/useMapBasedNodesEdges';
import {
  exportLineageAsync,
  getDataQualityLineage,
  getLineageDataByFQN,
  getPlatformLineage,
  updateLineageEdge,
} from '../../rest/lineageAPI';
import { drawEdgesForExport } from '../../utils/CanvasUtils';
import { getCurrentISODate } from '../../utils/date-time/DateTimeUtils';
import { getEntityBreadcrumbs } from '../../utils/EntityBreadcrumbPureUtils';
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
  getModalBodyText,
  getNewLineageConnectionDetails,
  getUpdatedColumnsFromEdge,
} from '../../utils/EntityLineageEdgeUtils';
import {
  centerNodePosition,
  getViewportForLineageExport,
} from '../../utils/EntityLineageLayoutUtils';
import {
  createNodes,
  getConnectedNodesEdges,
  getEntityTypeFromPlatformView,
  getNodeLineageData,
  getUpstreamDownstreamNodesEdges,
  removeUnconnectedNodes,
} from '../../utils/EntityLineageNodeUtils';
import {
  addLineageHandler,
  parseLineageData,
  removeLineageHandler,
} from '../../utils/EntityLineagePureUtils';
import { updateNodeType } from '../../utils/EntityPureUtils';
import { getEntityReferenceFromEntity } from '../../utils/EntityReferenceUtils';
import { positionNodesUsingElk } from '../../utils/Lineage/Layout/ElkLayoutUtils';
import {
  getLineageQueryFilter,
  getLoadMoreRequest,
  getQueryFilterWithFqn,
  getRevealAdditions,
} from '../../utils/Lineage/LineageQuery.utils';
import {
  addBaseNodeDepthToNodes,
  getLineageDomainScope,
} from '../../utils/Lineage/LineageUtils';
import tableClassBase from '../../utils/TableClassBase';
import { showErrorToast } from '../../utils/ToastUtils';
import { useTourProvider } from '../TourProvider/TourProvider';
import {
  LineageContextType,
  LineagePlatformView,
  LineageProviderProps,
  LineageTimeRange,
} from './LineageProvider.interface';

const LINEAGE_START_TIME_PARAM = 'lineageStartTime';
const LINEAGE_END_TIME_PARAM = 'lineageEndTime';

const EntitySummaryPanel = withSuspenseFallback(
  lazy(
    () =>
      import(
        '../../components/Explore/EntitySummaryPanel/EntitySummaryPanel.component'
      )
  )
);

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

export const LineageContext = createContext({} as LineageContextType);

const LineageProvider = ({ children }: LineageProviderProps) => {
  const { t } = useTranslation();
  const { fqn: decodedFqn } = useFqn();
  const location = useCustomLocation();
  const { isTourOpen, isTourPage, tourMockDatasetData } = useTourProvider();
  const { appPreferences } = useApplicationStore();
  const { activeDomain, isDomainRestricted } = useDomainStore();
  const { preferences } = useCurrentUserPreferences();
  const defaultLineageConfig = appPreferences?.lineageConfig as LineageSettings;
  const isLineageSettingsLoaded = !isUndefined(defaultLineageConfig);
  const [reactFlowInstance, setReactFlowInstance] =
    useState<ReactFlowInstance>();
  const reactFlowInstanceRef = useRef<ReactFlowInstance>();
  const lastFetchedLineageKeyRef = useRef<string>();
  // Bumped by each graph fetch: a search reveal started before it is stale.
  const lineageFetchIdRef = useRef(0);
  const revealRequestRef = useRef(0);

  const {
    isEditMode,
    lineageConfig,
    setLineageConfig,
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
    setSelectedColumn,
    setIsRepositioning,
    isDQEnabled,
    reset,
  } = useLineageStore();

  const [showAddEdgeModal, setShowAddEdgeModal] = useState<boolean>(false);
  const [entityLineage, setEntityLineage] = useState<EntityLineageResponse>({
    nodes: [],
    edges: [],
    entity: {} as LineageNodeType,
  });
  const [lineageData, setLineageData] = useState<LineageData>();
  const [entity, setEntity] = useState<SourceType>();
  const navigate = useNavigate();
  const [dataQualityLineage, setDataQualityLineage] =
    useState<EntityLineageResponse>();
  const [updatedEntityLineage, setUpdatedEntityLineage] =
    useState<EntityLineageResponse | null>(null);
  const [showDeleteModal, setShowDeleteModal] = useState<boolean>(false);
  const [deletionState, setDeletionState] = useState<{
    loading: boolean;
    status: ElementLoadingState;
  }>(ELEMENT_DELETE_STATE);
  const {
    nodes,
    edges,
    columnEdges,
    setNodes,
    setEdges,
    onNodesChange,
    onEdgesChange,
    removeNodeById,
    removeEdgeById,
    removeEdgesBySourceTarget,
    removeEdgesByDocId,
    addNodes,
    updateEdge,
  } = useMapBasedNodesEdges([], []);
  const [loading, setLoading] = useState(true);
  const [init, setInit] = useState(false);
  const [status, setStatus] = useState<LoadingState>('initial');
  const [newAddedNode, setNewAddedNode] = useState<Node>({} as Node);
  const [selectedQuickFilters, setSelectedQuickFilters] = useState<
    ExploreQuickFilterField[]
  >([]);
  const [entityType, setEntityType] = useState<EntityType>();
  const queryParams = new URLSearchParams(location.search);
  const isFullScreen = queryParams.get(FULLSCREEN_QUERY_PARAM_KEY) === 'true';
  const deletePressed = useKeyPress('Delete');
  const backspacePressed = useKeyPress('Backspace');
  const { showModal } = useEntityExportModalProvider();
  const [dqHighlightedEdges, setDqHighlightedEdges] = useState<Set<string>>();

  // Add state for entityFqn that can be updated independently of URL params
  const [entityFqn, setEntityFqn] = useState<string>(decodedFqn);
  const [isDrawerOpen, setIsDrawerOpen] = useState<boolean>(false);

  const [timeFilter, setTimeFilterState] = useState<LineageTimeRange>(() => {
    const searchData = new URLSearchParams(location.search);

    return {
      endTime: parseEpochParam(searchData.get(LINEAGE_END_TIME_PARAM)),
      startTime: parseEpochParam(searchData.get(LINEAGE_START_TIME_PARAM)),
    };
  });

  const queryFilter = useMemo(
    () =>
      getLineageQueryFilter(
        selectedQuickFilters,
        getLineageDomainScope(isDomainRestricted, activeDomain)
      ),
    [selectedQuickFilters, activeDomain, isDomainRestricted]
  );

  const setTimeFilter = useCallback(
    (range: LineageTimeRange) => {
      setTimeFilterState(range);
      const params = QueryString.parse(location.search, {
        ignoreQueryPrefix: true,
      });
      if (range.startTime === undefined) {
        delete params[LINEAGE_START_TIME_PARAM];
      } else {
        params[LINEAGE_START_TIME_PARAM] = String(range.startTime);
      }
      if (range.endTime === undefined) {
        delete params[LINEAGE_END_TIME_PARAM];
      } else {
        params[LINEAGE_END_TIME_PARAM] = String(range.endTime);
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
    },
    [location.search, navigate]
  );

  // Update entityFqn when decodedFqn changes (for backward compatibility)
  useEffect(() => {
    if (decodedFqn) {
      setEntityFqn(decodedFqn);
    }
  }, [decodedFqn]);

  // Function to update entityFqn
  const updateEntityFqn = useCallback((fqn: string) => {
    setEntityFqn(fqn);
  }, []);

  const { lineageLayer, lineageMode } = useMemo(() => {
    const searchData = QueryString.parse(location.search, {
      ignoreQueryPrefix: true,
    });

    return {
      lineageLayer: searchData.layers as LineageLayer[] | undefined,
      lineageMode: searchData.mode ?? 'lineage',
    };
  }, [location.search]);

  const cachedEntityEdgesAndMaps = useMemo(() => {
    const seen = new Set<string>();
    const allNodes = [
      ...(entityLineage.nodes ?? []),
      ...(entityLineage.entity ? [entityLineage.entity] : []),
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
        entityLineage.edges ?? [],
        entityFqn
      ),
    };
  }, [entityLineage, entityFqn]);

  const cachedColumnEdges = useMemo(() => {
    if (!isColumnLevelLineage) {
      return {
        columnEdges: [],
        columnsHavingLineage: new Map<string, Set<string>>(),
      };
    }

    return createColumnEdges(
      cachedEntityEdgesAndMaps.allNodes,
      entityLineage.edges ?? []
    );
  }, [
    cachedEntityEdgesAndMaps.allNodes,
    entityLineage.edges,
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
      entityLineage.edges ?? [],
      entityFqn,
      incomingMap,
      outgoingMap,
      isColumnLevelLineage
    );
  }, [
    cachedEdgesAndMaps,
    entityLineage.edges,
    entityFqn,
    isColumnLevelLineage,
    isEditMode,
  ]);

  const fetchDataQualityLineage = async (
    fqn: string,
    config?: LineageConfig
  ) => {
    if (isTourOpen || !tableClassBase.getAlertEnableStatus()) {
      return;
    }
    try {
      const dqLineageResp = await getDataQualityLineage(
        fqn,
        config,
        queryFilter
      );
      setDataQualityLineage(dqLineageResp);
    } catch {
      setDataQualityLineage(undefined);
    }
  };

  const redrawLineage = useCallback(
    async (
      lineageData: EntityLineageResponse,
      recenter?: string | boolean,
      isFirstTime = false,
      activeReactFlowInstance = reactFlowInstanceRef.current
    ) => {
      if (!activeReactFlowInstance?.viewportInitialized) {
        return;
      }

      const seen = new Set<string>();
      const allNodes = [
        ...(lineageData.nodes ?? []),
        ...(lineageData.entity ? [lineageData.entity] : []),
      ].filter((n) => {
        if (seen.has(n.id)) {
          return false;
        }
        seen.add(n.id);

        return true;
      });

      const isSameLineageData =
        lineageData === entityLineage &&
        allNodes.length === cachedEdgesAndMaps.allNodes.length &&
        cachedEdgesAndMaps.columnsHavingLineage.size === 0 &&
        isColumnLevelLineage;

      let updatedEdges: Edge[];
      let initialNodes: Node[];
      let columnsLineageSet: Map<string, Set<string>>;

      if (isSameLineageData) {
        updatedEdges = isFirstTime
          ? cachedEdgesAndMaps.edges.map((edge) => ({
              ...edge,
              hidden: true,
            }))
          : cachedEdgesAndMaps.edges;

        initialNodes = isFirstTime
          ? cachedNodes.map((node) => ({
              ...node,
              hidden: true,
            }))
          : cachedNodes;

        columnsLineageSet = cachedEdgesAndMaps.columnsHavingLineage;
      } else {
        const edgesAndMaps = createEdgesAndEdgeMaps(
          allNodes,
          lineageData.edges ?? [],
          entityFqn,
          isColumnLevelLineage,
          isFirstTime ? true : undefined
        );

        updatedEdges = edgesAndMaps.edges;
        columnsLineageSet = edgesAndMaps.columnsHavingLineage;

        initialNodes = createNodes(
          allNodes,
          lineageData.edges ?? [],
          entityFqn,
          edgesAndMaps.incomingMap,
          edgesAndMaps.outgoingMap,
          isColumnLevelLineage,
          isFirstTime ? true : undefined
        );
      }

      if (isFirstTime) {
        setNodes(initialNodes);
        setEdges(updatedEdges);

        await new Promise((resolve) => requestAnimationFrame(resolve));
      }

      setIsRepositioning(true);

      const positionedNodesEdges = await positionNodesUsingElk(
        initialNodes,
        updatedEdges,
        columnsLineageSet
      );

      setIsRepositioning(false);

      const visibleNodes = positionedNodesEdges.nodes.map((node) => ({
        ...node,
        ...(isFirstTime && { hidden: undefined }),
      }));

      const visibleEdges = positionedNodesEdges.edges.map((edge) => ({
        ...edge,
        ...(isFirstTime && { hidden: undefined }),
      }));

      if (recenter) {
        // If recenter is a string, find the node with the matching fullyQualifiedName
        // else fallback to rootNode
        const nodeToFocus =
          typeof recenter === 'string'
            ? visibleNodes.find(
                (n) => n.data.node.fullyQualifiedName === recenter
              )
            : visibleNodes.find((n) => n.data.isRootNode);

        if (nodeToFocus) {
          centerNodePosition(nodeToFocus, activeReactFlowInstance, zoomValue);
        } else if (visibleNodes.length > 0) {
          centerNodePosition(
            visibleNodes[0],
            activeReactFlowInstance,
            zoomValue
          );
        }
      }

      setNodes(visibleNodes);
      setEdges(visibleEdges);
      setColumnsHavingLineage(columnsLineageSet);
    },
    [
      entityFqn,
      isEditMode,
      zoomValue,
      isColumnLevelLineage,
      entityLineage,
      cachedEdgesAndMaps,
      cachedNodes,
    ]
  );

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
    [redrawLineage]
  );

  const fetchPlatformLineage = useCallback(
    async (view: string, config?: LineageConfig) => {
      try {
        setLoading(true);
        setInit(false);
        const res = await getPlatformLineage({
          config,
          view,
        });

        setLineageData(res);

        const { nodes, edges, entity } = parseLineageData(
          res,
          '',
          entityFqn,
          config?.pipelineViewMode
        );
        const updatedEntityLineage = {
          nodes,
          edges,
          entity,
        };

        setEntityLineage(updatedEntityLineage);
      } catch (err) {
        showErrorToast(
          err as AxiosError,
          t('server.entity-fetch-error', {
            entity: t('label.lineage-data-lowercase'),
          })
        );
      } finally {
        setInit(true);
        setLoading(false);
      }
    },
    [entityFqn]
  );

  const fetchLineageData = useCallback(
    async (fqn: string, entityType: string, config?: LineageConfig) => {
      if (isTourOpen || lineageMode === 'impact_analysis') {
        return;
      }

      setLoading(true);
      setInit(false);
      lineageFetchIdRef.current += 1;

      setNodes([]);
      setEdges([]);

      try {
        const res = await getLineageDataByFQN({
          fqn,
          entityType,
          config,
          queryFilter,
          startTime: timeFilter.startTime,
          endTime: timeFilter.endTime,
        });
        lastFetchedLineageKeyRef.current = getLineageFetchKey(
          fqn,
          entityType,
          config,
          queryFilter,
          timeFilter
        );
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
        showErrorToast(
          err as AxiosError,
          t('server.entity-fetch-error', {
            entity: t('label.lineage-data-lowercase'),
          })
        );
      } finally {
        setInit(true);
        setLoading(false);
      }
    },
    [
      queryFilter,
      entityFqn,
      lineageMode,
      timeFilter.startTime,
      timeFilter.endTime,
      redrawLineage,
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
    [isPlatformLineage, location.search]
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
      if (!entityFqn && !isPlatformLineage) {
        return;
      }

      const effectiveExportTypes = isPlatformLineage
        ? [ExportTypes.PNG]
        : exportTypes;
      const includePNG = effectiveExportTypes.includes(ExportTypes.PNG);
      const exportViewport = includePNG
        ? getViewportForLineageExport(nodes, LINEAGE_EXPORT_SELECTOR)
        : undefined;

      showModal({
        ...(isPlatformLineage
          ? {
              name: `${t('label.lineage')}_${getCurrentISODate()}`,
              exportTypes: [ExportTypes.PNG],
            }
          : {
              name: entityFqn,
              exportTypes,
            }),
        title: t('label.lineage'),
        documentSelector: LINEAGE_EXPORT_SELECTOR,
        viewport: exportViewport,
        renderEdgesOverlay:
          includePNG && exportViewport
            ? (imageWidth, imageHeight, padding, pixelRatio) => {
                const nodeMap = new Map(nodes.map((n) => [n.id, n]));
                const { columnsInCurrentPages } = useLineageStore.getState();

                return drawEdgesForExport(
                  edges,
                  nodeMap,
                  exportViewport,
                  imageWidth,
                  imageHeight,
                  padding,
                  pixelRatio,
                  columnsInCurrentPages
                );
              }
            : undefined,
        onExport: onExportCallback ?? exportLineageData,
      });
    },
    [
      entityType,
      entityFqn,
      lineageConfig,
      queryFilter,
      nodes,
      edges,
      isPlatformLineage,
    ]
  );

  const loadChildNodesHandler = useCallback(
    async (node: LineageNodeType, direction: LineageDirection, depth = 1) => {
      try {
        const res = await getLineageDataByFQN({
          fqn: node.fullyQualifiedName ?? '',
          entityType: node.entityType ?? '',
          config: {
            upstreamDepth: direction === LineageDirection.Upstream ? depth : 0,
            downstreamDepth:
              direction === LineageDirection.Downstream ? depth : 0,
            nodesPerLayer: lineageConfig.nodesPerLayer,
            pipelineViewMode: lineageConfig.pipelineViewMode,
          }, // load only one level of child nodes
          queryFilter,
          direction,
          startTime: timeFilter.startTime,
          endTime: timeFilter.endTime,
        });

        const currentNodes: Record<string, NodeData> = {};
        for (const node of entityLineage.nodes ?? []) {
          currentNodes[node.fullyQualifiedName ?? ''] = {
            entity: node,
            paging: node.paging ?? {
              entityDownstreamCount: 0,
              entityUpstreamCount: 0,
            },
          };
        }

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

        const existingFqnSet = new Set(
          (entityLineage.nodes ?? []).map((n) => n.fullyQualifiedName)
        );
        const uniqueNodes = [
          ...(entityLineage.nodes ?? []),
          ...(newNodes ?? []).filter(
            (nNode) => !existingFqnSet.has(nNode.fullyQualifiedName)
          ),
        ];

        const updatedEntityLineage = {
          entity: entityLineage.entity,
          nodes: uniqueNodes,
          edges: uniqWith(
            [...(entityLineage.edges ?? []), ...newEdges],
            isEqual
          ),
        };

        // remove the nodes and edges from the lineageData
        const visibleNodes: Record<string, NodeData> = {};
        for (const node of uniqueNodes) {
          visibleNodes[node.fullyQualifiedName ?? ''] = {
            entity: node,
            paging: node.paging ?? {
              entityDownstreamCount: 0,
              entityUpstreamCount: 0,
            },
          };
        }

        const currentNode = updatedEntityLineage.nodes.find(
          (n) => n.fullyQualifiedName === node.fullyQualifiedName
        );

        if (currentNode) {
          if (direction === LineageDirection.Upstream) {
            currentNode.upstreamExpandPerformed = true;
          } else {
            currentNode.downstreamExpandPerformed = true;
          }
        }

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
      nodes,
      edges,
      lineageConfig,
      entityLineage,
      setEntityLineage,
      queryFilter,
      entityFqn,
      timeFilter.startTime,
      timeFilter.endTime,
      lineageData?.downstreamEdges,
      lineageData?.upstreamEdges,
      lineageData?.crossEdges,
    ]
  );

  const handleLineageTracing = useCallback(
    (selectedNode: Node) => {
      if (activeNode?.id === selectedNode.id && tracedNodes.size > 0) {
        return;
      }
      const { normalEdge } = getClassifiedEdge(edges);
      const connectedNodeIds = new Set<string>([selectedNode.id]);
      const nodesToProcess = [selectedNode];
      let processIndex = 0;

      while (processIndex < nodesToProcess.length) {
        const node = nodesToProcess[processIndex++];
        const incomers = getIncomers(node, nodes, normalEdge);
        for (const incomer of incomers) {
          if (!connectedNodeIds.has(incomer.id)) {
            connectedNodeIds.add(incomer.id);
            nodesToProcess.push(incomer);
          }
        }
      }

      nodesToProcess.length = 0;
      nodesToProcess.push(selectedNode);
      processIndex = 0;

      while (processIndex < nodesToProcess.length) {
        const node = nodesToProcess[processIndex++];
        const outgoers = getOutgoers(node, nodes, normalEdge);
        for (const outgoer of outgoers) {
          if (!connectedNodeIds.has(outgoer.id)) {
            connectedNodeIds.add(outgoer.id);
            nodesToProcess.push(outgoer);
          }
        }
      }

      setTracedNodes(connectedNodeIds);
      setTracedColumns(new Set());
    },
    [nodes, edges, activeNode, tracedNodes]
  );

  const updateEntityData = useCallback(
    (
      entityType: EntityType,
      entity?: SourceType,
      isPlatformLineage: boolean = false
    ) => {
      flushSync(() => {
        setEntity(entity);
        setEntityFqn(entity?.fullyQualifiedName ?? '');
        setEntityType(entityType);
      });

      // This runs after React states are committed
      setIsPlatformLineage(isPlatformLineage);
      if (isPlatformLineage && !entity) {
        onPlatformViewChange(LineagePlatformView.Service);
      }
    },
    []
  );

  useEffect(() => {
    if (!selectedColumn) {
      return;
    }

    const { connectedColumnEdges } = getAllTracedColumnEdge(
      selectedColumn,
      columnEdges
    );

    setTracedColumns(connectedColumnEdges);
    setTracedNodes(new Set());
    setSelectedEdge(undefined);
  }, [selectedColumn, columnEdges]);

  const onColumnMouseEnter = useCallback(
    (column: string) => {
      const { connectedColumnEdges } = getAllTracedColumnEdge(
        column,
        columnEdges
      );
      setTracedColumns(connectedColumnEdges);
    },
    [columnEdges]
  );

  const removeEdgeHandler = async (
    edge: Edge,
    confirmDelete: boolean
  ): Promise<void> => {
    if (!confirmDelete || !entityLineage) {
      return;
    }

    const customPipelineEdge = edge.data.edge.extraInfo;

    const edgeData = getEdgeDataFromEdge(edge);

    await removeLineageHandler(edgeData);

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
  };

  const removeColumnEdge = async (edge: Edge, confirmDelete: boolean) => {
    if (!confirmDelete || !entityLineage) {
      return;
    }

    const { data } = edge;
    const selectedEdge = createNewEdge(edge);
    const updatedCols = selectedEdge.edge.lineageDetails?.columnsLineage ?? [];
    await addLineageHandler(selectedEdge);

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

    const { columnsHavingLineage: updatedColumnsHavingLineage } =
      createEdgesAndEdgeMaps(
        allNodes,
        updatedEdgeWithColumns,
        entityFqn,
        isColumnLevelLineage
      );

    setColumnsHavingLineage(updatedColumnsHavingLineage);

    setShowDeleteModal(false);
  };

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

      const filteredEdges: EdgeDetails[] = [];

      await Promise.all(
        edgesToRemove.map(async (edge) => {
          const edgeData = getEdgeDataFromEdge(edge);
          await removeLineageHandler(edgeData);

          filteredEdges.push(
            ...(entityLineage.edges ?? []).filter(
              (item) =>
                !(
                  item.fromEntity.id === edgeData.fromId &&
                  item.toEntity.id === edgeData.toId
                )
            )
          );

          removeEdgesBySourceTarget(edgeData.fromId, edgeData.toId);
        })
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

      setNewAddedNode({} as Node);
    },
    [nodes, entityLineage]
  );

  function onEntitySelect(selectedEntity: EntityReference, nodeId: string) {
    const isExistingNode =
      !isUndefined(selectedEntity.fullyQualifiedName) &&
      nodes.some(
        (n) =>
          n.data?.node?.fullyQualifiedName === selectedEntity.fullyQualifiedName
      );
    if (isExistingNode) {
      setNodes((es) =>
        es
          .map((n) =>
            n.id.includes(nodeId)
              ? {
                  ...n,
                  selectable: true,
                  className: `${n.className} selected`,
                }
              : n
          )
          .filter((es) => es.id !== nodeId)
      );
      setNewAddedNode({} as Node);
    } else {
      setNodes((es) => {
        return es.map((el) => {
          if (el.id === nodeId) {
            return {
              ...el,
              connectable: true,
              selectable: true,
              id: selectedEntity.id,
              data: {
                saved: false,
                node: getNodeLineageData(selectedEntity),
              },
            };
          } else {
            return el;
          }
        });
      });
    }
  }

  const onNodeDrop = (event: DragEvent, reactFlowBounds: DOMRect) => {
    event.preventDefault();
    const entityType = event.dataTransfer.getData('application/reactflow');
    if (entityType) {
      const position = reactFlowInstance?.project({
        x: event.clientX - (reactFlowBounds?.left ?? 0),
        y: event.clientY - (reactFlowBounds?.top ?? 0),
      });
      const nodeId = uniqueId();
      const newNode = {
        id: nodeId,
        nodeType: EntityLineageNodeType.DEFAULT,
        position,
        className: '',
        connectable: false,
        selectable: false,
        type: EntityLineageNodeType.DEFAULT,
        data: {
          label: (
            <>
              <LineageNodeRemoveButton
                onRemove={() => removeNodeHandler(newNode as Node)}
              />

              <NodeSuggestions
                entityType={entityType}
                onSelectHandler={(value) => onEntitySelect(value, nodeId)}
              />
            </>
          ),
          isEditMode,
          isNewNode: true,
        },
      };
      addNodes([newNode as Node]);

      setNewAddedNode(newNode as Node);
    }
  };

  // A search match outside the drawn nodes: ask the root's lineage narrowed to
  // that node, which comes back with its path, and draw it on what is there.
  // Only what is not drawn is added, marked so Load more keeps its offset.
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
        const res = await getLineageDataByFQN({
          fqn: entityFqn,
          entityType: entityType ?? '',
          config: lineageConfig,
          queryFilter: getQueryFilterWithFqn(queryFilter, fqn),
          startTime: timeFilter.startTime,
          endTime: timeFilter.endTime,
        });
        if (isStale()) {
          return false;
        }
        // The drawn graph, without its Load more nodes: parsing below makes
        // fresh ones from the counts, as a Load more does.
        const drawnNodes: Record<string, NodeData> = {};
        for (const drawn of entityLineage.nodes ?? []) {
          if (drawn.type !== EntityLineageNodeType.LOAD_MORE) {
            drawnNodes[drawn.fullyQualifiedName ?? ''] = {
              entity: drawn,
              paging: drawn.paging ?? {
                entityDownstreamCount: 0,
                entityUpstreamCount: 0,
              },
              nodeDepth: drawn.nodeDepth,
            };
          }
        }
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
      redrawLineage,
      t,
    ]
  );

  const selectLoadMoreNode = async (node: Node) => {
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

      const res = await getLineageDataByFQN({
        fqn: request.fqn,
        entityType: request.entityType,
        parentFqn: request.parentFqn,
        config: request.config,
        queryFilter,
        from,
        direction,
        startTime: timeFilter.startTime,
        endTime: timeFilter.endTime,
      });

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
        const key = `${e.fromEntity.id}-${e.toEntity.id}`;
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
  };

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
      const entityId = updatedEntity.id ?? selectedNode?.id ?? '';
      updateNodeData(entityId, updatedEntity);
      setSelectedNode({ ...selectedNode, ...updatedEntity } as SourceType);
    },
    [updateNodeData, selectedNode]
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
        setSelectedNode(node.data.node as SourceType);
        setIsDrawerOpen(true);
        handleLineageTracing(node);
      }
    },
    [handleLineageTracing, selectedColumn]
  );

  const onPaneClick = useCallback(() => {
    setTracedNodes(new Set());
    setTracedColumns(new Set());
    setSelectedColumn('');
    setActiveNode(undefined);
    setSelectedNode(undefined);
    setIsDrawerOpen(false);
  }, []);

  const onEdgeClick = useCallback((edge: Edge) => {
    setSelectedEdge(edge);
    setIsDrawerOpen(true);
    setActiveNode(undefined);
    setSelectedNode(undefined);
    setTracedNodes(new Set());
    const { sourceHandle, targetHandle } = edge;
    if (sourceHandle && targetHandle) {
      setTracedColumns(new Set([sourceHandle, targetHandle]));
    }
  }, []);

  const redraw = useCallback(async () => {
    if (entityLineage) {
      await redrawLineage(entityLineage, true);
    }
  }, [entityLineage, redrawLineage]);

  const onInitReactFlow = (reactFlowInstance: ReactFlowInstance) => {
    reactFlowInstanceRef.current = reactFlowInstance;
    setReactFlowInstance(reactFlowInstance);
    if (reactFlowInstance.viewportInitialized) {
      redrawLineage(entityLineage, true, false, reactFlowInstance);
    }
  };

  const onCloseDrawer = useCallback(() => {
    setIsDrawerOpen(false);
  }, []);

  const onRemove = useCallback(async () => {
    try {
      setDeletionState({ ...ELEMENT_DELETE_STATE, loading: true });

      if (selectedEdge?.data?.isColumnLineage) {
        await removeColumnEdge(selectedEdge, true);
      } else {
        await removeEdgeHandler(selectedEdge as Edge, true);
      }

      // Close the modal and drop the selection in the same batch so the
      // floating edit/delete button in EdgeInteractionOverlay unmounts
      // right after removal. Doing this here (rather than inside the
      // handlers) keeps `selectedEdge` populated while the confirmation
      // modal is still mounted — getModalBodyText() destructures it
      // during render and would crash the LineageProvider tree if
      // `selectedEdge` were cleared before the modal unmounts.
      setShowDeleteModal(false);
      setSelectedEdge(undefined);
    } catch (err) {
      showErrorToast(err as AxiosError);
    } finally {
      setDeletionState((pre) => ({
        ...pre,
        status: 'initial',
        loading: false,
      }));
    }
  }, [removeColumnEdge, removeEdgeHandler, selectedEdge]);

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
        if (!tracedColumns.has(params.sourceHandle as string)) {
          addTracedColumns(params.sourceHandle as string);
        }

        if (!tracedColumns.has(params.targetHandle as string)) {
          addTracedColumns(params.targetHandle as string);
        }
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

        let updatedColumns: ColumnLineage[] = [];

        if (columnConnection && currentEdge) {
          updatedColumns = getUpdatedColumnsFromEdge(params, currentEdge);

          const lineageDetails: LineageDetails = {
            pipeline: currentEdge.pipeline
              ? getEntityReferenceFromEntity(
                  currentEdge.pipeline,
                  currentEdge.pipelineEntityType ?? EntityType.PIPELINE
                )
              : undefined,
            columnsLineage: [],
            description: currentEdge?.description ?? '',
            sqlQuery: currentEdge?.sqlQuery,
          };
          lineageDetails.columnsLineage = updatedColumns;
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

            setNodes((prev) =>
              prev.map((node) =>
                updateNodeType(node, sourceNode?.id, targetNode?.id)
              )
            );

            const { edges: createdEdges, columnsHavingLineage } =
              createEdgesAndEdgeMaps(
                allNodes,
                allEdges,
                entityFqn,
                isColumnLevelLineage
              );
            setEdges(createdEdges);
            setColumnsHavingLineage(columnsHavingLineage);

            setNewAddedNode({} as Node);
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
      entityLineage,
      updateLineageData,
      setNodes,
      entityFqn,
      isColumnLevelLineage,
      setEdges,
      tracedColumns,
    ]
  );

  const onAddPipelineClick = useCallback(() => {
    setShowAddEdgeModal(true);
  }, []);

  const handleModalCancel = useCallback(() => {
    setShowAddEdgeModal(false);
    setSelectedEdge(undefined);
  }, []);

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

      let edgeIndex = -1;
      if (existingEdge) {
        edgeIndex = (entityLineage.edges ?? []).indexOf(existingEdge);

        if (pipelineData) {
          existingEdge.pipeline = pipelineData;
          existingEdge.pipelineEntityType = pipelineData.type as
            | EntityType.PIPELINE
            | EntityType.STORED_PROCEDURE;
        }
      }

      const { newEdge } = getNewLineageConnectionDetails(
        selectedEdge,
        pipelineData
      );

      try {
        await addLineageHandler(newEdge);

        setStatus('success');
        setLoading(false);

        setEntityLineage((pre) => {
          if (!selectedEdge.data || !pre) {
            return pre;
          }

          const newEdges = [...(pre.edges ?? [])];

          if (newEdges[edgeIndex]) {
            newEdges[edgeIndex] = existingEdge as EdgeDetails;
          }

          return {
            ...pre,
            edges: newEdges,
          };
        });

        if (selectedEdge?.id) {
          updateEdge(selectedEdge.id, (edge) => ({
            ...edge,
            animated: !isEmpty(pipelineData),
            data: {
              ...edge.data,
              edge: {
                ...edge.data?.edge,
                pipeline: pipelineData,
                pipelineEntityType: pipelineData?.type as
                  | EntityType.PIPELINE
                  | EntityType.STORED_PROCEDURE
                  | undefined,
              },
            },
          }));
        }
      } catch {
        setLoading(false);
      } finally {
        setStatus('initial');
        handleModalCancel();
      }
    },
    [selectedEdge, entityLineage]
  );

  const onEdgeDetailsUpdate = useCallback(
    async (updatedEdgeDetails: AddLineage) => {
      const { description, sqlQuery } =
        updatedEdgeDetails.edge.lineageDetails ?? {};

      try {
        await updateLineageEdge(updatedEdgeDetails);
        const updatedEdges = (entityLineage.edges ?? []).map((edge) => {
          if (
            edge.fromEntity.id === updatedEdgeDetails.edge.fromEntity.id &&
            edge.toEntity.id === updatedEdgeDetails.edge.toEntity.id
          ) {
            return {
              ...edge,
              description,
              sqlQuery,
            };
          }

          return edge;
        });
        setEntityLineage((prev) => {
          return {
            ...prev,
            edges: updatedEdges,
          };
        });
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
        if (selectedEdge?.id) {
          updateEdge(selectedEdge.id, (edge) => ({
            ...edge,
            data: {
              ...edge.data,
              edge: {
                ...edge.data?.edge,
                columns: updatedEdgeDetails.edge.lineageDetails?.columnsLineage,
                description,
                sqlQuery,
              },
            },
          }));
        }
      } catch (err) {
        showErrorToast(err as AxiosError);
      }
    },
    [edges, entityLineage, selectedEdge]
  );

  const onColumnEdgeRemove = useCallback(() => {
    setShowDeleteModal(true);
  }, []);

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

      // remove the nodes and edges from the lineageData
      const visibleNodes: Record<string, NodeData> = {};
      for (const node of updatedNodes) {
        visibleNodes[node.fullyQualifiedName ?? ''] = {
          entity: node,
          paging: node.paging ?? {
            entityDownstreamCount: 0,
            entityUpstreamCount: 0,
          },
        };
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
    [nodes, edges, entityLineage]
  );

  useEffect(() => {
    redraw();
  }, [isColumnLevelLineage]);

  const onPlatformViewUpdate = useCallback(() => {
    if (lineageMode === 'impact_analysis') {
      return;
    }

    if (entity && entityFqn && entityType) {
      if (platformView === LineagePlatformView.Service && entity?.service) {
        fetchLineageData(
          entity?.service.fullyQualifiedName ?? '',
          entity?.service.type,
          lineageConfig
        );
      } else if (
        platformView === LineagePlatformView.Domain &&
        !isEmpty(entity?.domains)
      ) {
        fetchLineageData(
          entity?.domains?.[0]?.fullyQualifiedName ?? '',
          entity?.domains?.[0]?.type ?? '',
          lineageConfig
        );
      } else if (
        platformView === LineagePlatformView.DataProduct &&
        ((entity as Table)?.dataProducts ?? [])?.length > 0
      ) {
        fetchLineageData(
          (entity as Table)?.dataProducts?.[0]?.fullyQualifiedName ?? '',
          (entity as Table)?.dataProducts?.[0]?.type ?? '',
          lineageConfig
        );
      } else if (platformView === LineagePlatformView.None) {
        const fetchKey = getLineageFetchKey(
          entityFqn,
          entityType,
          lineageConfig,
          queryFilter,
          timeFilter
        );
        if (lastFetchedLineageKeyRef.current !== fetchKey) {
          fetchLineageData(entityFqn, entityType, lineageConfig);
        }
      } else if (isPlatformLineage) {
        fetchPlatformLineage(
          getEntityTypeFromPlatformView(platformView),
          lineageConfig
        );
      }
    } else if (isPlatformLineage) {
      fetchPlatformLineage(
        getEntityTypeFromPlatformView(platformView),
        lineageConfig
      );
    }
  }, [
    entity,
    entityType,
    entityFqn,
    lineageConfig,
    platformView,
    queryFilter,
    isPlatformLineage,
    lineageMode,
    timeFilter.startTime,
    timeFilter.endTime,
  ]);

  useEffect(() => {
    if (defaultLineageConfig) {
      setLineageConfig({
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
  }, [defaultLineageConfig]);

  useEffect(() => {
    if (!isEditMode && updatedEntityLineage !== null) {
      // On exit of edit mode, use updatedEntityLineage and update data.
      const { downstreamEdges, upstreamEdges } =
        getUpstreamDownstreamNodesEdges(
          updatedEntityLineage.edges ?? [],
          updatedEntityLineage.nodes ?? [],
          entityFqn
        );

      const updatedNodes =
        updatedEntityLineage.nodes?.filter(
          (n) =>
            !isUndefined(
              downstreamEdges?.find((d) => d.toEntity.id === n.id)
            ) ||
            !isUndefined(upstreamEdges?.find((u) => u.fromEntity.id === n.id))
        ) ?? [];

      setEntityLineage({
        ...updatedEntityLineage,
        nodes: updatedNodes,
      });
    }
  }, [isEditMode, updatedEntityLineage, entityFqn]);

  useEffect(() => {
    if (isEditMode) {
      setUpdatedEntityLineage(null);
      if (deletePressed || backspacePressed) {
        if (activeNode) {
          removeNodeHandler(activeNode);
        } else if (selectedEdge) {
          removeEdgeHandler(selectedEdge, true);
        }
      }
    }
  }, [isEditMode, deletePressed, backspacePressed, activeNode, selectedEdge]);

  useEffect(() => {
    if (reactFlowInstance?.viewportInitialized) {
      redraw();
    }
  }, [reactFlowInstance?.viewportInitialized]);

  useEffect(() => {
    onPlatformViewUpdate();
  }, [
    platformView,
    lineageConfig,
    queryFilter,
    entityType,
    isLineageSettingsLoaded,
    lineageMode,
    timeFilter.startTime,
    timeFilter.endTime,
  ]);

  const activityFeedContextValues: LineageContextType = useMemo(() => {
    return {
      nodes,
      edges,
      reactFlowInstance,
      entityLineage,
      status,
      init,
      entityFqn,
      exportLineageData,
      updateEntityFqn,
      onInitReactFlow,
      onPaneClick,
      onConnect,
      onNodeDrop,
      onNodeCollapse,
      onColumnMouseEnter,
      onNodesChange,
      onEdgesChange,
      updateEntityData,
      loadChildNodesHandler,
      fetchLineageData,
      removeNodeHandler,
      onNodeClick,
      onEdgeClick,
      onColumnEdgeRemove,
      selectedQuickFilters,
      setSelectedQuickFilters,
      onAddPipelineClick,
      onExportClick,
      dataQualityLineage,
      redraw,
      queryFilter,
      dqHighlightedEdges,
      timeFilter,
      setTimeFilter,
      entityType,
      revealNode,
    };
  }, [
    dataQualityLineage,
    nodes,
    edges,
    entityLineage,
    reactFlowInstance,
    status,
    init,
    entityFqn,
    exportLineageData,
    updateEntityFqn,
    onInitReactFlow,
    onPaneClick,
    onConnect,
    onNodeDrop,
    onNodeCollapse,
    onColumnMouseEnter,
    selectedQuickFilters,
    setSelectedQuickFilters,
    onNodesChange,
    onEdgesChange,
    updateEntityData,
    loadChildNodesHandler,
    fetchLineageData,
    removeNodeHandler,
    onNodeClick,
    onEdgeClick,
    onColumnEdgeRemove,
    onAddPipelineClick,
    onExportClick,
    redraw,
    onPlatformViewChange,
    dqHighlightedEdges,
    timeFilter,
    setTimeFilter,
    entityType,
    revealNode,
  ]);

  useEffect(() => {
    if (isTourOpen || isTourPage) {
      setInit(true);
      setLoading(false);
      const mock = tourMockDatasetData as
        | { entityLineage: unknown }
        | undefined;
      if (mock?.entityLineage) {
        setEntityLineage(mock.entityLineage as EntityLineageResponse);
      }
    }
  }, [isTourOpen, isTourPage, tourMockDatasetData]);

  useEffect(() => {
    if (lineageLayer) {
      updateActiveLayer(lineageLayer);
    }
  }, [lineageLayer]);

  useEffect(() => {
    if (isDQEnabled) {
      fetchDataQualityLineage(entityFqn, lineageConfig);
    }
  }, [isDQEnabled, entityFqn, lineageConfig]);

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

  const breadcrumbs = useMemo(() => {
    const platformBreadcrumbs = platformView
      ? [
          {
            name: '',
            icon: <Home02 size={12} />,
            url: '/',
            activeTitle: true,
          },
          {
            name: t('label.lineage'),
            url: '',
          },
        ]
      : [];

    return entity
      ? [
          ...getEntityBreadcrumbs(entity, entityType, isFullScreen),
          {
            name: t('label.lineage'),
            url: '',
            activeTitle: true,
          },
        ]
      : platformBreadcrumbs;
  }, [entity, isFullScreen, entityType]);

  // flush store values
  useEffect(() => {
    return reset;
  }, []);

  return (
    <LineageContext.Provider value={activityFeedContextValues}>
      <div
        className={classNames('lineage-root', {
          'full-screen-lineage': isFullScreen,
          'sidebar-collapsed': isFullScreen && preferences?.isSidebarCollapsed,
          'sidebar-expanded': isFullScreen && !preferences?.isSidebarCollapsed,
        })}>
        {isFullScreen && breadcrumbs.length > 0 && (
          <TitleBreadcrumb
            useCustomArrow
            className="p-b-sm"
            titleLinks={breadcrumbs}
          />
        )}
        {children}
        <EntityLineageSidebar newAddedNode={newAddedNode} show={isEditMode} />

        {!isEditMode && (selectedEdge || selectedNode) && (
          <SlideoutMenu
            isDismissable
            className="tw:z-999"
            data-testid="lineage-entity-panel"
            dialogClassName="tw:gap-0 tw:items-stretch tw:min-h-0 tw:overflow-hidden tw:p-0 lineage-entity-panel"
            isOpen={isDrawerOpen}
            width={576}
            onOpenChange={(open) => {
              if (!open) {
                onCloseDrawer();
              }
            }}>
            {selectedNode && (
              <EntitySummaryPanel
                isSideDrawer
                downstreamDepth={lineageConfig.downstreamDepth}
                entityDetails={{ details: selectedNode }}
                handleClosePanel={onCloseDrawer}
                nodesPerLayer={lineageConfig.nodesPerLayer}
                panelPath="lineage"
                pipelineViewMode={lineageConfig.pipelineViewMode}
                upstreamDepth={lineageConfig.upstreamDepth}
                onEntityUpdate={handleEntityUpdate}
              />
            )}
            {selectedEdge && (
              <EdgeInfoDrawer
                hasEditAccess
                visible
                edge={selectedEdge}
                nodes={nodes}
                onClose={onCloseDrawer}
                onEdgeDetailsUpdate={onEdgeDetailsUpdate}
              />
            )}
          </SlideoutMenu>
        )}

        {showDeleteModal && selectedEdge && (
          <ModalOverlay
            isDismissable={!deletionState.loading}
            isOpen={showDeleteModal}
            style={{ zIndex: 999 }}
            onOpenChange={(open) => {
              if (!open && !deletionState.loading) {
                setShowDeleteModal(false);
              }
            }}>
            <Modal>
              <Dialog data-testid="delete-edge-confirmation-modal" width={400}>
                <Dialog.Header title={t('message.remove-lineage-edge')} />
                <Dialog.Content>
                  {getModalBodyText(selectedEdge)}
                </Dialog.Content>
                <Dialog.Footer>
                  <Button
                    color="tertiary"
                    data-testid="cancel-button"
                    onPress={() => setShowDeleteModal(false)}>
                    {t('label.cancel')}
                  </Button>
                  <Button
                    color="primary"
                    data-testid="confirm-button"
                    isDisabled={deletionState.loading}
                    isLoading={deletionState.loading}
                    onPress={onRemove}>
                    {t('label.confirm')}
                  </Button>
                </Dialog.Footer>
              </Dialog>
            </Modal>
          </ModalOverlay>
        )}
        {showAddEdgeModal && (
          <AddPipeLineModal
            loading={loading}
            selectedEdge={selectedEdge}
            showAddEdgeModal={showAddEdgeModal}
            onModalCancel={handleModalCancel}
            onRemoveEdgeClick={() => {
              setShowDeleteModal(true);
              setShowAddEdgeModal(false);
            }}
            onSave={onAddPipelineModalSave}
          />
        )}
      </div>
    </LineageContext.Provider>
  );
};

export const useLineageProvider = () => useContext(LineageContext);

export default LineageProvider;
