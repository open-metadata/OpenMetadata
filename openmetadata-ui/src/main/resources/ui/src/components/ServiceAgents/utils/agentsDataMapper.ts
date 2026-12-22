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

import { DEFAULT_PIPELINE_TIMEZONE } from '../../../constants/Schedular.constants';
import { ServiceCategory } from '../../../enums/service.enum';
import { AgentStatus } from '../../../enums/ServiceInsights.enum';
import {
  IngestionPipeline,
  PipelineState,
  PipelineStatus,
  PipelineType,
  StepSummary,
} from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { getAgentStatusLabelFromStatus } from '../../../utils/AgentsStatusWidgetPureUtils';
import {
  customFormatDateTime,
  getShortRelativeTime,
} from '../../../utils/date-time/DateTimeUtils';
import {
  Agent,
  AgentRecentRun,
  AgentRun,
  AgentStatus as UiAgentStatus,
  LogLevel,
  LogLine,
  RunAttention,
  RunStatus,
  RunStep,
  RunTotals,
} from '../AgentsPage.interface';

const RUN_STARTED_AT_FORMAT = 'MMM dd, yyyy · HH:mm';

// Stable machine keys (icon lookup via AGENT_TYPE_ICON); display strings are
// localized separately through getAgentTypeLabelKey in agents.utils.ts.
const PIPELINE_TYPE_TO_AGENT_TYPE: Record<PipelineType, string> = {
  [PipelineType.Metadata]: 'Metadata',
  [PipelineType.Usage]: 'Usage',
  [PipelineType.Lineage]: 'Lineage',
  [PipelineType.Profiler]: 'Profiler',
  [PipelineType.AutoClassification]: 'Auto Classification',
  [PipelineType.Dbt]: 'dbt',
  [PipelineType.Application]: 'Metadata',
  [PipelineType.DataInsight]: 'Metadata',
  [PipelineType.ElasticSearchReindex]: 'Metadata',
  [PipelineType.PolicyAgent]: 'Metadata',
  [PipelineType.ReverseMetadata]: 'Metadata',
  [PipelineType.TestSuite]: 'Data Quality',
};

const PIPELINE_TYPE_TO_UNIT_VERB: Record<
  string,
  { unit: string; verb: string }
> = {
  [PipelineType.Usage]: { unit: 'queries', verb: 'scanned' },
  [PipelineType.Lineage]: { unit: 'queries', verb: 'processed' },
  [PipelineType.Metadata]: { unit: 'assets', verb: 'ingested' },
  [PipelineType.Profiler]: { unit: 'assets', verb: 'profiled' },
  [PipelineType.Dbt]: { unit: 'models', verb: 'parsed' },
};

const DEFAULT_UNIT_VERB = { unit: 'assets', verb: 'ingested' };

const AGENT_STATUS_TO_UI_STATUS: Record<AgentStatus, UiAgentStatus> = {
  [AgentStatus.Running]: 'running',
  [AgentStatus.Successful]: 'success',
  [AgentStatus.Failed]: 'failed',
  [AgentStatus.Stopped]: 'stopped',
  [AgentStatus.Pending]: 'queued',
};

const COMPLETED_PIPELINE_STATES = new Set<PipelineState>([
  PipelineState.Success,
  PipelineState.PartialSuccess,
  PipelineState.Failed,
  PipelineState.Stopped,
]);

export const RECENT_RUNS_LIMIT = 5;

const PIPELINE_STATE_TO_RUN_STATUS: Record<PipelineState, RunStatus> = {
  [PipelineState.Success]: 'success',
  [PipelineState.PartialSuccess]: 'partial',
  [PipelineState.Failed]: 'failed',
  [PipelineState.Running]: 'running',
  [PipelineState.Queued]: 'skipped',
  [PipelineState.Stopped]: 'skipped',
};

const LOG_LEVEL_PATTERN = /\b(INFO|WARNING|WARN|ERROR|DEBUG)\b/i;
const LOG_TIMESTAMP_PATTERN =
  /^\[?(\d{4}-\d{2}-\d{2}[ T]\d{2}:\d{2}:\d{2}(?:[.,]\d+)?)\]?/;

const LOG_LEVEL_TOKEN_TO_LEVEL: Record<string, LogLevel> = {
  INFO: 'info',
  WARN: 'warn',
  WARNING: 'warn',
  ERROR: 'error',
  DEBUG: 'debug',
};

export const getAgentTypeFromPipelineType = (
  pipelineType: PipelineType
): string => PIPELINE_TYPE_TO_AGENT_TYPE[pipelineType] ?? 'Metadata';

export const getAgentUnitVerb = (
  pipelineType: PipelineType
): { unit: string; verb: string } =>
  PIPELINE_TYPE_TO_UNIT_VERB[pipelineType] ?? DEFAULT_UNIT_VERB;

export const toUiAgentStatus = (status: AgentStatus): UiAgentStatus =>
  AGENT_STATUS_TO_UI_STATUS[status] ?? 'queued';

export const toRunStatus = (state?: PipelineState): RunStatus =>
  state ? PIPELINE_STATE_TO_RUN_STATUS[state] ?? 'skipped' : 'skipped';

interface ProgressAggregate {
  assets: number;
  target: number;
  eta: number | null;
}

type EntityProgress = NonNullable<StepSummary['progress']>[string];

// The workflow's progress tracker is a process-wide singleton, so every step of a run carries an
// identical copy of the whole per-entity-type map. Summing over steps would multiply the counts by
// the number of steps, so collapse to one entry per entity type (highest wins, in case a straggling
// step reports a stale snapshot) before summing across the types.
const collapseProgressByEntity = (
  steps: StepSummary[]
): Map<string, EntityProgress> => {
  const progressByEntity = new Map<string, EntityProgress>();

  for (const step of steps) {
    for (const [entityType, progress] of Object.entries(step.progress ?? {})) {
      const seen = progressByEntity.get(entityType);
      if (!seen || (progress.processed ?? 0) > (seen.processed ?? 0)) {
        progressByEntity.set(entityType, progress);
      }
    }
  }

  return progressByEntity;
};

const sumProgress = (
  progressByEntity: Map<string, EntityProgress>
): { assets: number; target: number; eta: number | null } => {
  let assets = 0;
  let target = 0;
  let eta: number | null = null;

  for (const progress of progressByEntity.values()) {
    assets += progress.processed ?? 0;
    target += progress.total ?? 0;
    if (progress.estimatedRemainingSeconds !== undefined) {
      eta = Math.max(eta ?? 0, progress.estimatedRemainingSeconds);
    }
  }

  return { assets, target, eta };
};

const aggregateProgress = (
  steps: StepSummary[],
  isDatabaseAutoClassification: boolean
): ProgressAggregate => {
  const table = isDatabaseAutoClassification
    ? steps[0]?.progress?.Table
    : undefined;
  if (table?.processed !== undefined) {
    return {
      assets: table.processed,
      target: table.total ?? 0,
      eta: table.estimatedRemainingSeconds ?? null,
    };
  }
  const progressByEntity = collapseProgressByEntity(steps);
  const { assets, target, eta } = sumProgress(progressByEntity);

  return { assets, target: target > 0 ? target : Math.max(assets, 1), eta };
};

interface StepTotalsAggregate {
  assets: number;
  errors: number;
  warnings: number;
}

/**
 * A run reports one StepSummary per workflow step — `[source, ...steps]` — and every step counts the
 * *same* rows flowing through it, so `records` (and `updated_records`/`filtered`) must be taken as the
 * high-water mark across steps, never summed: a source+sink metadata run would otherwise report twice
 * the assets it ingested. Max rather than "the sink's value" so it holds for source-only runs and does
 * not depend on step naming.
 *
 * Failures and warnings are the opposite: each step raises its own, so those do sum.
 */
const maxStepField = (steps: StepSummary[], field: keyof StepSummary): number =>
  steps.reduce(
    (highest, step) => Math.max(highest, (step[field] as number) ?? 0),
    0
  );

const aggregateStepTotals = (steps: StepSummary[]): StepTotalsAggregate => {
  let errors = 0;
  let warnings = 0;

  for (const step of steps) {
    errors += step.errors ?? 0;
    warnings += step.warnings ?? 0;
  }

  return { assets: maxStepField(steps, 'records'), errors, warnings };
};

const buildRunningAgentFields = (
  steps: StepSummary[],
  isDatabaseAutoClassification: boolean
): Pick<Agent, 'pct' | 'assets' | 'target' | 'eta'> => {
  const { assets, target, eta } = aggregateProgress(
    steps,
    isDatabaseAutoClassification
  );
  const pct = target > 0 ? Math.round((assets / target) * 100) : 0;

  return { pct, assets, target, eta };
};

const buildFinishedAgentFields = (
  steps: StepSummary[],
  isDatabaseAutoClassification: boolean,
  endDate?: number
): Pick<Agent, 'pct' | 'assets' | 'target' | 'eta' | 'finishedAt'> => {
  const tableProgress = isDatabaseAutoClassification
    ? steps[0]?.progress?.Table
    : undefined;
  const assets = tableProgress?.processed ?? aggregateStepTotals(steps).assets;
  const target =
    tableProgress?.processed !== undefined
      ? tableProgress.total ?? 0
      : Math.max(assets, 1);

  return {
    pct: 100,
    assets,
    target,
    eta: 0,
    finishedAt: endDate ? getShortRelativeTime(endDate) : undefined,
  };
};

const emptyAgentProgressFields = (): Pick<
  Agent,
  'pct' | 'assets' | 'target' | 'eta'
> => ({
  pct: 0,
  assets: 0,
  target: 0,
  eta: null,
});

// Runs render chronologically, oldest on the left. The window has to be taken newest-first and only
// then reversed — capping an already-ascending list would keep the five *oldest* runs. `filter` runs
// before `sort` so the sort works on its copy: `statuses` is `pipeline.pipelineStatuses`, whose `[0]`
// every other consumer reads as the latest run.
const buildRecentRuns = (statuses: PipelineStatus[]): AgentRecentRun[] =>
  statuses
    .filter(
      (status) =>
        status.pipelineState &&
        COMPLETED_PIPELINE_STATES.has(status.pipelineState)
    )
    .sort((a, b) => (b.timestamp ?? 0) - (a.timestamp ?? 0))
    .slice(0, RECENT_RUNS_LIMIT)
    .reverse()
    .map((status) => ({
      id: status.runId ?? String(status.timestamp),
      status: toRunStatus(status.pipelineState),
    }));

interface AgentProgressAndCounts {
  progressFields: Pick<
    Agent,
    'pct' | 'assets' | 'target' | 'eta' | 'finishedAt'
  >;
  errors: number;
  warnings: number;
}

const computeAgentProgressAndCounts = (
  latestStatus: PipelineStatus | undefined,
  uiStatus: UiAgentStatus,
  steps: StepSummary[],
  isDatabaseAutoClassification: boolean
): AgentProgressAndCounts => {
  let progressFields: AgentProgressAndCounts['progressFields'];

  if (!latestStatus || uiStatus === 'queued') {
    // A queued run has not started, so it has no counts and — crucially — is not 100% done.
    // `buildFinishedAgentFields` hardcodes `pct: 100`, which made a queued agent read as complete and
    // pulled the deployment card's "% complete across all agents" up with it.
    progressFields = emptyAgentProgressFields();
  } else if (uiStatus === 'running') {
    progressFields = buildRunningAgentFields(
      steps,
      isDatabaseAutoClassification
    );
  } else {
    progressFields = buildFinishedAgentFields(
      steps,
      isDatabaseAutoClassification,
      latestStatus.endDate
    );
  }

  const { errors, warnings } = latestStatus
    ? aggregateStepTotals(steps)
    : { errors: 0, warnings: 0 };

  return { progressFields, errors, warnings };
};

const isDatabaseClassification = (
  pipeline: IngestionPipeline,
  serviceCategory?: ServiceCategory
): boolean =>
  pipeline.pipelineType === PipelineType.AutoClassification &&
  (pipeline.service?.type
    ? pipeline.service.type === 'databaseService'
    : serviceCategory === ServiceCategory.DATABASE_SERVICES);

const getPipelineUiStatus = (
  latestStatus: PipelineStatus | undefined,
  isDatabaseAutoClassification: boolean
): UiAgentStatus => {
  const agentStatus = getAgentStatusLabelFromStatus(
    latestStatus?.pipelineState
  );
  let uiStatus: UiAgentStatus = latestStatus?.pipelineState
    ? toUiAgentStatus(agentStatus)
    : 'none';
  if (
    isDatabaseAutoClassification &&
    latestStatus?.pipelineState === PipelineState.PartialSuccess
  ) {
    uiStatus = 'partial';
  }

  return uiStatus;
};

export const mapPipelineToAgent = (
  pipeline: IngestionPipeline,
  serviceCategory?: ServiceCategory
): Agent => {
  const isDatabaseAutoClassification = isDatabaseClassification(
    pipeline,
    serviceCategory
  );
  const agentType = getAgentTypeFromPipelineType(pipeline.pipelineType);
  const { unit, verb } = getAgentUnitVerb(pipeline.pipelineType);
  const latestStatus = pipeline.pipelineStatuses?.[0];
  const uiStatus = getPipelineUiStatus(
    latestStatus,
    isDatabaseAutoClassification
  );
  const steps = latestStatus?.status ?? [];

  const { progressFields, errors, warnings } = computeAgentProgressAndCounts(
    latestStatus,
    uiStatus,
    steps,
    isDatabaseAutoClassification
  );

  return {
    id: pipeline.id ?? pipeline.fullyQualifiedName ?? pipeline.name,
    fqn: pipeline.fullyQualifiedName ?? pipeline.name,
    pipelineType: pipeline.pipelineType,
    isDatabaseAutoClassification,
    name: pipeline.displayName ?? pipeline.name,
    type: agentType,
    unit,
    verb,
    status: uiStatus,
    enabled: pipeline.enabled,
    deployed: pipeline.deployed,
    errors,
    warnings,
    schedule: pipeline.airflowConfig?.scheduleInterval,
    scheduleTimezone:
      pipeline.airflowConfig?.pipelineTimezone ?? DEFAULT_PIPELINE_TIMEZONE,
    recentRuns: buildRecentRuns(pipeline.pipelineStatuses ?? []),
    currentRunId: pipeline.pipelineStatuses?.[0]?.runId,
    lastRunAt: latestStatus?.timestamp,
    ...progressFields,
  };
};

const sumStepField = (steps: StepSummary[], field: keyof StepSummary): number =>
  steps.reduce((sum, step) => sum + ((step[field] as number) ?? 0), 0);

// Row counts are the same rows seen by each step, failures are per step — see `maxStepField`.
const buildRunTotals = (
  steps: StepSummary[],
  isDatabaseAutoClassification: boolean
): RunTotals => ({
  records:
    (isDatabaseAutoClassification
      ? steps[0]?.progress?.Table?.processed
      : undefined) ?? maxStepField(steps, 'records'),
  filtered: maxStepField(steps, 'filtered'),
  updated: maxStepField(steps, 'updated_records'),
  warnings: sumStepField(steps, 'warnings'),
  errors: sumStepField(steps, 'errors'),
});

const resolveRunStepStatus = (
  records: number,
  filtered: number,
  errors: number,
  warnings: number
): RunStatus => {
  let result: RunStatus;
  if (errors > 0) {
    result = records > 0 ? 'partial' : 'failed';
  } else if (warnings > 0) {
    result = 'partial';
  } else if (records === 0 && filtered === 0) {
    result = 'skipped';
  } else {
    result = 'success';
  }

  return result;
};

const buildStepAttention = (step: StepSummary): RunAttention | undefined => {
  const firstFailure = step.failures?.[0];
  let result: RunAttention | undefined;

  if (firstFailure) {
    result = {
      severity: 'error',
      title: firstFailure.name,
      message: firstFailure.error,
      hint: undefined,
      ...(firstFailure.stackTrace
        ? { stackTrace: firstFailure.stackTrace }
        : {}),
    };
  }

  return result;
};

export const mapStepSummaryToRunStep = (step: StepSummary): RunStep => {
  const records = step.records ?? 0;
  const filtered = step.filtered ?? 0;
  const updated = step.updated_records ?? 0;
  const warnings = step.warnings ?? 0;
  const errors = step.errors ?? 0;

  return {
    name: step.name,
    status: resolveRunStepStatus(records, filtered, errors, warnings),
    records,
    filtered,
    updated,
    warnings,
    errors,
    attention: buildStepAttention(step),
  };
};

export const mapPipelineStatusToRun = (
  status: PipelineStatus,
  isDatabaseAutoClassification = false
): AgentRun => {
  const steps = status.status ?? [];
  const startedAtMillis = status.startDate ?? status.timestamp;
  const durationMs =
    status.endDate && status.startDate
      ? status.endDate - status.startDate
      : undefined;

  return {
    id: status.runId ?? String(status.timestamp),
    runId: status.runId,
    status: toRunStatus(status.pipelineState),
    startedAt: startedAtMillis
      ? customFormatDateTime(startedAtMillis, RUN_STARTED_AT_FORMAT)
      : '',
    durationMs,
    totals: buildRunTotals(steps, isDatabaseAutoClassification),
    steps: steps.map(mapStepSummaryToRunStep),
  };
};

const LOG_LEADING_LEVEL_PATTERN = /^\[?(INFO|WARNING|WARN|ERROR|DEBUG)\]?\s*/i;

const parseLogLine = (line: string): LogLine => {
  const timestampMatch = line.match(LOG_TIMESTAMP_PATTERN);
  const time = timestampMatch ? timestampMatch[1] : '';
  const levelMatch = line.match(LOG_LEVEL_PATTERN);
  const level: LogLevel = levelMatch
    ? LOG_LEVEL_TOKEN_TO_LEVEL[levelMatch[1].toUpperCase()] ?? 'info'
    : 'info';
  const afterTimestamp = timestampMatch
    ? line.slice(timestampMatch[0].length).trim()
    : line.trim();
  const remainder = afterTimestamp.replace(LOG_LEADING_LEVEL_PATTERN, '');

  return { time, level, text: remainder || line };
};

export const parseLogLines = (raw: string): LogLine[] =>
  raw
    .split('\n')
    .filter((line) => line.trim().length > 0)
    .map(parseLogLine);

export { getLogTaskFieldForType } from '../../../utils/IngestionLogsUtils';
