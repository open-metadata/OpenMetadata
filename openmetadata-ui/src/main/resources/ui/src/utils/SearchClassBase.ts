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
import { BreadcrumbItemType } from '@openmetadata/ui-core-components';
import { mapValues } from 'lodash';
import type { ComponentType } from 'react';
import type { DataAssetSummaryPanelProps } from '../components/DataAssetSummaryPanelV1/DataAssetSummaryPanelV1.interface';
import { ExploreTreeNode } from '../components/Explore/ExploreTree/ExploreTree.interface';
import { SourceType } from '../components/SearchedData/SearchedData.interface';
import {
  API_ENDPOINT_DROPDOWN_ITEMS,
  COLUMN_DROPDOWN_ITEMS,
  COMMON_DROPDOWN_ITEMS,
  CONTAINER_DROPDOWN_ITEMS,
  DASHBOARD_DATA_MODEL_TYPE,
  DASHBOARD_DROPDOWN_ITEMS,
  DATA_ASSET_DROPDOWN_ITEMS,
  DATA_PRODUCT_DROPDOWN_ITEMS,
  GLOSSARY_DROPDOWN_ITEMS,
  KNOWLEDGE_PAGE_DROPDOWN_ITEMS,
  ML_MODEL_DROPDOWN_ITEMS,
  PIPELINE_DROPDOWN_ITEMS,
  SEARCH_INDEX_DROPDOWN_ITEMS,
  TABLE_DROPDOWN_ITEMS,
  TAG_DROPDOWN_ITEMS,
  TOPIC_DROPDOWN_ITEMS,
} from '../constants/AdvancedSearch.constants';
import {
  AI_REGISTRY_ASSETS,
  AI_REGISTRY_ASSETS_BY_INDEX,
} from '../constants/aiRegistry.constants';
import { ENTITY_ICON_MAPPER } from '../constants/Assets.constants';
import {
  columnSortingFields,
  DISPLAY_NAME_KEYWORD_FIELD,
  entitySortingFields,
  INITIAL_SORT_FIELD,
  tableSortingFields,
  tagSortingFields,
  TAGS_INITIAL_SORT_FIELD,
} from '../constants/explore.constants';
import {
  Option,
  SearchSuggestions,
} from '../context/GlobalSearchProvider/GlobalSearchSuggestions/GlobalSearchSuggestions.interface';
import { EntityType } from '../enums/entity.enum';
import { ExplorePageTabs } from '../enums/Explore.enum';
import { SearchIndex } from '../enums/search.enum';
import { QuickLink } from '../generated/api/data/createPage';
import { TestSuite } from '../generated/tests/testCase';
import { ExploreSearchIndex } from '../interface/discovery/explore.interface';
import { PageType } from '../interface/knowledge-center.interface';
import {
  KnowledgePageSearchSource,
  SearchSourceAlias,
  TableSearchSource,
} from '../interface/search.interface';
import { TabsInfoData } from '../pages/ExplorePage/ExplorePage.interface';
import { getEntityIconWithBg } from './Assets/AssetsUtils';
import { getEntityBreadcrumbItems } from './EntityBreadcrumbIconUtils';
import { getEntityBreadcrumbs } from './EntityBreadcrumbPureUtils';
import {
  EntityIconBgSize,
  EntityIconSize,
  ENTITY_ICON_BG_SIZE_MAP,
  getEntityIcon,
} from './EntityIconUtils';
import { getEntityLinkFromType } from './EntityLinkUtils';
import { getEntityName } from './EntityNameUtils';
import { getServiceIcon } from './EntityServiceIconUtils';
import { t } from './i18next/LocalUtil';
import { getPageSummaryComponent } from './KnowledgeComponentUtils';
import { getKnowledgePagePath } from './KnowledgePagePureUtils';
import { getChartDetailsPath } from './RouterUtils';
import { getSafeHttpUrl } from './StringUtils';
import { getTestSuiteDetailsPath, getTestSuiteFQN } from './TestSuiteUtils';

const SERVICE_ICON_CLASS = 'service-icon w-4 h-4 tw:text-quaternary';
const TEXT_QUATERNARY_CLASS = 'tw:text-quaternary';

type EntityLink = string | { pathname: string };

const getTestSuiteEntityLink = (entity: SearchSourceAlias): EntityLink =>
  getTestSuiteDetailsPath({
    isExecutableTestSuite: (entity as TestSuite).basic,
    fullyQualifiedName: entity.fullyQualifiedName ?? '',
  });

const getChartEntityLink = (entity: SearchSourceAlias): EntityLink =>
  getChartDetailsPath(entity.fullyQualifiedName ?? '');

const getColumnEntityLink = (
  entity: SearchSourceAlias
): EntityLink | undefined => {
  const columnEntity = entity as TableSearchSource;
  if (!columnEntity?.fullyQualifiedName) {
    return undefined;
  }

  return getEntityLinkFromType(
    columnEntity.fullyQualifiedName,
    EntityType.TABLE
  );
};

const getKnowledgePageEntityLink = (entity: SearchSourceAlias): EntityLink => {
  const pageEntity = entity as KnowledgePageSearchSource;
  const isQuickLink = pageEntity.pageType === PageType.QUICK_LINK;
  const link = isQuickLink
    ? getSafeHttpUrl((pageEntity?.page as QuickLink)?.url)
    : getKnowledgePagePath(pageEntity.fullyQualifiedName ?? '');

  return link ?? '';
};

// Entity types whose link cannot be derived from the generic
// getEntityLinkFromType(fullyQualifiedName, entityType) path.
const ENTITY_LINK_HANDLERS: Partial<
  Record<EntityType, (entity: SearchSourceAlias) => EntityLink | undefined>
> = {
  [EntityType.TEST_SUITE]: getTestSuiteEntityLink,
  [EntityType.CHART]: getChartEntityLink,
  [EntityType.TABLE_COLUMN]: getColumnEntityLink,
  [EntityType.KNOWLEDGE_PAGE]: getKnowledgePageEntityLink,
  [EntityType.CONTEXT_FILE]: (entity) =>
    getEntityLinkFromType(
      entity.fullyQualifiedName ?? '',
      EntityType.CONTEXT_FILE,
      entity
    ),
};

class SearchClassBase {
  public getEntityTypeSearchIndexMapping(): Record<string, SearchIndex> {
    return {
      ...Object.fromEntries(
        AI_REGISTRY_ASSETS.map(({ entityType, searchIndex }) => [
          entityType,
          searchIndex,
        ])
      ),
      [EntityType.ALL]: SearchIndex.ALL,
      [EntityType.TABLE]: SearchIndex.TABLE,
      [EntityType.CHART]: SearchIndex.CHART,
      [EntityType.PIPELINE]: SearchIndex.PIPELINE,
      [EntityType.DASHBOARD]: SearchIndex.DASHBOARD,
      [EntityType.MLMODEL]: SearchIndex.MLMODEL,
      [EntityType.TOPIC]: SearchIndex.TOPIC,
      [EntityType.CONTAINER]: SearchIndex.CONTAINER,
      [EntityType.TAG]: SearchIndex.TAG,
      [EntityType.GLOSSARY_TERM]: SearchIndex.GLOSSARY_TERM,
      [EntityType.STORED_PROCEDURE]: SearchIndex.STORED_PROCEDURE,
      [EntityType.DASHBOARD_DATA_MODEL]: SearchIndex.DASHBOARD_DATA_MODEL,
      [EntityType.SEARCH_INDEX]: SearchIndex.SEARCH_INDEX,
      [EntityType.DATABASE_SERVICE]: SearchIndex.DATABASE_SERVICE,
      [EntityType.MESSAGING_SERVICE]: SearchIndex.MESSAGING_SERVICE,
      [EntityType.DASHBOARD_SERVICE]: SearchIndex.DASHBOARD_SERVICE,
      [EntityType.PIPELINE_SERVICE]: SearchIndex.PIPELINE_SERVICE,
      [EntityType.MLMODEL_SERVICE]: SearchIndex.ML_MODEL_SERVICE,
      [EntityType.STORAGE_SERVICE]: SearchIndex.STORAGE_SERVICE,
      [EntityType.SEARCH_SERVICE]: SearchIndex.SEARCH_SERVICE,
      [EntityType.DOMAIN]: SearchIndex.DOMAIN,
      [EntityType.DATA_PRODUCT]: SearchIndex.DATA_PRODUCT,
      [EntityType.DATABASE]: SearchIndex.DATABASE,
      [EntityType.DATABASE_SCHEMA]: SearchIndex.DATABASE_SCHEMA,
      [EntityType.USER]: SearchIndex.USER,
      [EntityType.TEAM]: SearchIndex.TEAM,
      [EntityType.TEST_CASE]: SearchIndex.TEST_CASE,
      [EntityType.TEST_SUITE]: SearchIndex.TEST_SUITE,
      [EntityType.GLOSSARY]: SearchIndex.GLOSSARY,
      [EntityType.INGESTION_PIPELINE]: SearchIndex.INGESTION_PIPELINE,
      [EntityType.DATA_CONTRACT]: SearchIndex.DATA_CONTRACT,
      [EntityType.API_SERVICE]: SearchIndex.API_SERVICE,
      [EntityType.API_COLLECTION]: SearchIndex.API_COLLECTION,
      [EntityType.API_ENDPOINT]: SearchIndex.API_ENDPOINT,
      [EntityType.METRIC]: SearchIndex.METRIC,
      [EntityType.DIRECTORY]: SearchIndex.DIRECTORY,
      [EntityType.FILE]: SearchIndex.FILE,
      [EntityType.SPREADSHEET]: SearchIndex.SPREADSHEET,
      [EntityType.WORKSHEET]: SearchIndex.WORKSHEET,
      [EntityType.TABLE_COLUMN]: SearchIndex.COLUMN,
      [EntityType.KNOWLEDGE_PAGE]: SearchIndex.KNOWLEDGE_PAGE_INDEX,
    };
  }

  public getSearchIndexEntityTypeMapping(): Partial<
    Record<SearchIndex, EntityType>
  > {
    return {
      ...mapValues(AI_REGISTRY_ASSETS_BY_INDEX, ({ entityType }) => entityType),
      [SearchIndex.ALL]: EntityType.ALL,
      [SearchIndex.TABLE]: EntityType.TABLE,
      [SearchIndex.CHART]: EntityType.CHART,
      [SearchIndex.PIPELINE]: EntityType.PIPELINE,
      [SearchIndex.DASHBOARD]: EntityType.DASHBOARD,
      [SearchIndex.MLMODEL]: EntityType.MLMODEL,
      [SearchIndex.TOPIC]: EntityType.TOPIC,
      [SearchIndex.CONTAINER]: EntityType.CONTAINER,
      [SearchIndex.TAG]: EntityType.TAG,
      [SearchIndex.GLOSSARY_TERM]: EntityType.GLOSSARY_TERM,
      [SearchIndex.STORED_PROCEDURE]: EntityType.STORED_PROCEDURE,
      [SearchIndex.DASHBOARD_DATA_MODEL]: EntityType.DASHBOARD_DATA_MODEL,
      [SearchIndex.SEARCH_INDEX]: EntityType.SEARCH_INDEX,
      [SearchIndex.DATABASE_SERVICE]: EntityType.DATABASE_SERVICE,
      [SearchIndex.MESSAGING_SERVICE]: EntityType.MESSAGING_SERVICE,
      [SearchIndex.DASHBOARD_SERVICE]: EntityType.DASHBOARD_SERVICE,
      [SearchIndex.PIPELINE_SERVICE]: EntityType.PIPELINE_SERVICE,
      [SearchIndex.ML_MODEL_SERVICE]: EntityType.MLMODEL_SERVICE,
      [SearchIndex.STORAGE_SERVICE]: EntityType.STORAGE_SERVICE,
      [SearchIndex.SEARCH_SERVICE]: EntityType.SEARCH_SERVICE,
      [SearchIndex.DOMAIN]: EntityType.DOMAIN,
      [SearchIndex.DATA_PRODUCT]: EntityType.DATA_PRODUCT,
      [SearchIndex.DATABASE]: EntityType.DATABASE,
      [SearchIndex.DATABASE_SCHEMA]: EntityType.DATABASE_SCHEMA,
      [SearchIndex.USER]: EntityType.USER,
      [SearchIndex.TEAM]: EntityType.TEAM,
      [SearchIndex.TEST_CASE]: EntityType.TEST_CASE,
      [SearchIndex.TEST_SUITE]: EntityType.TEST_SUITE,
      [SearchIndex.GLOSSARY]: EntityType.GLOSSARY,
      [SearchIndex.INGESTION_PIPELINE]: EntityType.INGESTION_PIPELINE,
      [SearchIndex.DATA_CONTRACT]: EntityType.DATA_CONTRACT,
      [SearchIndex.API_SERVICE]: EntityType.API_SERVICE,
      [SearchIndex.API_COLLECTION]: EntityType.API_COLLECTION,
      [SearchIndex.API_ENDPOINT]: EntityType.API_ENDPOINT,
      [SearchIndex.METRIC]: EntityType.METRIC,
      [SearchIndex.DIRECTORY]: EntityType.DIRECTORY,
      [SearchIndex.FILE]: EntityType.FILE,
      [SearchIndex.SPREADSHEET]: EntityType.SPREADSHEET,
      [SearchIndex.WORKSHEET]: EntityType.WORKSHEET,
      [SearchIndex.COLUMN]: EntityType.TABLE_COLUMN,
      [SearchIndex.KNOWLEDGE_PAGE_INDEX]: EntityType.KNOWLEDGE_PAGE,
    };
  }

  public getGlobalSearchOptions() {
    return [
      { value: '', label: t('label.all') },
      ...AI_REGISTRY_ASSETS.map(({ searchIndex, labelKey }) => ({
        value: searchIndex,
        label: t(labelKey),
      })),
      { value: SearchIndex.DATABASE, label: t('label.database') },
      {
        value: SearchIndex.DATABASE_SCHEMA,
        label: t('label.database-schema'),
      },
      { value: SearchIndex.TABLE, label: t('label.table') },
      { value: SearchIndex.COLUMN, label: t('label.column') },
      { value: SearchIndex.TOPIC, label: t('label.topic') },
      { value: SearchIndex.DASHBOARD, label: t('label.dashboard') },
      { value: SearchIndex.CHART, label: t('label.chart') },
      { value: SearchIndex.PIPELINE, label: t('label.pipeline') },
      { value: SearchIndex.MLMODEL, label: t('label.ml-model') },
      { value: SearchIndex.CONTAINER, label: t('label.container') },
      {
        value: SearchIndex.STORED_PROCEDURE,
        label: t('label.stored-procedure'),
      },
      {
        value: SearchIndex.DASHBOARD_DATA_MODEL,
        label: t('label.data-model'),
      },
      { value: SearchIndex.GLOSSARY_TERM, label: t('label.glossary') },
      { value: SearchIndex.TAG, label: t('label.tag') },
      { value: SearchIndex.SEARCH_INDEX, label: t('label.search-index') },
      { value: SearchIndex.DATA_PRODUCT, label: t('label.data-product') },
      {
        value: SearchIndex.API_ENDPOINT,
        label: t('label.api-endpoint'),
      },
      {
        value: SearchIndex.API_COLLECTION,
        label: t('label.api-collection'),
      },
      {
        value: SearchIndex.METRIC,
        label: t('label.metric'),
      },
      {
        value: SearchIndex.DIRECTORY,
        label: t('label.directory'),
      },
      {
        value: SearchIndex.FILE,
        label: t('label.file'),
      },
      {
        value: SearchIndex.SPREADSHEET,
        label: t('label.spreadsheet'),
      },
      {
        value: SearchIndex.WORKSHEET,
        label: t('label.worksheet'),
      },
      {
        label: t('label.context-center'),
        value: SearchIndex.KNOWLEDGE_PAGE_INDEX,
      },
    ];
  }

  public getExploreTree(): ExploreTreeNode[] {
    return [
      {
        title: t('label.database-plural'),
        key: SearchIndex.DATABASE,
        data: {
          isRoot: true,
          childEntities: [
            EntityType.DATABASE,
            EntityType.DATABASE_SCHEMA,
            EntityType.STORED_PROCEDURE,
            EntityType.TABLE,
            EntityType.TABLE_COLUMN,
          ],
        },
        icon: getEntityIcon(EntityType.DATABASE, SERVICE_ICON_CLASS),
      },
      {
        title: t('label.dashboard-plural'),
        key: SearchIndex.DASHBOARD,
        data: {
          isRoot: true,
          childEntities: [
            EntityType.DASHBOARD_DATA_MODEL,
            EntityType.DASHBOARD,
            EntityType.CHART,
          ],
        },
        icon: getEntityIcon(EntityType.DASHBOARD, SERVICE_ICON_CLASS),
      },
      {
        title: t('label.pipeline-plural'),
        key: SearchIndex.PIPELINE,
        data: { isRoot: true, childEntities: [EntityType.PIPELINE] },
        icon: getEntityIcon(EntityType.PIPELINE, SERVICE_ICON_CLASS),
      },
      {
        title: t('label.topic-plural'),
        key: SearchIndex.TOPIC,
        data: { isRoot: true, childEntities: [EntityType.TOPIC] },
        icon: getEntityIcon(EntityType.TOPIC, SERVICE_ICON_CLASS),
      },
      {
        title: t('label.ml-model-plural'),
        key: SearchIndex.MLMODEL,
        data: { isRoot: true, childEntities: [EntityType.MLMODEL] },
        icon: getEntityIcon(EntityType.MLMODEL, SERVICE_ICON_CLASS),
      },
      {
        title: t('label.container-plural'),
        key: SearchIndex.CONTAINER,
        data: { isRoot: true, childEntities: [EntityType.CONTAINER] },
        icon: getEntityIcon(EntityType.CONTAINER, SERVICE_ICON_CLASS),
      },
      {
        title: t('label.search-index-plural'),
        key: SearchIndex.SEARCH_INDEX,
        data: { isRoot: true, childEntities: [EntityType.SEARCH_INDEX] },
        icon: getEntityIcon(EntityType.SEARCH_INDEX, SERVICE_ICON_CLASS),
      },
      {
        title: t('label.api-uppercase-plural'),
        key: SearchIndex.API_COLLECTION,
        data: {
          isRoot: true,
          childEntities: [EntityType.API_ENDPOINT, EntityType.API_COLLECTION],
        },
        icon: getEntityIcon(EntityType.API_COLLECTION, SERVICE_ICON_CLASS),
      },
      {
        title: t('label.drive-plural'),
        key: SearchIndex.DIRECTORY,
        data: {
          isRoot: true,
          childEntities: [
            EntityType.DIRECTORY,
            EntityType.FILE,
            EntityType.SPREADSHEET,
            EntityType.WORKSHEET,
          ],
        },
        icon: getEntityIcon(EntityType.DRIVE_SERVICE, SERVICE_ICON_CLASS),
      },
      {
        title: t('label.governance'),
        key: 'Governance',
        data: {
          isRoot: true,
          childEntities: [
            EntityType.TAG,
            EntityType.GLOSSARY_TERM,
            EntityType.METRIC,
          ],
        },
        icon: getEntityIcon('Governance', SERVICE_ICON_CLASS),
        children: [
          {
            title: t('label.glossary-plural'),
            key: EntityType.GLOSSARY_TERM,
            isLeaf: true,
            icon: getEntityIcon(EntityType.GLOSSARY, SERVICE_ICON_CLASS),
            data: {
              entityType: EntityType.GLOSSARY_TERM,
              isStatic: true,
              dataId: 'Glossaries',
            },
          },
          {
            title: t('label.tag-plural'),
            key: EntityType.TAG,
            isLeaf: true,
            icon: getEntityIcon(EntityType.TAG, SERVICE_ICON_CLASS),
            data: {
              entityType: EntityType.TAG,
              isStatic: true,
              dataId: 'Tags',
            },
          },
          {
            title: t('label.metric-plural'),
            key: EntityType.METRIC,
            isLeaf: true,
            icon: getEntityIcon(EntityType.METRIC, SERVICE_ICON_CLASS),
            data: {
              entityType: EntityType.METRIC,
              isStatic: true,
              dataId: 'Metrics',
            },
          },
        ],
      },
      {
        title: t('label.domain-plural'),
        key: 'Domain',
        data: { isRoot: true, childEntities: [EntityType.DATA_PRODUCT] },
        icon: getEntityIcon(EntityType.DOMAIN, SERVICE_ICON_CLASS),
        children: [
          {
            title: t('label.data-product-plural'),
            key: EntityType.DATA_PRODUCT,
            isLeaf: true,
            icon: getEntityIcon(EntityType.DATA_PRODUCT, SERVICE_ICON_CLASS),
            data: {
              entityType: EntityType.DATA_PRODUCT,
              isStatic: true,
            },
          },
        ],
      },
      {
        title: t('label.ai-registry'),
        key: 'aiRegistry',
        data: {
          isRoot: true,
          childEntities: AI_REGISTRY_ASSETS.map(({ entityType }) => entityType),
        },
        icon: getEntityIcon(EntityType.AI_APPLICATION, SERVICE_ICON_CLASS),
        children: AI_REGISTRY_ASSETS.map(({ entityType, labelKey }) => ({
          title: t(labelKey),
          key: entityType,
          isLeaf: true,
          icon: getEntityIcon(entityType, SERVICE_ICON_CLASS),
          data: { entityType, isStatic: true },
        })),
      },
      {
        title: t('label.context-center'),
        key: 'KnowledgeCenter',
        data: {
          isRoot: true,
          childEntities: [EntityType.KNOWLEDGE_PAGE],
        },
        icon: getEntityIcon(EntityType.KNOWLEDGE_CENTER, SERVICE_ICON_CLASS),
        children: [
          {
            title: t('label.article-plural'),
            key: EntityType.KNOWLEDGE_PAGE,
            isLeaf: true,
            icon: getEntityIcon(EntityType.KNOWLEDGE_PAGE, SERVICE_ICON_CLASS),
            data: {
              entityType: EntityType.KNOWLEDGE_PAGE,
              isStatic: true,
            },
          },
        ],
      },
    ];
  }

  /**
   * The Browse Estate root to expand for an Explore tab: the root whose
   * `childEntities` holds the tab's entity type. Derived from the tree so the
   * two cannot drift; Databases is the fallback for a tab no root lists.
   */
  public getExploreTreeKey(tab: ExplorePageTabs): string[] {
    const tabEntityType = Object.entries(this.getTabsInfo()).find(
      ([, tabInfo]) => tabInfo.path === tab
    )?.[0];
    const root = this.getExploreTree().find((node) =>
      node.data?.childEntities?.includes(tabEntityType as EntityType)
    );

    return [root?.key ?? SearchIndex.DATABASE];
  }

  public getTabsInfo(): Record<ExploreSearchIndex, TabsInfoData> {
    return {
      ...mapValues(
        AI_REGISTRY_ASSETS_BY_INDEX,
        ({ labelKey, entityType, tab }) => ({
          label: t(labelKey),
          sortingFields: entitySortingFields,
          sortField: INITIAL_SORT_FIELD,
          path: tab,
          icon: ENTITY_ICON_MAPPER[entityType].icon,
          iconClassName: TEXT_QUATERNARY_CLASS,
        })
      ),
      [SearchIndex.TABLE]: {
        label: t('label.table-plural'),
        sortingFields: tableSortingFields,
        sortField: INITIAL_SORT_FIELD,
        path: ExplorePageTabs.TABLES,
        icon: ENTITY_ICON_MAPPER[EntityType.TABLE].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.COLUMN]: {
        label: t('label.column-plural'),
        sortingFields: columnSortingFields,
        // The Columns tab has no popularity (totalVotes) option, so it defaults to
        // name, a member of columnSortingFields, to avoid a blank sort dropdown label.
        sortField: DISPLAY_NAME_KEYWORD_FIELD,
        path: ExplorePageTabs.COLUMNS,
        icon: ENTITY_ICON_MAPPER[EntityType.TABLE_COLUMN].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.STORED_PROCEDURE]: {
        label: t('label.stored-procedure-plural'),
        sortingFields: entitySortingFields,
        sortField: INITIAL_SORT_FIELD,
        path: ExplorePageTabs.STORED_PROCEDURE,
        icon: ENTITY_ICON_MAPPER[EntityType.STORED_PROCEDURE].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.DATABASE]: {
        label: t('label.database-plural'),
        sortingFields: entitySortingFields,
        sortField: INITIAL_SORT_FIELD,
        path: ExplorePageTabs.DATABASE,
        icon: ENTITY_ICON_MAPPER[EntityType.DATABASE].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.DATABASE_SCHEMA]: {
        label: t('label.database-schema-plural'),
        sortingFields: entitySortingFields,
        sortField: INITIAL_SORT_FIELD,
        path: ExplorePageTabs.DATABASE_SCHEMA,
        icon: ENTITY_ICON_MAPPER[EntityType.DATABASE_SCHEMA].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.DASHBOARD]: {
        label: t('label.dashboard-plural'),
        sortingFields: entitySortingFields,
        sortField: INITIAL_SORT_FIELD,
        path: ExplorePageTabs.DASHBOARDS,
        icon: ENTITY_ICON_MAPPER[EntityType.DASHBOARD].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.DASHBOARD_DATA_MODEL]: {
        label: t('label.dashboard-data-model-plural'),
        sortingFields: entitySortingFields,
        sortField: INITIAL_SORT_FIELD,
        path: ExplorePageTabs.DASHBOARD_DATA_MODEL,
        icon: ENTITY_ICON_MAPPER[EntityType.DASHBOARD_DATA_MODEL].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.CHART]: {
        label: t('label.chart-plural'),
        sortingFields: entitySortingFields,
        sortField: INITIAL_SORT_FIELD,
        path: ExplorePageTabs.CHARTS,
        icon: ENTITY_ICON_MAPPER[EntityType.CHART].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.PIPELINE]: {
        label: t('label.pipeline-plural'),
        sortingFields: entitySortingFields,
        sortField: INITIAL_SORT_FIELD,
        path: ExplorePageTabs.PIPELINES,
        icon: ENTITY_ICON_MAPPER[EntityType.PIPELINE].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.TOPIC]: {
        label: t('label.topic-plural'),
        sortingFields: entitySortingFields,
        sortField: INITIAL_SORT_FIELD,
        path: ExplorePageTabs.TOPICS,
        icon: ENTITY_ICON_MAPPER[EntityType.TOPIC].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.MLMODEL]: {
        label: t('label.ml-model-plural'),
        sortingFields: entitySortingFields,
        sortField: INITIAL_SORT_FIELD,
        path: ExplorePageTabs.MLMODELS,
        icon: ENTITY_ICON_MAPPER[EntityType.MLMODEL].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.CONTAINER]: {
        label: t('label.container-plural'),
        sortingFields: entitySortingFields,
        sortField: INITIAL_SORT_FIELD,
        path: ExplorePageTabs.CONTAINERS,
        icon: ENTITY_ICON_MAPPER[EntityType.CONTAINER].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.SEARCH_INDEX]: {
        label: t('label.search-index-plural'),
        sortingFields: entitySortingFields,
        sortField: INITIAL_SORT_FIELD,
        path: ExplorePageTabs.SEARCH_INDEX,
        icon: ENTITY_ICON_MAPPER[EntityType.SEARCH_INDEX].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.GLOSSARY_TERM]: {
        label: t('label.glossary-term-plural'),
        sortingFields: entitySortingFields,
        sortField: INITIAL_SORT_FIELD,
        path: ExplorePageTabs.GLOSSARY,
        icon: ENTITY_ICON_MAPPER[EntityType.GLOSSARY_TERM].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.TAG]: {
        label: t('label.tag-plural'),
        sortingFields: tagSortingFields,
        sortField: TAGS_INITIAL_SORT_FIELD,
        path: ExplorePageTabs.TAG,
        icon: ENTITY_ICON_MAPPER[EntityType.TAG].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.DATA_PRODUCT]: {
        label: t('label.data-product-plural'),
        sortingFields: tagSortingFields,
        sortField: TAGS_INITIAL_SORT_FIELD,
        path: ExplorePageTabs.DATA_PRODUCT,
        icon: ENTITY_ICON_MAPPER[EntityType.DATA_PRODUCT].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.API_COLLECTION]: {
        label: t('label.api-collection-plural'),
        sortingFields: tagSortingFields,
        sortField: INITIAL_SORT_FIELD,
        path: ExplorePageTabs.API_COLLECTION,
        icon: ENTITY_ICON_MAPPER[EntityType.API_COLLECTION].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.API_ENDPOINT]: {
        label: t('label.api-endpoint-plural'),
        sortingFields: tagSortingFields,
        sortField: INITIAL_SORT_FIELD,
        path: ExplorePageTabs.API_ENDPOINT,
        icon: ENTITY_ICON_MAPPER[EntityType.API_ENDPOINT].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.METRIC]: {
        label: t('label.metric-plural'),
        sortingFields: tagSortingFields,
        sortField: TAGS_INITIAL_SORT_FIELD,
        path: ExplorePageTabs.METRIC,
        icon: ENTITY_ICON_MAPPER[EntityType.METRIC].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.DIRECTORY]: {
        label: t('label.directory-plural'),
        sortingFields: tagSortingFields,
        sortField: TAGS_INITIAL_SORT_FIELD,
        path: ExplorePageTabs.DIRECTORIES,
        icon: ENTITY_ICON_MAPPER[EntityType.DIRECTORY].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.FILE]: {
        label: t('label.file-plural'),
        sortingFields: tagSortingFields,
        sortField: TAGS_INITIAL_SORT_FIELD,
        path: ExplorePageTabs.FILES,
        icon: ENTITY_ICON_MAPPER[EntityType.FILE].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.SPREADSHEET]: {
        label: t('label.spreadsheet-plural'),
        sortingFields: tagSortingFields,
        sortField: TAGS_INITIAL_SORT_FIELD,
        path: ExplorePageTabs.SPREADSHEETS,
        icon: ENTITY_ICON_MAPPER[EntityType.SPREADSHEET].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.WORKSHEET]: {
        label: t('label.worksheet-plural'),
        sortingFields: tagSortingFields,
        sortField: TAGS_INITIAL_SORT_FIELD,
        path: ExplorePageTabs.WORKSHEETS,
        icon: ENTITY_ICON_MAPPER[EntityType.WORKSHEET].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
      [SearchIndex.KNOWLEDGE_PAGE_INDEX]: {
        label: t('label.context-center'),
        sortingFields: entitySortingFields,
        sortField: INITIAL_SORT_FIELD,
        path: 'knowledgePages',
        icon: ENTITY_ICON_MAPPER[EntityType.KNOWLEDGE_CENTER].icon,
        iconClassName: TEXT_QUATERNARY_CLASS,
      },
    };
  }
  public getDropDownItems(index: string) {
    type DropDownItem = {
      label: string;
      key: string;
      labelKeyOptions?: Record<string, string>;
    };
    const commonOnlyIndexes: string[] = [
      ...AI_REGISTRY_ASSETS.map(({ searchIndex }) => searchIndex),
      SearchIndex.STORED_PROCEDURE,
      SearchIndex.DATABASE,
      SearchIndex.DATABASE_SCHEMA,
      SearchIndex.API_COLLECTION,
      SearchIndex.METRIC,
    ];

    if (commonOnlyIndexes.includes(index)) {
      return COMMON_DROPDOWN_ITEMS;
    }

    const dropDownItemsMap: Record<string, DropDownItem[]> = {
      [SearchIndex.TABLE]: [...COMMON_DROPDOWN_ITEMS, ...TABLE_DROPDOWN_ITEMS],
      [SearchIndex.TOPIC]: [...COMMON_DROPDOWN_ITEMS, ...TOPIC_DROPDOWN_ITEMS],
      [SearchIndex.API_ENDPOINT]: [
        ...COMMON_DROPDOWN_ITEMS,
        ...API_ENDPOINT_DROPDOWN_ITEMS,
      ],
      [SearchIndex.DASHBOARD]: [
        ...COMMON_DROPDOWN_ITEMS,
        ...DASHBOARD_DROPDOWN_ITEMS,
      ],
      [SearchIndex.PIPELINE]: [
        ...COMMON_DROPDOWN_ITEMS,
        ...PIPELINE_DROPDOWN_ITEMS,
      ],
      [SearchIndex.SEARCH_INDEX]: [
        ...COMMON_DROPDOWN_ITEMS,
        ...SEARCH_INDEX_DROPDOWN_ITEMS,
      ],
      [SearchIndex.MLMODEL]: [
        ...COMMON_DROPDOWN_ITEMS,
        ...ML_MODEL_DROPDOWN_ITEMS,
      ],
      [SearchIndex.CONTAINER]: [
        ...COMMON_DROPDOWN_ITEMS,
        ...CONTAINER_DROPDOWN_ITEMS,
      ],
      [SearchIndex.DASHBOARD_DATA_MODEL]: [
        ...COMMON_DROPDOWN_ITEMS,
        ...DASHBOARD_DATA_MODEL_TYPE,
      ],
      [SearchIndex.GLOSSARY_TERM]: GLOSSARY_DROPDOWN_ITEMS,
      [SearchIndex.TAG]: TAG_DROPDOWN_ITEMS,
      [SearchIndex.DATA_PRODUCT]: DATA_PRODUCT_DROPDOWN_ITEMS,
      [SearchIndex.COLUMN]: COLUMN_DROPDOWN_ITEMS,
      [SearchIndex.DATA_ASSET]: DATA_ASSET_DROPDOWN_ITEMS,
      [SearchIndex.KNOWLEDGE_PAGE_INDEX]: KNOWLEDGE_PAGE_DROPDOWN_ITEMS,
    };

    return dropDownItemsMap[index] ?? [];
  }

  public getListOfEntitiesWithoutTier() {
    return [
      EntityType.GLOSSARY_TERM,
      EntityType.TAG,
      EntityType.TEST_CASE,
      EntityType.KNOWLEDGE_PAGE,
    ];
  }

  public getServiceIcon(source: SearchSourceAlias) {
    return getServiceIcon(source);
  }

  public getEntityIcon(
    indexType: string,
    iconClass = '',
    iconStyle = {},
    size?: EntityIconSize
  ) {
    return getEntityIcon(indexType, iconClass, iconStyle, size);
  }

  public getListOfEntitiesWithoutDomain(): string[] {
    return [
      EntityType.TEST_CASE,
      EntityType.DOMAIN,
      EntityType.TABLE_COLUMN,
      EntityType.KNOWLEDGE_PAGE,
    ];
  }

  public getEntityBreadcrumbs(
    entity: SearchSourceAlias,
    entityType?: EntityType,
    includeCurrent?: boolean
  ) {
    return getEntityBreadcrumbs(entity, entityType, includeCurrent);
  }

  public getEntityBreadcrumbItems(
    source: SearchSourceAlias
  ): BreadcrumbItemType[] {
    return getEntityBreadcrumbItems(source);
  }

  public getEntityLink(
    entity: SearchSourceAlias
  ): string | { pathname: string } {
    const handler = entity.entityType
      ? ENTITY_LINK_HANDLERS[entity.entityType as EntityType]
      : undefined;
    const handledLink = handler?.(entity);
    if (handledLink !== undefined) {
      return handledLink;
    }

    if (entity.fullyQualifiedName && entity.entityType) {
      return getEntityLinkFromType(
        entity.fullyQualifiedName,
        entity.entityType as EntityType,
        entity
      );
    }

    return '';
  }

  public getEntityName(entity: SearchSourceAlias) {
    if (entity.entityType === EntityType.TEST_SUITE) {
      return getTestSuiteFQN(getEntityName(entity));
    }

    return getEntityName(entity);
  }

  public getSearchEntityLinkTarget(
    _source: SearchSourceAlias,
    openEntityInNewPage?: boolean
  ) {
    if (_source?.entityType === EntityType.KNOWLEDGE_PAGE) {
      const isQuickLink =
        (_source as KnowledgePageSearchSource).pageType === PageType.QUICK_LINK;

      return isQuickLink || openEntityInNewPage ? '_blank' : '_self';
    }

    return openEntityInNewPage ? '_blank' : '_self';
  }

  public getEntitySummaryComponent(_entity: SourceType): JSX.Element | null {
    if (_entity?.entityType === EntityType.KNOWLEDGE_PAGE) {
      return getPageSummaryComponent(_entity as KnowledgePageSearchSource);
    }

    return null;
  }

  public getEntitySummaryPanelType(entityType: string): EntityType {
    return entityType as EntityType;
  }

  /** Lets product extensions register custom overviews without adding entity-specific code here. */
  public getEntitySummaryPanelComponents(): Partial<
    Record<string, ComponentType<DataAssetSummaryPanelProps>>
  > {
    return {};
  }

  public getEntitiesSuggestions(
    _options: Array<Option>
  ): Array<{ suggestions: SearchSuggestions; searchIndex: SearchIndex }> {
    return [];
  }

  public getEntityIconMapper(): typeof ENTITY_ICON_MAPPER {
    return ENTITY_ICON_MAPPER;
  }

  public getEntityIconWithBg(entityType?: string, iconSize?: EntityIconBgSize) {
    const config =
      iconSize !== undefined ? ENTITY_ICON_BG_SIZE_MAP[iconSize] : undefined;

    return getEntityIconWithBg(
      entityType,
      config?.containerProps,
      config?.iconProps,
      this.getEntityIconMapper()
    );
  }

  public getIndexGroupLabel(index: string) {
    switch (index) {
      case SearchIndex.TABLE:
      default:
        return {
          label: t('label.table-plural'),
          GroupIcon: ENTITY_ICON_MAPPER[EntityType.TABLE].icon,
        };
    }
  }

  public notIncludeAggregationExploreTree() {
    return [EntityType.INGESTION_PIPELINE];
  }

  public staticKeysHavingCounts(): string[] {
    return [
      EntityType.GLOSSARY_TERM,
      EntityType.TAG,
      EntityType.DATA_PRODUCT,
      EntityType.KNOWLEDGE_PAGE,
    ];
  }
}

const searchClassBase = new SearchClassBase();

export default searchClassBase;

export { SearchClassBase };
