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
import type { ContextCardPill } from '@openmetadata/ui-core-components';
import type { TFunction } from 'i18next';
import { EntityType } from '../../../enums/entity.enum';
import type { APICollection } from '../../../generated/entity/data/apiCollection';
import {
  APIEndpoint,
  APIRequestMethod,
} from '../../../generated/entity/data/apiEndpoint';
import type { Chart } from '../../../generated/entity/data/chart';
import type { Container } from '../../../generated/entity/data/container';
import type { Dashboard } from '../../../generated/entity/data/dashboard';
import type { DashboardDataModel } from '../../../generated/entity/data/dashboardDataModel';
import type { Directory } from '../../../generated/entity/data/directory';
import type { File } from '../../../generated/entity/data/file';
import type { Metric } from '../../../generated/entity/data/metric';
import type { Mlmodel } from '../../../generated/entity/data/mlmodel';
import {
  Pipeline,
  PipelineState,
  StatusType,
} from '../../../generated/entity/data/pipeline';
import type { Query } from '../../../generated/entity/data/query';
import type { SearchIndex } from '../../../generated/entity/data/searchIndex';
import type { Spreadsheet } from '../../../generated/entity/data/spreadsheet';
import type { StoredProcedure } from '../../../generated/entity/data/storedProcedure';
import type { Topic } from '../../../generated/entity/data/topic';
import type { Worksheet } from '../../../generated/entity/data/worksheet';
import type { EntityReference } from '../../../generated/entity/type';
import { getDriveAssetByFqn } from '../../../rest/driveAPI';
import type { DriveAssetEntityTypes } from '../../../rest/driveAPI.interface';
import { getMetricByFqn } from '../../../rest/metricsAPI';
import { getPipelineByFqn } from '../../../rest/pipelineAPI';
import { getQueryByFqn } from '../../../rest/queryAPI';
import { getContainerByFQN } from '../../../rest/storageAPI';
import {
  ensureCronstrueLoaded,
  formatDuration,
  getCronDescription,
} from '../../date-time/DateTimeUtils';
import { getMetricEnumLabel } from '../../MetricEntityUtils/MetricDisplayUtils';
import { bytesToSize } from '../../StringUtils';
import type {
  HoverCardBadge,
  HoverCardConfig,
  HoverCardRow,
  HoverCardStatus,
} from './hoverCard.types';
import { getDataAssetHoverCardView, getTextRows } from './hoverCard.utils';

// Owners for the Owner row, tags for the Tier pill; each type adds what its pills need.
const withFields = (...fields: string[]) =>
  ['owners', 'tags', ...fields].join(',');

const pill = (
  id: string,
  label: string,
  value: ContextCardPill['value']
): ContextCardPill => ({ id, label, value });

const toDate = (timestamp?: number) =>
  timestamp === undefined ? undefined : new Date(timestamp);

const toSize = (bytes?: number) =>
  bytes === undefined ? undefined : bytesToSize(bytes);

const toDuration = (milliseconds?: number) =>
  milliseconds === undefined ? undefined : formatDuration(milliseconds, 1);

const getModifiedByRows = (
  modifiedBy: EntityReference | undefined,
  t: TFunction
): HoverCardRow[] => [
  {
    kind: 'people',
    id: 'modified-by',
    label: t('label.modified-by'),
    people: modifiedBy ? [modifiedBy] : [],
  },
];

const fetchDriveAsset =
  <E extends Directory | File | Spreadsheet | Worksheet>(
    entityType: DriveAssetEntityTypes
  ) =>
  (fqn: string, fields: string) =>
    getDriveAssetByFqn<E>(fqn, entityType, fields);

// Kafka's retention.ms of -1 means the topic keeps data with no time limit.
const getRetention = (topic: Topic, t: TFunction) =>
  topic.retentionTime !== undefined && topic.retentionTime < 0
    ? t('label.unlimited')
    : toDuration(topic.retentionTime);

export const TOPIC_HOVER_CARD_CONFIG: HoverCardConfig<Topic> = {
  fields: withFields(),
  toCard: (topic, fqn, t) =>
    getDataAssetHoverCardView(topic, EntityType.TOPIC, fqn, t, {
      pills: [
        pill('partitions', t('label.partition-plural'), topic.partitions),
        pill('retention', t('label.retention'), getRetention(topic, t)),
        pill('replicas', t('label.replica-plural'), topic.replicationFactor),
      ],
    }),
};

export const DASHBOARD_HOVER_CARD_CONFIG: HoverCardConfig<Dashboard> = {
  fields: withFields('charts', 'dataModels'),
  toCard: (dashboard, fqn, t) =>
    getDataAssetHoverCardView(dashboard, EntityType.DASHBOARD, fqn, t, {
      pills: [
        pill('charts', t('label.chart-plural'), dashboard.charts?.length),
        pill(
          'data-models',
          t('label.data-model-plural'),
          dashboard.dataModels?.length
        ),
      ],
    }),
};

export const CHART_HOVER_CARD_CONFIG: HoverCardConfig<Chart> = {
  fields: withFields('dashboards'),
  toCard: (chart, fqn, t) =>
    getDataAssetHoverCardView(chart, EntityType.CHART, fqn, t, {
      pills: [
        pill(
          'dashboards',
          t('label.dashboard-plural'),
          chart.dashboards?.length
        ),
      ],
    }),
};

export const DASHBOARD_DATA_MODEL_HOVER_CARD_CONFIG: HoverCardConfig<DashboardDataModel> =
  {
    fields: withFields(),
    toCard: (dataModel, fqn, t) =>
      getDataAssetHoverCardView(
        dataModel,
        EntityType.DASHBOARD_DATA_MODEL,
        fqn,
        t,
        {
          pills: [
            pill(
              'columns',
              t('label.column-plural'),
              dataModel.columns?.length
            ),
          ],
        }
      ),
  };

const PIPELINE_RUN_STATUS: Record<
  StatusType,
  { status: HoverCardStatus['status']; labelKey: string }
> = {
  [StatusType.Successful]: {
    status: 'success',
    labelKey: 'label.last-run-succeeded',
  },
  [StatusType.Failed]: { status: 'error', labelKey: 'label.last-run-failed' },
  [StatusType.Pending]: { status: 'brand', labelKey: 'label.last-run-pending' },
  [StatusType.Skipped]: { status: 'gray', labelKey: 'label.last-run-skipped' },
};

export const getPipelineRunStatus = (
  pipeline: Pipeline,
  t: TFunction
): HoverCardStatus | undefined => {
  const run = pipeline.pipelineStatus;
  const mapped = run ? PIPELINE_RUN_STATUS[run.executionStatus] : undefined;

  return mapped
    ? { status: mapped.status, label: t(mapped.labelKey), time: run?.timestamp }
    : undefined;
};

export const PIPELINE_HOVER_CARD_CONFIG: HoverCardConfig<Pipeline> = {
  fields: withFields('tasks', 'pipelineStatus', 'scheduleInterval'),
  // The schedule reads as a phrase; cronstrue loads beside the request, and a
  // failed load leaves the raw cron expression.
  fetch: (fqn, fields) =>
    Promise.all([
      getPipelineByFqn(fqn, { fields }),
      ensureCronstrueLoaded().catch(() => undefined),
    ]).then(([pipeline]) => pipeline),
  toCard: (pipeline, fqn, t) =>
    getDataAssetHoverCardView(pipeline, EntityType.PIPELINE, fqn, t, {
      status: getPipelineRunStatus(pipeline, t),
      pills: [
        pill(
          'schedule',
          t('label.schedule'),
          pipeline.scheduleInterval
            ? getCronDescription(pipeline.scheduleInterval)
            : undefined
        ),
        pill(
          'state',
          t('label.state'),
          pipeline.state &&
            t(
              pipeline.state === PipelineState.Active
                ? 'label.active'
                : 'label.inactive'
            )
        ),
        pill('tasks', t('label.task-plural'), pipeline.tasks?.length),
      ],
    }),
};

export const MLMODEL_HOVER_CARD_CONFIG: HoverCardConfig<Mlmodel> = {
  fields: withFields(),
  toCard: (mlModel, fqn, t) =>
    getDataAssetHoverCardView(mlModel, EntityType.MLMODEL, fqn, t, {
      pills: [
        pill('target', t('label.target'), mlModel.target),
        pill('features', t('label.feature-plural'), mlModel.mlFeatures?.length),
      ],
      leadingRows: getTextRows(
        'ml-store',
        t('label.ml-store'),
        mlModel.mlStore?.storage ?? mlModel.mlStore?.imageRepository
      ),
    }),
};

export const CONTAINER_HOVER_CARD_CONFIG: HoverCardConfig<Container> = {
  fields: withFields(),
  // The shared container fetcher asks for owners only.
  fetch: (fqn, fields) => getContainerByFQN(fqn, { fields }),
  toCard: (container, fqn, t) =>
    getDataAssetHoverCardView(container, EntityType.CONTAINER, fqn, t, {
      pills: [
        pill('objects', t('label.object-plural'), container.numberOfObjects),
        // Read as bytes, like the container page header.
        pill('size', t('label.size'), toSize(container.size)),
      ],
      leadingRows: getTextRows('prefix', t('label.prefix'), container.prefix),
    }),
};

export const SEARCH_INDEX_HOVER_CARD_CONFIG: HoverCardConfig<SearchIndex> = {
  fields: withFields(),
  toCard: (searchIndex, fqn, t) =>
    getDataAssetHoverCardView(searchIndex, EntityType.SEARCH_INDEX, fqn, t, {
      pills: [
        pill('fields', t('label.field-plural'), searchIndex.fields?.length),
      ],
    }),
};

export const STORED_PROCEDURE_HOVER_CARD_CONFIG: HoverCardConfig<StoredProcedure> =
  {
    fields: withFields(),
    toCard: (storedProcedure, fqn, t) =>
      getDataAssetHoverCardView(
        storedProcedure,
        EntityType.STORED_PROCEDURE,
        fqn,
        t
      ),
  };

export const API_COLLECTION_HOVER_CARD_CONFIG: HoverCardConfig<APICollection> =
  {
    fields: withFields('apiEndpoints'),
    toCard: (collection, fqn, t) =>
      getDataAssetHoverCardView(collection, EntityType.API_COLLECTION, fqn, t, {
        pills: [
          pill(
            'endpoints',
            t('label.endpoint-plural'),
            collection.apiEndpoints?.length
          ),
          pill('base-url', t('label.base-url'), collection.endpointURL),
        ],
      }),
  };

const METHOD_COLOR: Partial<Record<APIRequestMethod, HoverCardBadge['color']>> =
  {
    [APIRequestMethod.Get]: 'success',
    [APIRequestMethod.Post]: 'blue',
    [APIRequestMethod.Put]: 'warning',
    [APIRequestMethod.Patch]: 'warning',
    [APIRequestMethod.Delete]: 'error',
  };

/** "/orders/{id}" from "https://api.example.com/orders/%7Bid%7D"; a relative path stays. */
export const getEndpointPath = (url?: string): string | undefined => {
  let path = url;

  if (url) {
    try {
      path = decodeURI(new URL(url).pathname);
    } catch {
      path = url;
    }
  }

  return path;
};

export const API_ENDPOINT_HOVER_CARD_CONFIG: HoverCardConfig<APIEndpoint> = {
  fields: withFields(),
  toCard: (endpoint, fqn, t) =>
    getDataAssetHoverCardView(endpoint, EntityType.API_ENDPOINT, fqn, t, {
      badges: endpoint.requestMethod
        ? [
            {
              id: 'method',
              label: endpoint.requestMethod,
              color: METHOD_COLOR[endpoint.requestMethod] ?? 'gray',
            },
          ]
        : [],
      visualText: getEndpointPath(endpoint.endpointURL),
      pills: [
        pill(
          'request-fields',
          t('label.request-field-plural'),
          endpoint.requestSchema?.schemaFields?.length
        ),
        pill(
          'response-fields',
          t('label.response-field-plural'),
          endpoint.responseSchema?.schemaFields?.length
        ),
      ],
    }),
};

export const METRIC_HOVER_CARD_CONFIG: HoverCardConfig<Metric> = {
  fields: withFields('relatedMetrics'),
  // The shared metric fetcher asks for a fixed field list without related metrics.
  fetch: (fqn, fields) => getMetricByFqn(fqn, { fields }),
  toCard: (metric, fqn, t) =>
    getDataAssetHoverCardView(metric, EntityType.METRIC, fqn, t, {
      pills: [
        pill(
          'unit',
          t('label.unit'),
          metric.customUnitOfMeasurement ||
            (metric.unitOfMeasurement &&
              getMetricEnumLabel(t, metric.unitOfMeasurement))
        ),
        pill(
          'granularity',
          t('label.granularity'),
          metric.granularity && getMetricEnumLabel(t, metric.granularity)
        ),
        pill(
          'expression',
          t('label.expression'),
          metric.metricExpression?.language
        ),
      ],
      trailingRows: [
        {
          kind: 'metrics',
          id: 'related-metrics',
          label: t('label.related'),
          metrics: metric.relatedMetrics ?? [],
        },
      ],
    }),
};

export const QUERY_HOVER_CARD_CONFIG: HoverCardConfig<Query> = {
  fields: withFields(),
  // The shared query fetcher sends no fields, so the owners would be missing.
  fetch: (fqn, fields) => getQueryByFqn(fqn, { fields }),
  // A query has no page of its own; it is shown on its tables' Queries tab.
  viewMoreHref: () => undefined,
  toCard: (query, fqn, t) =>
    getDataAssetHoverCardView(query, EntityType.QUERY, fqn, t, {
      code: query.query,
      pills: [
        pill('duration', t('label.duration'), toDuration(query.duration)),
        pill('ran', t('label.ran'), toDate(query.queryDate)),
      ],
    }),
};

export const DIRECTORY_HOVER_CARD_CONFIG: HoverCardConfig<Directory> = {
  fields: withFields('numberOfFiles', 'numberOfSubDirectories', 'totalSize'),
  fetch: fetchDriveAsset<Directory>(EntityType.DIRECTORY),
  toCard: (directory, fqn, t) =>
    getDataAssetHoverCardView(directory, EntityType.DIRECTORY, fqn, t, {
      pills: [
        pill('files', t('label.file-plural'), directory.numberOfFiles),
        pill(
          'folders',
          t('label.folder-plural'),
          directory.numberOfSubDirectories
        ),
        pill('total-size', t('label.total'), toSize(directory.totalSize)),
      ],
    }),
};

export const FILE_HOVER_CARD_CONFIG: HoverCardConfig<File> = {
  fields: withFields(),
  fetch: fetchDriveAsset<File>(EntityType.FILE),
  toCard: (file, fqn, t) =>
    getDataAssetHoverCardView(file, EntityType.FILE, fqn, t, {
      pills: [
        pill('size', t('label.size'), toSize(file.size)),
        pill('modified', t('label.modified'), toDate(file.modifiedTime)),
      ],
      trailingRows: getModifiedByRows(file.lastModifiedBy, t),
    }),
};

export const SPREADSHEET_HOVER_CARD_CONFIG: HoverCardConfig<Spreadsheet> = {
  fields: withFields('worksheets', 'modifiedTime'),
  fetch: fetchDriveAsset<Spreadsheet>(EntityType.SPREADSHEET),
  toCard: (spreadsheet, fqn, t) =>
    getDataAssetHoverCardView(spreadsheet, EntityType.SPREADSHEET, fqn, t, {
      pills: [
        pill(
          'worksheets',
          t('label.worksheet-plural'),
          spreadsheet.worksheets?.length
        ),
        pill('modified', t('label.modified'), toDate(spreadsheet.modifiedTime)),
      ],
      trailingRows: getModifiedByRows(spreadsheet.lastModifiedBy, t),
    }),
};

export const WORKSHEET_HOVER_CARD_CONFIG: HoverCardConfig<Worksheet> = {
  fields: withFields('rowCount'),
  fetch: fetchDriveAsset<Worksheet>(EntityType.WORKSHEET),
  toCard: (worksheet, fqn, t) =>
    getDataAssetHoverCardView(worksheet, EntityType.WORKSHEET, fqn, t, {
      pills: [
        pill('rows', t('label.row-plural'), worksheet.rowCount),
        pill(
          'columns',
          t('label.column-plural'),
          worksheet.columnCount ?? worksheet.columns?.length
        ),
      ],
    }),
};
