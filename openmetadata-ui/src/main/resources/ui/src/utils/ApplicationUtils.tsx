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
import { isEmpty, upperFirst } from 'lodash';
import { StatusType } from '../components/common/StatusBadge/StatusBadge.interface';
import { EntityStatsData } from '../components/Settings/Applications/AppLogsViewer/AppLogsViewer.interface';
import {
  CACHE_WARMUP_APPLICATION_NAME,
  MCP_APPLICATION_NAME,
} from '../constants/constants';
import { App, AppScheduleClass } from '../generated/entity/applications/app';
import {
  AppRunRecord,
  Stats,
  Status,
  StepStats,
} from '../generated/entity/applications/appRunRecord';
import { formatJsonString } from './StringUtils';

// The generated `appSchedule` type is a loose JSON-schema union; only the object form carries a cron.
const isAppScheduleClass = (
  appSchedule: App['appSchedule']
): appSchedule is AppScheduleClass =>
  typeof appSchedule === 'object' &&
  appSchedule !== null &&
  !Array.isArray(appSchedule);

export const getAppCronExpression = (
  appSchedule: App['appSchedule']
): string | undefined =>
  isAppScheduleClass(appSchedule) ? appSchedule.cronExpression : undefined;

export const getAppScheduleTimezone = (
  appSchedule: App['appSchedule']
): string | undefined =>
  isAppScheduleClass(appSchedule) ? appSchedule.timezone : undefined;

export const isCacheWarmupApplication = (appName?: string) =>
  appName === CACHE_WARMUP_APPLICATION_NAME;

export const isMcpApplication = (appName?: string) =>
  appName === MCP_APPLICATION_NAME;

export const getStatusTypeForApplication = (status: Status) => {
  switch (status) {
    case Status.Failed:
      return StatusType.Failure;

    case Status.Success:
    case Status.Active:
    case Status.Completed:
      return StatusType.Success;

    case Status.Running:
      return StatusType.Running;

    case Status.Started:
      return StatusType.Started;

    case Status.Pending:
      return StatusType.Pending;

    case Status.ActiveError:
      return StatusType.ActiveError;

    default:
      return StatusType.Stopped;
  }
};
const VECTOR_INDEXABLE_ENTITIES = new Set([
  'table',
  'glossary',
  'glossaryterm',
  'chart',
  'container',
  'dashboard',
  'dashboarddatamodel',
  'database',
  'databaseschema',
  'dataproduct',
  'pipeline',
  'mlmodel',
  'metric',
  'apiendpoint',
  'apicollection',
  'page',
  'storedprocedure',
  'searchindex',
  'topic',
]);

/**
 * Format avg stage latency as a short human string. Returns "—" when no records or no time
 * has been recorded yet (e.g. fresh job, or stages that haven't reported timing because the
 * legacy non-distributed path is in use). Below 1 ms shows "<1 ms" rather than rounding to 0.
 */
export const formatLatencyAverage = (
  totalTimeMs?: number,
  successRecords?: number
): string => {
  // No timing recorded yet (legacy non-distributed path) or no records to divide by.
  // totalTimeMs === 0 with successRecords > 0 is a valid sub-millisecond batch and
  // falls through to the "<1 ms" branch.
  if (
    totalTimeMs === undefined ||
    successRecords === undefined ||
    successRecords <= 0
  ) {
    return '—';
  }
  const avgMs = totalTimeMs / successRecords;
  if (avgMs < 1) {
    return '<1 ms';
  }
  if (avgMs < 1000) {
    return `${avgMs.toFixed(1)} ms`;
  }

  return `${(avgMs / 1000).toFixed(2)} s`;
};

export const getEntityStatsData = (data: {
  [key: string]: StepStats;
}): EntityStatsData[] => {
  const filteredRow = new Set([
    'failedRecords',
    'totalRecords',
    'successRecords',
  ]);

  const result = Object.entries(data).reduce<EntityStatsData[]>(
    (acc, [key, stats]) => {
      if (filteredRow.has(key)) {
        return acc;
      }

      if (
        !stats ||
        typeof stats.totalRecords !== 'number' ||
        typeof stats.successRecords !== 'number' ||
        typeof stats.failedRecords !== 'number'
      ) {
        return acc;
      }

      const isVectorIndexable = VECTOR_INDEXABLE_ENTITIES.has(
        key.toLowerCase()
      );

      return [
        ...acc,
        {
          name: upperFirst(key),
          totalRecords: stats.totalRecords,
          successRecords: stats.successRecords,
          failedRecords: stats.failedRecords,
          vectorEmbeddings: isVectorIndexable
            ? stats.vectorSuccessRecords ?? 0
            : null,
          // Per-entity stage timing — backend populates all four on the entity StepStats
          // so the table can show Reader / Process / Sink / Vector avg latencies
          // side-by-side. Reader avg climbing for one entity = DB read for that entity is
          // dragging; Sink avg climbing = OS write for that entity is dragging.
          readerAvgMs: formatLatencyAverage(
            stats.readerTimeMs,
            stats.successRecords
          ),
          processAvgMs: formatLatencyAverage(
            stats.processTimeMs,
            stats.successRecords
          ),
          sinkAvgMs: formatLatencyAverage(
            stats.sinkTimeMs,
            stats.successRecords
          ),
          vectorAvgMs: formatLatencyAverage(
            stats.vectorTimeMs,
            stats.vectorSuccessRecords
          ),
        },
      ];
    },
    []
  );

  return result.sort((a: EntityStatsData, b: EntityStatsData) =>
    a.name.localeCompare(b.name)
  );
};

/**
 * Format throughput in records per second derived from the same total-time / success-records
 * pair. Useful as a secondary signal next to avg latency when comparing entities or runs.
 */
export const formatThroughput = (
  totalTimeMs?: number,
  successRecords?: number
): string => {
  // Same fallback semantics as formatLatencyAverage. Sub-millisecond batches
  // (totalTimeMs === 0 with successRecords > 0) report as ">N r/s" using a 1ms floor
  // rather than hiding the value, so callers can still see fast stages don't disappear.
  if (
    totalTimeMs === undefined ||
    successRecords === undefined ||
    successRecords <= 0
  ) {
    return '—';
  }
  const effectiveMs = totalTimeMs > 0 ? totalTimeMs : 1;
  const seconds = effectiveMs / 1000;
  const rps = successRecords / seconds;
  const prefix = totalTimeMs > 0 ? '' : '>';
  if (rps >= 1000) {
    return `${prefix}${(rps / 1000).toFixed(1)}k r/s`;
  }
  if (rps >= 100) {
    return `${prefix}${rps.toFixed(0)} r/s`;
  }

  return `${prefix}${rps.toFixed(1)} r/s`;
};

const APP_RUN_STAT_KEYS: (keyof Stats)[] = [
  'jobStats',
  'readerStats',
  'processStats',
  'sinkStats',
  'vectorStats',
  'entityStats',
];

// The failure log text rendered by AppLogsViewer / the log modal for an app run.
// It comes from the record itself (no API fetch).
export const getAppRunFailureLogs = (record: AppRunRecord): string =>
  formatJsonString(
    JSON.stringify(
      record.failureContext?.stackTrace ?? record.failureContext?.failure ?? {}
    )
  );

// Whether an app run has any stats content to render inline (stats cards/tables
// or server stats). When false, the only thing AppLogsViewer would show is the
// "View Logs" button — so callers can open the log modal directly instead.
export const hasAppRunStats = (record: AppRunRecord): boolean => {
  const successStats = record.successContext?.stats;
  const failureStats = record.failureContext?.stats as Stats | undefined;
  const hasStatBlocks = APP_RUN_STAT_KEYS.some(
    (key) => successStats?.[key] || failureStats?.[key]
  );
  const hasServerStats = !isEmpty(record.successContext?.serverStats);

  return hasStatBlocks || hasServerStats;
};
