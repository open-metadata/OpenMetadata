/*
 *  Copyright 2025 Collate.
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

import type { Operation } from 'fast-json-patch';
import { isEmpty, isEqual, isNil, isUndefined, pick, startCase } from 'lodash';
import type { ServicesUpdateRequest } from 'Models';
import { DATA_INSIGHTS_APP_NAME } from '../constants/Applications.constant';
import { SEARCH_INDEXING_APPLICATION } from '../constants/explore.constants';
import {
  INGESTION_ACTION_TYPE,
  PIPELINE_TYPE_LOCALIZATION,
} from '../constants/Ingestions.constant';
import { SERVICE_FILTER_PATTERN_FIELDS } from '../constants/ServiceConnection.constants';
import { SERVICE_INGESTION_PIPELINE_TYPES } from '../constants/Services.constant';
import { EntityTabs } from '../enums/entity.enum';
import { ServiceAgentSubTabs, ServiceCategory } from '../enums/service.enum';
import { ServiceConnectionFilterPatternFields } from '../enums/ServiceConnection.enum';
import { PipelineType } from '../generated/api/services/ingestionPipelines/createIngestionPipeline';
import type { HiveMetastoreConnectionDetails as Connection } from '../generated/entity/services/databaseService';
import {
  PipelineState,
  type IngestionPipeline,
  type StepSummary,
} from '../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { PipelineServiceType } from '../generated/entity/services/pipelineService';
import type { SearchSourceAlias } from '../interface/search.interface';
import type { DataObj, ServicesType } from '../interface/service.interface';
import connectionsRouterClassBase from './ConnectionsRouterClassBase';
import { getDayCron } from './CronExpressionUtils';
import i18n from './i18next/LocalUtil';
import { getSchemaByWorkflowType } from './IngestionWorkflowUtils';
import {
  getApplicationDetailsPath,
  getServiceDetailsPath,
} from './RouterUtils';
import { getFilteredSchema } from './ServiceConnectionUtils';
import {
  getReadableCountString,
  getServiceCategoryLabel,
} from './ServicePureUtils';
import serviceUtilClassBase from './ServiceUtilClassBase';
import { getSettingsLink } from './SettingsModalLinkUtils';

export const getIngestionHeadingName = (
  ingestionType: string,
  type: string
) => {
  const ingestionName = i18n.t(
    `label.${
      PIPELINE_TYPE_LOCALIZATION[
        ingestionType as keyof typeof PIPELINE_TYPE_LOCALIZATION
      ]
    }`
  );

  return type === INGESTION_ACTION_TYPE.ADD
    ? i18n.t('label.add-workflow-agent', {
        workflow: ingestionName,
      })
    : i18n.t('label.edit-workflow-agent', {
        workflow: ingestionName,
      });
};

// Data Insights and search reindexing run as applications now; their old
// preferences pages are gone, so a "settings pipeline" leads to its app (the
// settings modal's applications tab in AI mode, via getSettingsLink).
export const getSettingsPathFromPipelineType = (pipelineType: string) =>
  getSettingsLink(
    getApplicationDetailsPath(
      pipelineType === PipelineType.DataInsight
        ? DATA_INSIGHTS_APP_NAME
        : SEARCH_INDEXING_APPLICATION
    )
  );

export const getBreadCrumbsArray = (
  isSettingsPipeline: boolean,
  ingestionType: string,
  serviceCategory: string,
  serviceFQN: string,
  type: string,
  serviceData?: DataObj
) => {
  const breadCrumbsArray = [];

  if (isSettingsPipeline) {
    breadCrumbsArray.push({
      name: startCase(ingestionType),
      url: getSettingsPathFromPipelineType(ingestionType),
      activeTitle: true,
    });
  } else {
    breadCrumbsArray.push(
      ...[
        {
          name: getServiceCategoryLabel(serviceCategory),
          url: connectionsRouterClassBase.getSettingsServicesPath(
            serviceCategory
          ),
        },
        {
          name: serviceData?.name || '',
          url: getServiceDetailsPath(
            serviceFQN,
            serviceCategory,
            EntityTabs.AGENTS,
            ServiceAgentSubTabs.METADATA
          ),
          imgSrc: serviceUtilClassBase.getServiceTypeLogo(
            serviceData as SearchSourceAlias
          ),
          activeTitle: true,
        },
      ]
    );
  }

  breadCrumbsArray.push({
    name: getIngestionHeadingName(ingestionType, type),
    url: '',
    activeTitle: true,
  });

  return breadCrumbsArray;
};

export const getSupportedPipelineTypes = (
  serviceDetails: ServicesType,
  serviceCategory?: ServiceCategory
) => {
  const pipelineType: PipelineType[] = [];
  const config = serviceDetails?.connection?.config as Connection;

  if (serviceDetails.serviceType === PipelineServiceType.Spark) {
    return pipelineType;
  }

  if (isUndefined(config)) {
    return [PipelineType.Metadata];
  }

  const pipelineMapping: { [key: string]: PipelineType[] } = {
    supportsMetadataExtraction: [PipelineType.Metadata],
    supportsUsageExtraction: [PipelineType.Usage],
    supportsLineageExtraction: [PipelineType.Lineage],
    supportsViewLineageExtraction: [PipelineType.Lineage],
    supportsProfiler: [PipelineType.Profiler, PipelineType.AutoClassification],
    supportsDBTExtraction: [PipelineType.Dbt],
    supportsDataInsightExtraction: [PipelineType.DataInsight],
    supportsElasticSearchReindexingExtraction: [
      PipelineType.ElasticSearchReindex,
    ],
  };

  Object.keys(pipelineMapping).forEach((key) => {
    if (config[key as keyof Connection]) {
      let types = pipelineMapping[key];

      if (
        key === 'supportsProfiler' &&
        (serviceCategory === ServiceCategory.STORAGE_SERVICES ||
          serviceCategory === ServiceCategory.MESSAGING_SERVICES)
      ) {
        types = [PipelineType.AutoClassification];
      }

      pipelineType.push(...types);
    }
  });

  return [...new Set(pipelineType)];
};

export const getIngestionTypes = (
  supportedPipelineTypes: PipelineType[],
  ingestionList: IngestionPipeline[],
  pipelineType?: PipelineType
) => {
  const pipelineTypeArray = isUndefined(pipelineType)
    ? supportedPipelineTypes
    : [pipelineType];

  return pipelineTypeArray.reduce((prev, curr) => {
    if (
      // Prevent adding multiple usage pipeline
      curr === PipelineType.Usage &&
      ingestionList.find((d) => d.pipelineType === curr)
    ) {
      return prev;
    } else {
      return [...prev, curr];
    }
  }, [] as PipelineType[]);
};

export const getDefaultIngestionSchedule = ({
  isEditMode = false,
  scheduleInterval,
  defaultSchedule,
}: {
  isEditMode?: boolean;
  scheduleInterval?: string;
  defaultSchedule?: string;
}) => {
  if (isEditMode) {
    return scheduleInterval;
  }

  if (!isEmpty(scheduleInterval)) {
    return scheduleInterval;
  }

  return (
    defaultSchedule ??
    getDayCron({
      min: '0',
      hour: '0',
    })
  );
};

export const getDefaultFilterPropertyFieldsFromSchema = (
  pipelineType: PipelineType,
  serviceCategory: ServiceCategory
) => {
  const pipelineSchema = getSchemaByWorkflowType(pipelineType, serviceCategory);

  return Object.keys(pipelineSchema.properties ?? {}).filter((key) =>
    SERVICE_FILTER_PATTERN_FIELDS.includes(
      key as ServiceConnectionFilterPatternFields
    )
  );
};

export const getDefaultFilterPropertyValues = ({
  pipelineType,
  serviceCategory,
  isEditMode,
  ingestionData,
  serviceData,
}: {
  pipelineType: PipelineType;
  serviceCategory: ServiceCategory;
  isEditMode: boolean;
  ingestionData?: IngestionPipeline;
  serviceData?: ServicesUpdateRequest;
}) => {
  if (isEditMode) {
    return getFilteredSchema(
      ingestionData?.sourceConfig.config as Record<string, unknown> | undefined,
      false
    );
  } else {
    const filterPropertiesInSchema = getDefaultFilterPropertyFieldsFromSchema(
      pipelineType,
      serviceCategory
    );

    const filterValues = getFilteredSchema(
      serviceData?.connection?.config,
      false
    );

    return Object.entries(filterValues).reduce((acc, [key, value]) => {
      if (filterPropertiesInSchema.includes(key)) {
        acc[key] = value;
      }

      return acc;
    }, {} as Record<string, unknown>);
  }
};

// The entity's PipelineType and the create request's are separate generated
// enums with the same values.
const getPipelineFilterFields = (
  pipeline: IngestionPipeline,
  serviceCategory: ServiceCategory
) =>
  getDefaultFilterPropertyFieldsFromSchema(
    pipeline.pipelineType as string as PipelineType,
    serviceCategory
  );

/**
 * The filter fields a pipeline can take from its connection: those both the
 * pipeline's schema and the connection form carry.
 */
export const getSyncedFilterFields = (
  pipeline: IngestionPipeline,
  serviceCategory: ServiceCategory,
  connectionFilterFields: string[]
) =>
  getPipelineFilterFields(pipeline, serviceCategory).filter((field) =>
    connectionFilterFields.includes(field)
  );

// The filters form holds every field, so an empty pattern is not a filter the
// user set and must not overwrite one tuned on a pipeline.
const isFilterPatternSet = (value: unknown) => {
  const pattern = value as
    | { includes?: string[]; excludes?: string[] }
    | undefined;

  return !isEmpty(pattern?.includes) || !isEmpty(pattern?.excludes);
};

/**
 * The JSON patch that copies a service connection's filter patterns onto a
 * pipeline. Each synced field with at least one include or exclude on the
 * connection is written whole with an `add`, which replaces the pipeline's
 * value or creates it; it is sent even when the page's copy of the pipeline
 * already matches, since that copy may be stale. An empty or missing
 * connection filter, and a pipeline field the connection form never offers,
 * leave the pipeline's value alone.
 */
export const getPipelineFilterPatternPatch = ({
  pipeline,
  connectionConfig,
  connectionFilterFields,
  serviceCategory,
}: {
  pipeline: IngestionPipeline;
  connectionConfig: Record<string, unknown>;
  connectionFilterFields: string[];
  serviceCategory: ServiceCategory;
}): Operation[] => {
  const fields = getSyncedFilterFields(
    pipeline,
    serviceCategory,
    connectionFilterFields
  ).filter((field) => isFilterPatternSet(connectionConfig[field]));

  if (isEmpty(fields)) {
    return [];
  }

  // `add` needs the parent to exist; a pipeline without a config gets one.
  if (isNil(pipeline.sourceConfig?.config)) {
    return [
      {
        op: 'add',
        path: '/sourceConfig/config',
        value: pick(connectionConfig, fields),
      },
    ];
  }

  return fields.map((field) => ({
    op: 'add',
    path: `/sourceConfig/config/${field}`,
    value: connectionConfig[field],
  }));
};

// Neither the order nor a repeat of a pattern changes what the list matches.
const toPatternSet = (value: unknown, key: 'includes' | 'excludes') =>
  [
    ...new Set((value as Record<string, string[]> | undefined)?.[key] ?? []),
  ].sort();

const isSameFilterPattern = (left: unknown, right: unknown) =>
  isEqual(toPatternSet(left, 'includes'), toPatternSet(right, 'includes')) &&
  isEqual(toPatternSet(left, 'excludes'), toPatternSet(right, 'excludes'));

/**
 * The filter fields where a pipeline no longer matches its service connection:
 * those the connection sets and the pipeline holds differently. A pipeline
 * copies the connection's filters only when it is created, so these are what
 * a later connection edit left behind. A field the connection leaves empty is
 * never drift, the same rule `getPipelineFilterPatternPatch` applies
 * (ADR:2026-12-18-an-agent-drifts-from-its-connection-only-on-filters-the-connection-sets).
 */
export const getConnectionFilterDriftFields = ({
  pipeline,
  connectionConfig,
  serviceCategory,
}: {
  pipeline: IngestionPipeline;
  connectionConfig: Record<string, unknown>;
  serviceCategory: ServiceCategory;
}): string[] => {
  const pipelineConfig = pipeline.sourceConfig?.config as
    | Record<string, unknown>
    | undefined;

  return getSyncedFilterFields(
    pipeline,
    serviceCategory,
    SERVICE_FILTER_PATTERN_FIELDS
  ).filter(
    (field) =>
      isFilterPatternSet(connectionConfig[field]) &&
      !isSameFilterPattern(connectionConfig[field], pipelineConfig?.[field])
  );
};

export const getTypeAndStatusMenuItems = () => {
  const typeMenuItems = SERVICE_INGESTION_PIPELINE_TYPES.map((type) => ({
    label: startCase(type),
    key: type,
    ['data-testid']: `type-menu-item-${type}`,
  }));
  const statusMenuItems = Object.values(PipelineState).map((status) => ({
    label: startCase(status),
    key: status,
    ['data-testid']: `status-menu-item-${status}`,
  }));

  return { typeMenuItems, statusMenuItems };
};

export const getIngestionStatusCountData = (summary?: StepSummary) => [
  {
    label: i18n.t('label.success'),
    // Success = created + updated records (e.g. the Automator reports only
    // updated_records), matching the ingestion's own record_count + updated_records.
    value: getReadableCountString(
      (summary?.records ?? 0) + (summary?.updated_records ?? 0),
      1
    ),
    type: 'success',
  },
  {
    label: i18n.t('label.failed'),
    value: getReadableCountString(summary?.errors ?? 0, 1),
    type: 'failed',
  },
  {
    label: i18n.t('label.warning'),
    value: getReadableCountString(summary?.warnings ?? 0, 1),
    type: 'warning',
  },
];
