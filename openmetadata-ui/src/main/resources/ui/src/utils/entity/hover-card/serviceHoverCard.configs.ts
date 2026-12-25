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
import type { TFunction } from 'i18next';
import { DEFAULT_PIPELINE_TIMEZONE } from '../../../constants/Schedular.constants';
import { EntityType } from '../../../enums/entity.enum';
import type { Database } from '../../../generated/entity/data/database';
import type { DatabaseSchema } from '../../../generated/entity/data/databaseSchema';
import {
  StatusType,
  TestConnectionResult,
} from '../../../generated/entity/services/connections/testConnectionResult';
import {
  IngestionPipeline,
  PipelineState,
} from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import type { EntityReference } from '../../../generated/entity/type';
import { Include } from '../../../generated/type/include';
import {
  getDatabaseDetailsByFQN,
  getDatabaseSchemaDetailsByFQN,
  getDatabaseSchemas,
} from '../../../rest/databaseAPI';
import {
  getIngestionPipelineByFqn,
  getIngestionPipelines,
} from '../../../rest/ingestionPipelineAPI';
import { getServiceByFQN } from '../../../rest/serviceAPI';
import { getTableList } from '../../../rest/tableAPI';
import {
  ensureCronstrueLoaded,
  getCronDescription,
  withScheduleTimezone,
} from '../../date-time/DateTimeUtils';
import { getEntityName } from '../../EntityNameUtils';
import entityUtilClassBase from '../../EntityUtilClassBase';
import serviceUtilClassBase from '../../ServiceUtilClassBase';
import type {
  HoverCardConfig,
  HoverCardFactResult,
  HoverCardStatus,
} from './hoverCard.types';
import {
  getDataAssetHoverCardView,
  getMinimalHoverCardView,
  getTextRows,
  HoverCardEntityFields,
} from './hoverCard.utils';

/** The 13 service kinds share one config; each reads its own `/services/<kind>s` route. */
export const SERVICE_HOVER_CARD_TYPES = [
  EntityType.DATABASE_SERVICE,
  EntityType.MESSAGING_SERVICE,
  EntityType.DASHBOARD_SERVICE,
  EntityType.PIPELINE_SERVICE,
  EntityType.MLMODEL_SERVICE,
  EntityType.STORAGE_SERVICE,
  EntityType.SEARCH_SERVICE,
  EntityType.API_SERVICE,
  EntityType.SECURITY_SERVICE,
  EntityType.METADATA_SERVICE,
  EntityType.DRIVE_SERVICE,
  EntityType.LLM_SERVICE,
  EntityType.MCP_SERVICE,
] as const;

/**
 * The last run is the newest of the service's pipelines; a service with more
 * pipelines than this may show an older run. The count comes from the paging
 * total, so it is always exact (ADR:2026-12-03-hover-card-data-lives-in-react-query).
 */
export const SERVICE_PIPELINE_LOOKUP_LIMIT = 50;

// Owners for the Owner row, tags for the Tier pill.
const OWNER_AND_TIER_FIELDS = 'owners,tags';

/** What every service kind carries that the card reads. */
export interface HoverCardService extends HoverCardEntityFields {
  serviceType?: string;
  testConnectionResult?: TestConnectionResult;
  ingestionRunner?: EntityReference;
}

const getRunnerPill = (runner: EntityReference | undefined, t: TFunction) => ({
  id: 'runner',
  label: t('label.runner'),
  value: runner ? getEntityName(runner) : undefined,
});

const CONNECTION_STATUS: Record<
  StatusType,
  { status: HoverCardStatus['status']; labelKey: string }
> = {
  [StatusType.Successful]: {
    status: 'success',
    labelKey: 'label.connection-ok',
  },
  [StatusType.Failed]: { status: 'error', labelKey: 'label.connection-failed' },
  [StatusType.Running]: {
    status: 'brand',
    labelKey: 'label.testing-connection',
  },
};

/** The last connection test and when it ran; no status line if it never ran. */
export const getServiceConnectionStatus = (
  service: HoverCardService,
  t: TFunction
): HoverCardStatus | undefined => {
  const result = service.testConnectionResult;
  const mapped = result?.status ? CONNECTION_STATUS[result.status] : undefined;

  return mapped
    ? {
        status: mapped.status,
        label: t(mapped.labelKey),
        time: result?.lastUpdatedAt,
      }
    : undefined;
};

// Deleting a parent soft-deletes its children, so a deleted parent counts the
// deleted ones; a live parent counts only the live ones.
const getChildInclude = (parent: { deleted?: boolean }) =>
  parent.deleted ? Include.Deleted : Include.NonDeleted;

// A run may carry only its start date; the pipeline's own card falls back the same way.
const getLastRunTime = (pipelines: IngestionPipeline[]) => {
  const times = pipelines
    .map((pipeline) => {
      const run = pipeline.pipelineStatuses?.[0];

      return run?.timestamp ?? run?.startDate;
    })
    .filter((time): time is number => time !== undefined);

  return times.length ? new Date(Math.max(...times)) : undefined;
};

export const loadServiceIngestionFact = async (
  entityType: string,
  service: HoverCardService,
  fqn: string,
  t: TFunction
): Promise<HoverCardFactResult> => {
  const { data, paging } = await getIngestionPipelines({
    arrQueryFields: ['pipelineStatuses'],
    serviceFilter: fqn,
    // Service names are unique per kind only: a database and a dashboard
    // service may share one.
    serviceType: entityType,
    include: getChildInclude(service),
    limit: SERVICE_PIPELINE_LOOKUP_LIMIT,
  });

  return {
    pills: [
      {
        id: 'ingestion',
        label: t('label.ingestion'),
        value: t('label.pipeline-count', { count: paging.total }),
      },
      {
        id: 'last-run',
        label: t('label.last-run'),
        value: getLastRunTime(data),
      },
    ],
  };
};

export const createServiceHoverCardConfig = (
  entityType: string
): HoverCardConfig<HoverCardService> => ({
  fields: OWNER_AND_TIER_FIELDS,
  // The shared service fetcher sends no fields, so the owners would be missing.
  // A soft-deleted service still loads, so the card shows it as Deleted.
  fetch: (fqn, fields) =>
    getServiceByFQN(`${entityType}s`, fqn, {
      fields,
      include: Include.All,
    }) as Promise<HoverCardService>,
  // LLM and MCP services have no page in OpenMetadata; a build that routes
  // them overrides `hasEntityLink` as well as `getEntityLink`.
  viewMoreHref: (fqn) =>
    entityUtilClassBase.hasEntityLink(entityType)
      ? entityUtilClassBase.getEntityLink(entityType, fqn)
      : undefined,
  toCard: (service, fqn, t) => ({
    ...getDataAssetHoverCardView(service, entityType, fqn, t, {
      status: getServiceConnectionStatus(service, t),
      pills: [getRunnerPill(service.ingestionRunner, t)],
    }),
    iconSrc: service.serviceType
      ? serviceUtilClassBase.getServiceLogo(service.serviceType)
      : undefined,
  }),
  liveFacts: [
    {
      id: 'ingestion',
      pills: (t) => [
        { id: 'ingestion', label: t('label.ingestion') },
        { id: 'last-run', label: t('label.last-run') },
      ],
      load: (service, fqn, t) =>
        loadServiceIngestionFact(entityType, service, fqn, t),
    },
  ],
});

export const DATABASE_HOVER_CARD_CONFIG: HoverCardConfig<Database> = {
  fields: OWNER_AND_TIER_FIELDS,
  // The shared database fetcher asks for owners only. A soft-deleted database
  // still loads, so the card shows it as Deleted.
  fetch: (fqn, fields) =>
    getDatabaseDetailsByFQN(fqn, { fields, include: Include.All }),
  toCard: (database, fqn, t) =>
    getDataAssetHoverCardView(database, EntityType.DATABASE, fqn, t),
  liveFacts: [
    {
      // A count from the paging total, as on the database page; the schemas
      // themselves are never listed.
      id: 'schemas',
      pills: (t) => [{ id: 'schemas', label: t('label.schema-plural') }],
      load: (database, fqn, t) =>
        getDatabaseSchemas({
          databaseName: fqn,
          include: getChildInclude(database),
          limit: 0,
        }).then(({ paging }) => ({
          pills: [
            {
              id: 'schemas',
              label: t('label.schema-plural'),
              value: paging.total,
            },
          ],
        })),
    },
  ],
};

export const DATABASE_SCHEMA_HOVER_CARD_CONFIG: HoverCardConfig<DatabaseSchema> =
  {
    fields: OWNER_AND_TIER_FIELDS,
    // The shared schema fetcher asks for owners only. A soft-deleted schema
    // still loads, so the card shows it as Deleted rather than unavailable.
    fetch: (fqn, fields) =>
      getDatabaseSchemaDetailsByFQN(fqn, { fields, include: Include.All }),
    toCard: (schema, fqn, t) =>
      getDataAssetHoverCardView(schema, EntityType.DATABASE_SCHEMA, fqn, t),
    liveFacts: [
      {
        id: 'tables',
        pills: (t) => [{ id: 'tables', label: t('label.table-plural') }],
        load: (schema, fqn, t) =>
          getTableList({
            databaseSchema: fqn,
            include: getChildInclude(schema),
            limit: 0,
          }).then(({ paging }) => ({
            pills: [
              {
                id: 'tables',
                label: t('label.table-plural'),
                value: paging.total,
              },
            ],
          })),
      },
    ],
  };

const PIPELINE_RUN_STATUS: Record<
  PipelineState,
  { status: HoverCardStatus['status']; labelKey: string }
> = {
  [PipelineState.Success]: {
    status: 'success',
    labelKey: 'label.last-run-succeeded',
  },
  [PipelineState.Failed]: {
    status: 'error',
    labelKey: 'label.last-run-failed',
  },
  [PipelineState.PartialSuccess]: {
    status: 'warning',
    labelKey: 'label.last-run-partly-succeeded',
  },
  [PipelineState.Running]: { status: 'brand', labelKey: 'label.running' },
  [PipelineState.Queued]: { status: 'gray', labelKey: 'label.queued' },
  [PipelineState.Stopped]: {
    status: 'gray',
    labelKey: 'label.last-run-stopped',
  },
};

/** `pipelineStatuses[0]` is the latest run, as on the service's Agents tab. */
export const getIngestionRunStatus = (
  pipeline: IngestionPipeline,
  t: TFunction
): HoverCardStatus | undefined => {
  const run = pipeline.pipelineStatuses?.[0];
  const mapped = run?.pipelineState
    ? PIPELINE_RUN_STATUS[run.pipelineState]
    : undefined;

  return mapped
    ? {
        status: mapped.status,
        label: t(mapped.labelKey),
        time: run?.timestamp ?? run?.startDate,
      }
    : undefined;
};

/** "Enabled, deployed"; just "Enabled" when the deployment is unknown. */
export const getIngestionStateLabel = (
  pipeline: IngestionPipeline,
  t: TFunction
): string | undefined => {
  let label: string | undefined;

  if (pipeline.enabled !== undefined) {
    const state = t(pipeline.enabled ? 'label.enabled' : 'label.disabled');
    label =
      pipeline.deployed === undefined
        ? state
        : t('label.state-and-deployment', {
            state,
            deployment: t(
              pipeline.deployed
                ? 'label.deployed-lowercase'
                : 'label.not-deployed-lowercase'
            ),
          });
  }

  return label;
};

export const INGESTION_PIPELINE_HOVER_CARD_CONFIG: HoverCardConfig<IngestionPipeline> =
  {
    fields: 'pipelineStatuses',
    // The schedule reads as a phrase; cronstrue loads beside the request, and
    // a failed load leaves the raw cron expression.
    fetch: (fqn, fields) =>
      Promise.all([
        getIngestionPipelineByFqn(fqn, { fields }),
        ensureCronstrueLoaded().catch(() => undefined),
      ]).then(([pipeline]) => pipeline),
    // An ingestion pipeline's page is its service's Agents tab, and the FQN
    // does not say which kind of service that is.
    viewMoreHref: () => undefined,
    toCard: (pipeline, fqn, t) => {
      const base = getMinimalHoverCardView(
        pipeline,
        EntityType.INGESTION_PIPELINE,
        fqn,
        t
      );
      const schedule = pipeline.airflowConfig?.scheduleInterval;

      return {
        ...base,
        status: base.status ?? getIngestionRunStatus(pipeline, t),
        pills: [
          ...base.pills,
          {
            id: 'schedule',
            label: t('label.schedule'),
            value: schedule
              ? withScheduleTimezone(
                  getCronDescription(schedule),
                  pipeline.airflowConfig?.pipelineTimezone ??
                    DEFAULT_PIPELINE_TIMEZONE
                )
              : undefined,
          },
          {
            id: 'state',
            label: t('label.state'),
            value: getIngestionStateLabel(pipeline, t),
          },
          getRunnerPill(pipeline.ingestionRunner, t),
        ],
        rows: getTextRows(
          'service',
          t('label.service'),
          pipeline.service ? getEntityName(pipeline.service) : undefined
        ),
      };
    },
  };
