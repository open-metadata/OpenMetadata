/*
 *  Copyright 2022 Collate.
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

import { ButtonUtility } from '@openmetadata/ui-core-components';
import { XClose } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { compare, Operation as FastJsonPatchOperation } from 'fast-json-patch';
import { get, isEmpty, isUndefined } from 'lodash';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { EntityTabs, EntityType } from '../../../enums/entity.enum';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import { EntityReference, Type } from '../../../generated/entity/type';
import { PipelineViewMode } from '../../../generated/settings/settings';
import { TagLabel } from '../../../generated/tests/testCase';
import { Include } from '../../../generated/type/include';
import { useEntityPermissions } from '../../../hooks/useEntityPermissions/useEntityPermissions';
import { LineageData } from '../../../interface/lineage.interface';
import { EntityData } from '../../../pages/TasksPage/TasksPage.interface';
import {
  getApiCollectionByFQN,
  patchApiCollection,
} from '../../../rest/apiCollectionsAPI';
import {
  getApiEndPointByFQN,
  patchApiEndPoint,
} from '../../../rest/apiEndpointsAPI';
import { getChartByFqn, patchChartDetails } from '../../../rest/chartsAPI';
import {
  getDashboardByFqn,
  patchDashboardDetails,
} from '../../../rest/dashboardAPI';
import {
  getDatabaseDetailsByFQN,
  getDatabaseSchemaDetailsByFQN,
  patchDatabaseDetails,
  patchDatabaseSchemaDetails,
} from '../../../rest/databaseAPI';
import {
  getDataModelByFqn,
  patchDataModelDetails,
} from '../../../rest/dataModelsAPI';
import {
  getDataProductByName,
  patchDataProduct,
} from '../../../rest/dataProductAPI';
import { getDomainByName, patchDomains } from '../../../rest/domainAPI';
import {
  getDriveAssetByFqn,
  patchDriveAssetDetails,
} from '../../../rest/driveAPI';
import {
  getGlossaryTermByFQN,
  patchGlossaryTerm,
} from '../../../rest/glossaryAPI';
import { getLineageDataByFQN } from '../../../rest/lineageAPI';
import { getTypeByFQN } from '../../../rest/metadataTypeAPI';
import { getMetricByFqn, patchMetric } from '../../../rest/metricsAPI';
import { getMlModelByFQN, patchMlModelDetails } from '../../../rest/mlModelAPI';
import {
  getPipelineByFqn,
  patchPipelineDetails,
} from '../../../rest/pipelineAPI';
import {
  getSearchIndexDetailsByFQN,
  patchSearchIndexDetails,
} from '../../../rest/SearchIndexAPI';
import {
  getContainerByFQN,
  patchContainerDetails,
} from '../../../rest/storageAPI';

import {
  getStoredProceduresByFqn,
  patchStoredProceduresDetails,
} from '../../../rest/storedProceduresAPI';
import {
  getColumnByFQN,
  getTableDetailsByFQN,
  patchTableDetails,
  updateTableColumn,
} from '../../../rest/tableAPI';
import { getTopicByFqn, patchTopicDetails } from '../../../rest/topicsAPI';
import { getEntityLinkFromType } from '../../../utils/EntityLinkUtils';
import { DRAWER_NAVIGATION_OPTIONS } from '../../../utils/EntityPureUtils';
import { compareGuardingTags } from '../../../utils/EntityUpdateUtils';
import entityUtilClassBase from '../../../utils/EntityUtilClassBase';
import { getEntityDetailsPath } from '../../../utils/RouterUtils';
import searchClassBase from '../../../utils/SearchClassBase';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import PermissionPlaceholder from '../../common/EmptyPlaceholder/PermissionPlaceholder';
import EntityDetailsSection from '../../common/EntityDetailsSection/EntityDetailsSection';
import { EntityTitleSection } from '../../common/EntityTitleSection/EntityTitleSection';
import Loader from '../../common/Loader/Loader';
import { DataAssetSummaryPanelV1 } from '../../DataAssetSummaryPanelV1/DataAssetSummaryPanelV1';
import EntityRightPanelVerticalNav from '../../Entity/EntityRightPanel/EntityRightPanelVerticalNav';
import { EntityRightPanelTab } from '../../Entity/EntityRightPanel/EntityRightPanelVerticalNav.interface';
import { SearchedDataProps } from '../../SearchedData/SearchedData.interface';
import { EntityDetailsObjectInterface } from '../ExplorePage.interface';
import CustomPropertiesSection from './CustomPropertiesSection/CustomPropertiesSection';
import DataQualityTab from './DataQualityTab/DataQualityTab';
import './entity-summary-panel.less';
import {
  TRANSPARENT_PANEL_PATHS,
  USER_ASSETS_PANEL_PATH,
} from './EntitySummaryPanel.constants';
import {
  EntitySummaryPanelProps,
  SearchSourceDetails,
} from './EntitySummaryPanel.interface';
import LineageTabContent from './LineageTab/LineageTabContent';

// Picks how to populate the panel for `entityType`: a dedicated fetch-by-fqn
// call when one is registered, the column API for tableColumn (the search hit
// goes stale after an edit), a fields-scoped fetch for knowledge pages, or
// the generic `owners,domains,tags,extension` fetch otherwise.
const resolveEntityFetch = (
  entityType: EntityType,
  fqn: string,
  entityFetchMap: Record<string, (fqn: string) => Promise<object>>
): Promise<object> | null => {
  const fetchFn = entityFetchMap[entityType];
  if (fetchFn) {
    return fetchFn(fqn);
  }
  if (entityType === EntityType.TABLE_COLUMN) {
    return getColumnByFQN(fqn, {
      entityType: EntityType.TABLE,
      fields: 'tags,extension',
      include: Include.All,
    });
  }
  if (entityType === EntityType.KNOWLEDGE_PAGE) {
    return entityUtilClassBase.getEntityByFqn(
      entityType,
      fqn,
      'owners,domains,tags'
    );
  }

  return entityUtilClassBase.getEntityByFqn(
    entityType,
    fqn,
    'owners,domains,tags,extension'
  );
};

interface FetchedEntityData {
  description?: string;
  displayName?: string;
  service?: EntityReference;
  owners?: EntityReference[];
  domains?: EntityReference[];
  tags?: TagLabel[];
  dataProducts?: EntityReference[];
}

// Merges the dedicated-endpoint response with the essential fields already
// present on the search hit (`entityDetails.details`) — the API response is
// canonical where it overlaps, the search hit fills in what the API omits.
const mergeEntityData = (
  data: FetchedEntityData,
  details: EntityDetailsObjectInterface['details']
): EntityData => {
  const searchDetails: SearchSourceDetails = details;

  return {
    ...data,
    entityType: details.entityType,
    fullyQualifiedName: details.fullyQualifiedName,
    id: details.id ?? '',
    description: data.description ?? details.description,
    displayName: data.displayName,
    name: details.name,
    deleted: details.deleted,
    serviceType: searchDetails.serviceType,
    service: data.service ?? details.service,
    owners: data.owners ?? [],
    domains: data.domains ?? [],
    tags: data.tags ?? [],
    dataProducts: data.dataProducts ?? searchDetails.dataProducts,
    tier: searchDetails.tier,
    columnNames: searchDetails.columnNames,
    database: searchDetails.database,
    databaseSchema: searchDetails.databaseSchema,
    tableType: searchDetails.tableType,
  } as EntityData;
};

const ONTOLOGY_EXPLORER = 'ontology-explorer';
const GLOSSARY_TERM_ASSETS_TAB = 'glossary-term-assets-tab';
const DETAILS_ENTITY_TYPE_KEY = 'details.entityType';
const getSummaryLineageConfig = ({
  upstreamDepth = 1,
  downstreamDepth = 1,
  nodesPerLayer = 50,
  pipelineViewMode = PipelineViewMode.Node,
}: Pick<
  EntitySummaryPanelProps,
  'upstreamDepth' | 'downstreamDepth' | 'nodesPerLayer' | 'pipelineViewMode'
>) => ({ upstreamDepth, downstreamDepth, nodesPerLayer, pipelineViewMode });

export default function EntitySummaryPanel({
  entityDetails,
  handleClosePanel,
  highlights,
  isSideDrawer = false,
  panelPath,
  upstreamDepth,
  downstreamDepth,
  pipelineViewMode,
  nodesPerLayer,
  onEntityUpdate,
  afterEntityUpdate,
  ontologyExplorerRelationsSlot,
  sideDrawerOverviewOnly = false,
  containerClassName,
}: Readonly<EntitySummaryPanelProps>) {
  // Fallback when tests mock EntityUtils and omit DRAWER_NAVIGATION_OPTIONS
  const NAV_OPTIONS = DRAWER_NAVIGATION_OPTIONS || {
    explore: 'Explore',
    lineage: 'Lineage',
  };
  const { tab } = useRequiredParams<{ tab: string }>();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [activeTab, setActiveTab] = useState<EntityRightPanelTab>(
    EntityRightPanelTab.OVERVIEW
  );
  const [entityData, setEntityData] = useState<EntityData | null>(null);
  const [entityTypeDetail, setEntityTypeDetail] = useState<Type | undefined>();
  const [isEntityDataLoading, setIsEntityDataLoading] = useState(false);
  const [isEntityTypeLoading, setIsEntityTypeLoading] = useState(false);
  const [lineageData, setLineageData] = useState<LineageData | null>(null);
  const [isLineageLoading, setIsLineageLoading] = useState<boolean>(false);
  const [lineageFilter, setLineageFilter] = useState<'upstream' | 'downstream'>(
    'downstream'
  );

  const id = entityDetails?.details?.id ?? '';
  const fqn = entityDetails?.details?.fullyQualifiedName ?? '';

  const ontologyExplorerMinimalTwoTabNav = useMemo(
    () =>
      Boolean(
        panelPath === ONTOLOGY_EXPLORER &&
          isSideDrawer &&
          ontologyExplorerRelationsSlot != null
      ),
    [panelPath, isSideDrawer, ontologyExplorerRelationsSlot]
  );

  const ontologyExplorerAppendRelationsTab = useMemo(
    () =>
      Boolean(
        panelPath === GLOSSARY_TERM_ASSETS_TAB &&
          isSideDrawer &&
          ontologyExplorerRelationsSlot != null
      ),
    [panelPath, isSideDrawer, ontologyExplorerRelationsSlot]
  );

  const ontologyExplorerGraphRelationsTabActive = useMemo(
    () =>
      Boolean(
        isSideDrawer &&
          ontologyExplorerRelationsSlot != null &&
          (panelPath === ONTOLOGY_EXPLORER ||
            panelPath === GLOSSARY_TERM_ASSETS_TAB)
      ),
    [isSideDrawer, ontologyExplorerRelationsSlot, panelPath]
  );

  const entityType = useMemo(
    () => get(entityDetails, DETAILS_ENTITY_TYPE_KEY) as EntityType | undefined,
    [entityDetails]
  );

  // Resource type + identifier for the permission fetch, mirroring the old
  // fetchResourcePermission's exact precedence: prefer looking up by id; a tableColumn
  // entity inherits permissions from its parent table, so both the resource type and the id
  // are substituted for the parent's; and in "ontology panel" mode (nodes there are built
  // with id=FQN, not a UUID — the by-id endpoint returns empty permissions even for admins)
  // fqn is used instead of id. `permissionResourceType` stays undefined when entityType is
  // unresolved — the hook call below is disabled in that case (a hook can't be called
  // conditionally, so `ResourceEntity.TABLE`/`{ id: '' }` are inert placeholders, never
  // actually fetched against).
  // Returns concrete hook arguments plus the `enabled` gate, so the call site below stays
  // free of fallback branches (they would otherwise count against this component's
  // cyclomatic complexity budget). The placeholders are inert: `isPermissionFetchEnabled`
  // is false whenever they are used.
  const {
    permissionResourceType,
    permissionIdentifier,
    isPermissionFetchEnabled,
  } = useMemo(() => {
    if (isUndefined(entityType) || !id) {
      return {
        permissionResourceType: ResourceEntity.TABLE,
        permissionIdentifier: { id: '' },
        isPermissionFetchEnabled: false,
      };
    }

    let type = entityType as unknown as ResourceEntity;
    let idForPermission = id;
    if (type === ResourceEntity.TABLE_COLUMN) {
      type = ResourceEntity.TABLE;
      const tableId = get(entityDetails, 'details.table.id');
      if (tableId) {
        idForPermission = tableId;
      }
    }

    const isOntologyPanel =
      panelPath === ONTOLOGY_EXPLORER || panelPath === GLOSSARY_TERM_ASSETS_TAB;

    return {
      permissionResourceType: type,
      permissionIdentifier:
        isOntologyPanel && fqn ? fqn : { id: idForPermission },
      isPermissionFetchEnabled: true,
    };
  }, [entityType, entityDetails, panelPath, fqn, id]);

  // Single useEntityPermissions call. `enabled: false` when no entity is selected (id empty)
  // or its entityType is unresolved — mirrors the old effect's `if (id) {
  // fetchResourcePermission(id) }` gate plus fetchResourcePermission's own `if
  // (isUndefined(type)) return;` early-out. No error-toast effect: the old catch had none
  // (it silently fell back to DEFAULT_ENTITY_PERMISSION on any error) — the hook's own
  // `data ?? DEFAULT_ENTITY_PERMISSION` fallback already reproduces that, so nothing extra
  // is needed here. No `deleted` option, deliberately: the two canEdit* flags consumed below
  // (canEditDisplayName, canEditCustomFields) were derived pre-refactor by bare
  // getPrioritizedEditPermission calls with no soft-delete gating, so passing `deleted` here
  // would hide edit affordances that previously rendered on deleted entities — a real
  // behavior change. DataAssetsHeader is ungated for the same reason.
  const {
    isLoading: isPermissionLoading,
    hasViewAccess: viewPermission,
    canEditDisplayName,
    canEditCustomFields,
    canViewCustomFields,
    // Deliberate semantic change, not a pure rename: the old expression was the raw dual
    // check `entityPermissions.ViewTests || entityPermissions.ViewAll`, which grants on
    // ViewAll even when ViewTests is explicitly denied. `canViewTests` is prioritized (same
    // precedent as `canViewBasic`'s fix — see PermissionDerivation.ts): an explicit field
    // deny beats a broader grant. Fixes the same class of bug in passing.
    canViewTests,
  } = useEntityPermissions(permissionResourceType, permissionIdentifier, {
    enabled: isPermissionFetchEnabled,
  });

  // Memoize the entity fetch map to avoid recreating it on every render
  const entityFetchMap = useMemo<
    Record<string, (fqn: string) => Promise<object>>
  >(() => {
    const commonFields = 'owners,domains,tags,extension';
    const domainFields = 'owners,tags,extension';

    return {
      [EntityType.TABLE]: (fqn) =>
        getTableDetailsByFQN(fqn, { fields: commonFields }),
      [EntityType.TOPIC]: (fqn) => getTopicByFqn(fqn, { fields: commonFields }),
      [EntityType.DASHBOARD]: (fqn) =>
        getDashboardByFqn(fqn, { fields: commonFields }),
      [EntityType.PIPELINE]: (fqn) =>
        getPipelineByFqn(fqn, { fields: commonFields }),
      [EntityType.MLMODEL]: (fqn) =>
        getMlModelByFQN(fqn, { fields: commonFields }),
      [EntityType.DATABASE]: (fqn) =>
        getDatabaseDetailsByFQN(fqn, { fields: commonFields }),
      [EntityType.DATABASE_SCHEMA]: (fqn) =>
        getDatabaseSchemaDetailsByFQN(fqn, { fields: commonFields }),
      [EntityType.DASHBOARD_DATA_MODEL]: (fqn) =>
        getDataModelByFqn(fqn, { fields: commonFields }),
      [EntityType.SEARCH_INDEX]: (fqn) =>
        getSearchIndexDetailsByFQN(fqn, { fields: commonFields }),
      [EntityType.STORED_PROCEDURE]: (fqn) =>
        getStoredProceduresByFqn(fqn, { fields: commonFields }),
      [EntityType.CONTAINER]: (fqn) =>
        getContainerByFQN(fqn, { fields: commonFields }),
      [EntityType.GLOSSARY_TERM]: (fqn) =>
        getGlossaryTermByFQN(fqn, { fields: commonFields }),
      [EntityType.CHART]: (fqn) => getChartByFqn(fqn, { fields: commonFields }),
      [EntityType.METRIC]: (fqn) =>
        getMetricByFqn(fqn, { fields: commonFields }),
      [EntityType.API_ENDPOINT]: (fqn) =>
        getApiEndPointByFQN(fqn, { fields: commonFields }),
      [EntityType.API_COLLECTION]: (fqn) =>
        getApiCollectionByFQN(fqn, { fields: commonFields }),
      [EntityType.DIRECTORY]: (fqn) =>
        getDriveAssetByFqn(fqn, EntityType.DIRECTORY, commonFields),
      [EntityType.FILE]: (fqn) =>
        getDriveAssetByFqn(fqn, EntityType.FILE, commonFields),
      [EntityType.SPREADSHEET]: (fqn) =>
        getDriveAssetByFqn(fqn, EntityType.SPREADSHEET, commonFields),
      [EntityType.WORKSHEET]: (fqn) =>
        getDriveAssetByFqn(fqn, EntityType.WORKSHEET, commonFields),
      [EntityType.DATA_PRODUCT]: (fqn) =>
        getDataProductByName(fqn, { fields: commonFields }),
      [EntityType.DOMAIN]: (fqn) =>
        getDomainByName(fqn, { fields: domainFields }),
    };
  }, []);

  const entityUpdateMap = useMemo<
    Record<
      string,
      (id: string, data: FastJsonPatchOperation[]) => Promise<object>
    >
  >(() => {
    return {
      [EntityType.TABLE]: (id, data) => patchTableDetails(id, data),
      [EntityType.TOPIC]: (id, data) => patchTopicDetails(id, data),
      [EntityType.DASHBOARD]: (id, data) => patchDashboardDetails(id, data),
      [EntityType.PIPELINE]: (id, data) => patchPipelineDetails(id, data),
      [EntityType.MLMODEL]: (id, data) => patchMlModelDetails(id, data),
      [EntityType.DATABASE]: (id, data) => patchDatabaseDetails(id, data),
      [EntityType.DATABASE_SCHEMA]: (id, data) =>
        patchDatabaseSchemaDetails(id, data),
      [EntityType.DASHBOARD_DATA_MODEL]: (id, data) =>
        patchDataModelDetails(id, data),
      [EntityType.SEARCH_INDEX]: (id, data) =>
        patchSearchIndexDetails(id, data),
      [EntityType.STORED_PROCEDURE]: (id, data) =>
        patchStoredProceduresDetails(id, data),
      [EntityType.CONTAINER]: (id, data) => patchContainerDetails(id, data),
      [EntityType.GLOSSARY_TERM]: (id, data) => patchGlossaryTerm(id, data),
      [EntityType.CHART]: (id, data) => patchChartDetails(id, data),
      [EntityType.METRIC]: (id, data) => patchMetric(id, data),
      [EntityType.API_ENDPOINT]: (id, data) => patchApiEndPoint(id, data),
      [EntityType.API_COLLECTION]: (id, data) => patchApiCollection(id, data),
      [EntityType.DIRECTORY]: (id, data) =>
        patchDriveAssetDetails(id, data, EntityType.DIRECTORY),
      [EntityType.FILE]: (id, data) =>
        patchDriveAssetDetails(id, data, EntityType.FILE),
      [EntityType.SPREADSHEET]: (id, data) =>
        patchDriveAssetDetails(id, data, EntityType.SPREADSHEET),
      [EntityType.WORKSHEET]: (id, data) =>
        patchDriveAssetDetails(id, data, EntityType.WORKSHEET),
      [EntityType.DATA_PRODUCT]: (id, data) => patchDataProduct(id, data),
      [EntityType.DOMAIN]: (id, data) => patchDomains(id, data),
    };
  }, []);

  const latestFetchFqnRef = useRef<string>();

  const fetchEntityData = useCallback(async () => {
    if (!entityDetails?.details?.fullyQualifiedName || !entityType) {
      return;
    }

    const fqn = entityDetails.details.fullyQualifiedName;
    latestFetchFqnRef.current = fqn;
    // A slower response for a previously selected entity must not overwrite
    // the current one; a later edit would be diffed against the wrong data.
    const isStale = () => latestFetchFqnRef.current !== fqn;

    setIsEntityDataLoading(true);
    try {
      const entityPromise = resolveEntityFetch(entityType, fqn, entityFetchMap);

      if (!entityPromise) {
        setEntityData(entityDetails.details as EntityData);

        return;
      }

      const data = (await entityPromise) as FetchedEntityData;
      if (isStale()) {
        return;
      }

      // The column API returns only the column; the search hit carries its
      // table/schema/service context, so overlay the fresh column onto it.
      setEntityData(
        entityType === EntityType.TABLE_COLUMN
          ? ({ ...entityDetails.details, ...data } as EntityData)
          : mergeEntityData(data, entityDetails.details)
      );
    } catch (error) {
      if (!isStale()) {
        showErrorToast(error as AxiosError);
      }
    } finally {
      if (!isStale()) {
        setIsEntityDataLoading(false);
      }
    }
  }, [entityDetails?.details?.fullyQualifiedName, entityType, entityFetchMap]);

  const fetchEntityTypeDetail = useCallback(async () => {
    if (!entityType || entityType === EntityType.KNOWLEDGE_PAGE) {
      return;
    }

    setIsEntityTypeLoading(true);
    try {
      const typeDetail = await getTypeByFQN(entityType);
      setEntityTypeDetail(typeDetail);
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsEntityTypeLoading(false);
    }
  }, [entityType]);

  const fetchLineageData = useCallback(async () => {
    const currentFqn = entityDetails?.details?.fullyQualifiedName;

    if (!currentFqn || !entityType) {
      setIsLineageLoading(false);
      setLineageData(null);

      return;
    }

    try {
      setIsLineageLoading(true);

      const response = await getLineageDataByFQN({
        fqn: currentFqn,
        entityType,
        config: getSummaryLineageConfig({
          upstreamDepth,
          downstreamDepth,
          nodesPerLayer,
          pipelineViewMode,
        }),
      });

      if (entityDetails?.details?.fullyQualifiedName !== currentFqn) {
        return;
      }

      setLineageData(response);
    } catch (error) {
      if (entityDetails?.details?.fullyQualifiedName === currentFqn) {
        showErrorToast(error as AxiosError);
        setLineageData(null);
      }
    } finally {
      if (entityDetails?.details?.fullyQualifiedName === currentFqn) {
        setIsLineageLoading(false);
      }
    }
  }, [
    entityDetails?.details?.fullyQualifiedName,
    entityType,
    upstreamDepth,
    downstreamDepth,
    nodesPerLayer,
    pipelineViewMode,
  ]);

  const updateEntityData = useCallback(
    (updatedData: Partial<EntityData>) => {
      // Keep the panel's own entityData in sync regardless of onEntityUpdate
      // being wired up (e.g. the Lineage drawer). Otherwise entityData stays
      // frozen at its initial fetch, so the panel shows stale values after an
      // edit, and subsequent tag/tier patches get diffed against an
      // out-of-date "before" array, producing invalid JSON Patches.
      const newData = {
        ...(entityData ?? entityDetails.details),
        ...updatedData,
      } as EntityData;
      setEntityData(newData);

      if (onEntityUpdate) {
        onEntityUpdate(updatedData);
      } else {
        afterEntityUpdate?.(newData);
      }
    },
    [entityData, entityDetails.details, onEntityUpdate, afterEntityUpdate]
  );

  const handleEntityUpdate = useCallback(
    <T,>(
      result: Partial<EntityData>,
      entityLabel: string,
      returnValue?: T,
      notifyPartial?: Partial<EntityData>
    ): T | undefined => {
      const newData = {
        ...(entityData || entityDetails.details),
        ...result,
      } as EntityData;
      setEntityData(newData);
      // Keep the panel's own entityData in sync regardless of onEntityUpdate
      // being wired up (e.g. the Lineage drawer), and notify the parent host
      // with the focused, id-free partial (the server-canonical value) so the
      // Lineage graph node — matched by its scene id, not its entity id —
      // updates correctly. See updateEntityData for the same contract.
      if (onEntityUpdate) {
        onEntityUpdate(notifyPartial ?? result);
      } else {
        afterEntityUpdate?.(newData);
      }

      showSuccessToast(
        t('server.update-entity-success', {
          entity: t(entityLabel),
        })
      );

      return returnValue;
    },
    [entityData, entityDetails.details, onEntityUpdate, afterEntityUpdate, t]
  );

  const handleOwnerUpdate = useCallback(
    async (owners: EntityReference[]) => {
      const baseData = entityData ?? entityDetails.details;
      const jsonPatch = compare(baseData, { ...baseData, owners });

      if (isEmpty(jsonPatch) || isUndefined(entityType)) {
        return;
      }

      try {
        let res: Partial<EntityData> = {};
        const apiFunc =
          entityUpdateMap[entityType] ??
          entityUtilClassBase.getEntityPatchAPI(entityType);
        if (apiFunc && id) {
          res = await apiFunc(id, jsonPatch);

          handleEntityUpdate(res, 'label.owner-plural', undefined, {
            owners: res.owners ?? owners,
          });
        }
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [
      entityData,
      entityDetails.details,
      entityType,
      id,
      entityUpdateMap,
      handleEntityUpdate,
    ]
  );

  const handleDomainUpdate = useCallback(
    (domains: EntityReference[]) => {
      updateEntityData({ domains });
    },
    [updateEntityData]
  );

  const handleTagsUpdate = useCallback(
    async (updatedTags: TagLabel[]) => {
      const baseData = entityData ?? entityDetails.details;
      const jsonPatch = compareGuardingTags(baseData, {
        ...baseData,
        tags: updatedTags,
      });

      if (isEmpty(jsonPatch) || isUndefined(entityType)) {
        return updatedTags;
      }

      try {
        let res: Partial<EntityData> = {};
        if (entityType === EntityType.TABLE_COLUMN) {
          res = await updateTableColumn(fqn, {
            tags: updatedTags,
          });

          return handleEntityUpdate(res, 'label.tag-plural', res.tags, {
            tags: res.tags ?? updatedTags,
          });
        } else {
          const apiFunc =
            entityUpdateMap[entityType] ??
            entityUtilClassBase.getEntityPatchAPI(entityType);
          if (apiFunc && id) {
            res = await apiFunc(id, jsonPatch);

            return handleEntityUpdate(res, 'label.tag-plural', res.tags, {
              tags: res.tags ?? updatedTags,
            });
          }

          return updatedTags;
        }
      } catch (error) {
        showErrorToast(error as AxiosError);

        throw error;
      }
    },
    [
      entityData,
      entityDetails.details,
      entityType,
      id,
      entityUpdateMap,
      handleEntityUpdate,
      t,
      fqn,
    ]
  );

  const handleTierUpdate = useCallback(
    (updatedTier?: TagLabel) => {
      const currentTags = entityData?.tags ?? [];
      const tagsWithoutTier = currentTags.filter(
        (tag: TagLabel) => !tag.tagFQN?.startsWith('Tier.')
      );
      const newTags = updatedTier
        ? [...tagsWithoutTier, updatedTier]
        : tagsWithoutTier;
      updateEntityData({ tags: newTags });
    },
    [entityData, updateEntityData]
  );

  const handleDataProductsUpdate = useCallback(
    (updatedDataProducts: EntityReference[]) => {
      updateEntityData({ dataProducts: updatedDataProducts });
    },
    [updateEntityData]
  );

  const handleGlossaryTermsUpdate = useCallback(
    async (updatedTags: TagLabel[]) => {
      const baseData = entityData ?? entityDetails.details;
      const jsonPatch = compareGuardingTags(baseData, {
        ...baseData,
        tags: updatedTags,
      });

      if (isEmpty(jsonPatch) || isUndefined(entityType)) {
        return updatedTags;
      }

      try {
        let res: Partial<EntityData> = {};
        if (entityType === EntityType.TABLE_COLUMN) {
          res = await updateTableColumn(fqn, {
            tags: updatedTags,
          });

          return handleEntityUpdate(
            res,
            'label.glossary-term-plural',
            res.tags,
            { tags: res.tags ?? updatedTags }
          );
        } else {
          const apiFunc =
            entityUpdateMap[entityType] ??
            entityUtilClassBase.getEntityPatchAPI(entityType);
          if (apiFunc && id) {
            res = await apiFunc(id, jsonPatch);

            return handleEntityUpdate(
              res,
              'label.glossary-term-plural',
              res.tags,
              { tags: res.tags ?? updatedTags }
            );
          }

          return updatedTags;
        }
      } catch (error) {
        showErrorToast(error as AxiosError);

        throw error;
      }
    },
    [
      entityData,
      entityDetails.details,
      entityType,
      id,
      entityUpdateMap,
      handleEntityUpdate,
      t,
      fqn,
    ]
  );

  const handleDescriptionUpdate = useCallback(
    (updatedDescription: string) => {
      updateEntityData({ description: updatedDescription });
    },
    [updateEntityData]
  );

  const handleDisplayNameUpdate = useCallback(
    (updatedDisplayName: string) => {
      updateEntityData({ displayName: updatedDisplayName });
    },
    [entityData, updateEntityData]
  );

  const handleExtensionUpdate = useCallback(
    async (updatedExtension: Record<string, unknown> | undefined) => {
      try {
        let res: Partial<EntityData> = {};
        // TableColumn entity has a different API endpoint for updating extension field, so handle it separately
        if (entityType === EntityType.TABLE_COLUMN) {
          res = await updateTableColumn(fqn, {
            extension: {
              ...(Object.fromEntries(
                Object.entries(updatedExtension || {}).map(([key, value]) => [
                  key,
                  value ?? null,
                ])
              ) as Record<string, unknown>),
            },
          });
        } else {
          const baseData = entityData ?? entityDetails.details;
          const jsonPatch = compare(baseData, {
            ...baseData,
            extension: updatedExtension,
          });

          if (isEmpty(jsonPatch) || isUndefined(entityType)) {
            return;
          }

          const apiFunc =
            entityUpdateMap[entityType] ??
            entityUtilClassBase.getEntityPatchAPI(entityType);
          if (!apiFunc || !id) {
            return;
          }
          res = await apiFunc(id, jsonPatch);
        }

        handleEntityUpdate(res, 'label.extension', undefined, {
          extension: res.extension ?? updatedExtension,
        });
      } catch (error) {
        showErrorToast(error as AxiosError);

        throw error;
      }
    },
    [
      entityDetails.details,
      entityType,
      id,
      entityUpdateMap,
      handleEntityUpdate,
      entityData,
      fqn,
    ]
  );

  const handleLineageClick = useCallback(() => {
    const fqn = entityDetails?.details?.fullyQualifiedName;
    const type = entityDetails?.details?.entityType as EntityType;

    if (fqn && type) {
      const lineageUrl = getEntityDetailsPath(type, fqn, EntityTabs.LINEAGE);
      navigate(lineageUrl);
    }
  }, [entityDetails, navigate]);

  // Reset activeTab to OVERVIEW when entity changes
  useEffect(() => {
    setActiveTab(EntityRightPanelTab.OVERVIEW);
  }, [entityDetails?.details?.id]);

  // Reset data when entity changes to prevent stale data
  useEffect(() => {
    setEntityData(null);
    setLineageData(null);
    setIsLineageLoading(false);
  }, [entityDetails?.details?.id]);

  useEffect(() => {
    if (
      activeTab === EntityRightPanelTab.RELATIONS &&
      ontologyExplorerGraphRelationsTabActive
    ) {
      return;
    }
    if (activeTab === EntityRightPanelTab.CUSTOM_PROPERTIES) {
      fetchEntityData();
      fetchEntityTypeDetail();
    } else if (activeTab === EntityRightPanelTab.LINEAGE) {
      fetchLineageData();
    } else if (activeTab === EntityRightPanelTab.OVERVIEW) {
      fetchEntityData();
    }
  }, [
    activeTab,
    entityType,
    entityDetails?.details?.fullyQualifiedName,
    fetchEntityData,
    fetchEntityTypeDetail,
    fetchLineageData,
    ontologyExplorerGraphRelationsTabActive,
  ]);

  const summaryComponentV1 = useMemo(() => {
    if (isPermissionLoading) {
      return <Loader />;
    }
    if (!viewPermission) {
      return (
        <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
          <PermissionPlaceholder
            data-testid="permission-error-placeholder"
            permissionValue={t('label.view-entity', {
              entity: t('label.data-asset'),
            })}
          />
        </div>
      );
    }
    const type = (get(entityDetails, DETAILS_ENTITY_TYPE_KEY) ??
      EntityType.TABLE) as EntityType;
    const entity = entityData || entityDetails.details;
    const SummaryPanelComponent =
      searchClassBase.getEntitySummaryPanelComponents()[type] ??
      DataAssetSummaryPanelV1;

    return (
      <SummaryPanelComponent
        componentType={tab === NAV_OPTIONS.lineage ? tab : NAV_OPTIONS.explore}
        dataAsset={
          entity as SearchedDataProps['data'][number]['_source'] & {
            dataProducts: DataProduct[];
          }
        }
        entityType={type}
        highlights={highlights}
        panelPath={panelPath}
        summaryEntityType={searchClassBase.getEntitySummaryPanelType(type)}
        onDataProductsUpdate={handleDataProductsUpdate}
        onDescriptionUpdate={handleDescriptionUpdate}
        onDomainUpdate={handleDomainUpdate}
        onGlossaryTermsUpdate={handleGlossaryTermsUpdate}
        onLineageClick={handleLineageClick}
        onLinkClick={handleClosePanel}
        onOwnerUpdate={handleOwnerUpdate}
        onTagsUpdate={handleTagsUpdate}
        onTierUpdate={handleTierUpdate}
      />
    );
  }, [
    tab,
    entityDetails,
    entityData,
    viewPermission,
    isPermissionLoading,
    handleOwnerUpdate,
    handleDomainUpdate,
    handleTagsUpdate,
    handleTierUpdate,
    handleDataProductsUpdate,
    handleDescriptionUpdate,
    handleGlossaryTermsUpdate,
    handleLineageClick,
  ]);
  const entityLink = useMemo(
    () => searchClassBase.getEntityLink(entityDetails.details),
    [entityDetails, getEntityLinkFromType]
  );

  const handleTabChange = (tab: EntityRightPanelTab) => {
    setActiveTab(tab);
  };

  const renderLineageContent = () => {
    if (isLineageLoading) {
      return (
        <div className="flex-center p-lg">
          <Loader size="default" />
        </div>
      );
    }

    if (lineageData) {
      return (
        <LineageTabContent
          entityFqn={entityDetails?.details?.fullyQualifiedName || ''}
          filter={lineageFilter}
          lineageData={lineageData}
          onFilterChange={setLineageFilter}
        />
      );
    }

    return (
      <div className="text-center text-grey-muted p-lg">
        {t('label.no-data-found')}
      </div>
    );
  };

  // Drawers and personal-space lists sit on their host's surface; the asset
  // lists in personal space draw the panel's cards like their own (primary_alt).
  const containerBgClass = TRANSPARENT_PANEL_PATHS.has(panelPath ?? '')
    ? 'tw:bg-transparent'
    : 'tw:bg-canvas';
  const panelSurfaceClass =
    panelPath === USER_ASSETS_PANEL_PATH
      ? 'tw:bg-primary_alt'
      : 'tw:bg-surface';
  const titleSectionClassName = classNames('title-section', panelSurfaceClass);

  const renderOverviewTab = () => (
    <>
      {!isSideDrawer && (
        <EntityTitleSection
          className={titleSectionClassName}
          entityDetails={entityDetails.details}
          entityDisplayName={entityData?.displayName}
          entityLink={entityLink}
          entityType={entityType}
          hasEditPermission={canEditDisplayName}
          onDisplayNameUpdate={handleDisplayNameUpdate}
        />
      )}

      <div className="overview-tab-content">{summaryComponentV1}</div>
    </>
  );

  const renderSchemaTab = () => (
    <>
      {!isSideDrawer && (
        <EntityTitleSection
          className={titleSectionClassName}
          entityDetails={entityDetails.details}
          entityLink={entityLink}
        />
      )}
      <div className="entity-summary-panel-tab-content">
        {entityType && (
          <EntityDetailsSection
            dataAsset={entityDetails.details}
            entityType={entityType}
            highlights={highlights}
            isLoading={isPermissionLoading}
          />
        )}
      </div>
    </>
  );

  const renderLineageTab = () => (
    <>
      {!isSideDrawer && (
        <EntityTitleSection
          className={titleSectionClassName}
          entityDetails={entityDetails.details}
          entityLink={entityLink}
          entityType={entityType}
          hasEditPermission={canEditDisplayName}
          onDisplayNameUpdate={handleDisplayNameUpdate}
        />
      )}
      <div className="entity-summary-panel-tab-content">
        <div className="p-x-md">{renderLineageContent()}</div>
      </div>
    </>
  );

  const renderDataQualityTab = () => (
    <>
      {!isSideDrawer && (
        <EntityTitleSection
          className={titleSectionClassName}
          entityDetails={entityDetails.details}
          entityLink={entityLink}
        />
      )}
      <DataQualityTab
        entityFQN={entityDetails.details.fullyQualifiedName || ''}
        hasViewTests={canViewTests}
      />
    </>
  );

  const renderCustomPropertiesTab = () => (
    <>
      {!isSideDrawer && (
        <EntityTitleSection
          className={titleSectionClassName}
          entityDetails={entityDetails.details}
          entityLink={entityLink}
        />
      )}
      {entityType && (
        <CustomPropertiesSection
          emptyStateMessage={entityUtilClassBase.getFormattedEntityType(
            entityType
          )}
          entityData={entityData ?? undefined}
          entityTypeDetail={entityTypeDetail}
          hasEditPermissions={canEditCustomFields}
          isEntityDataLoading={isEntityDataLoading || isEntityTypeLoading}
          viewCustomPropertiesPermission={canViewCustomFields}
          onExtensionUpdate={handleExtensionUpdate}
        />
      )}
    </>
  );

  const tabRenderers: Partial<Record<EntityRightPanelTab, () => JSX.Element>> =
    {
      [EntityRightPanelTab.OVERVIEW]: renderOverviewTab,
      [EntityRightPanelTab.SCHEMA]: renderSchemaTab,
      [EntityRightPanelTab.LINEAGE]: renderLineageTab,
      [EntityRightPanelTab.DATA_QUALITY]: renderDataQualityTab,
      [EntityRightPanelTab.CUSTOM_PROPERTIES]: renderCustomPropertiesTab,
    };

  const renderTabContent = () => {
    if (
      activeTab === EntityRightPanelTab.RELATIONS &&
      ontologyExplorerGraphRelationsTabActive
    ) {
      return (
        <div className="entity-summary-panel-tab-content">
          <div className="p-x-md p-md">{ontologyExplorerRelationsSlot}</div>
        </div>
      );
    }

    if (isPermissionLoading) {
      return <Loader />;
    }

    if (!viewPermission) {
      return (
        <>
          {!isSideDrawer && (
            <EntityTitleSection
              className={titleSectionClassName}
              entityDetails={entityDetails.details}
              entityDisplayName={entityData?.displayName}
              entityLink={entityLink}
              entityType={entityType}
              hasEditPermission={canEditDisplayName}
              onDisplayNameUpdate={handleDisplayNameUpdate}
            />
          )}
          <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
            <PermissionPlaceholder
              data-testid="permission-error-placeholder"
              permissionValue={t('label.view-entity', {
                entity: t('label.data-asset'),
              })}
            />
          </div>
        </>
      );
    }

    return tabRenderers[activeTab]?.() ?? null;
  };

  return (
    <div
      className={classNames(
        'entity-summary-panel-container',
        containerBgClass,
        {
          explore: panelPath === 'explore',
          lineage: panelPath === 'lineage',
          [GLOSSARY_TERM_ASSETS_TAB]: panelPath === GLOSSARY_TERM_ASSETS_TAB,
          [ONTOLOGY_EXPLORER]: panelPath === ONTOLOGY_EXPLORER,
        }
      )}
      data-testid="entity-summary-panel-container">
      {isSideDrawer && (
        <div className="d-flex items-center justify-between">
          <EntityTitleSection
            className="tw:bg-transparent!"
            entityDetails={entityDetails.details}
            entityDisplayName={entityData?.displayName}
            entityLink={entityLink}
            entityType={entityType}
            hasEditPermission={canEditDisplayName}
            plain={panelPath === 'lineage'}
            testId="entity-header-title"
            tooltipPlacement="bottom left"
            onDisplayNameUpdate={handleDisplayNameUpdate}
          />
          <ButtonUtility
            aria-label={t('label.close')}
            className="tw:mr-2"
            data-testid="drawer-close-icon"
            icon={XClose}
            size="lg"
            onClick={handleClosePanel}
          />
        </div>
      )}
      <div className="d-flex gap-2 w-full h-full">
        <div
          className={classNames(
            'summary-panel-container',
            panelSurfaceClass,
            containerClassName,
            {
              'drawer-summary-panel-container': isSideDrawer,
            }
          )}>
          <div
            className={classNames('tw:relative tw:flex tw:w-full', {
              'tw:max-h-[calc(100vh-70px)]': isSideDrawer,
            })}>
            <div
              className={classNames(
                'content-area tw:relative tw:block tw:border tw:border-utility-gray-blue-100 tw:dark:border-subtle',
                panelSurfaceClass,
                { 'drawer-content-area': isSideDrawer }
              )}>
              <div className="tw:relative">{renderTabContent()}</div>
            </div>
          </div>
        </div>
        {entityType && !sideDrawerOverviewOnly && (
          <EntityRightPanelVerticalNav
            activeTab={activeTab}
            appendOntologyRelationsTab={ontologyExplorerAppendRelationsTab}
            entityType={entityType}
            isSideDrawer={isSideDrawer}
            ontologyExplorerNav={ontologyExplorerMinimalTwoTabNav}
            verticalNavConatinerclassName={panelSurfaceClass}
            onTabChange={handleTabChange}
          />
        )}
      </div>
    </div>
  );
}
