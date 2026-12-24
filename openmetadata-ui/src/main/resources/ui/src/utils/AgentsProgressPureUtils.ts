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

import { Agent } from '../components/ServiceAgents/AgentsPage.interface';
import {
  GlobalCounter,
  ProgressNode,
  ProgressUpdate,
  ProgressUpdateType,
} from '../generated/entity/services/ingestionPipelines/serviceProgressEvent';
import { getShortRelativeTime } from './date-time/DateTimeUtils';

export type AgentFields =
  | 'status'
  | 'pct'
  | 'assets'
  | 'restored'
  | 'target'
  | 'eta'
  | 'finishedAt';

export const isTerminalProgressUpdate = (
  updateType: ProgressUpdateType
): boolean =>
  updateType === ProgressUpdateType.PipelineComplete ||
  updateType === ProgressUpdateType.Error;

export const sumGlobalCounters = (counters: GlobalCounter[]): number =>
  counters.reduce((sum, counter) => sum + (counter.done ?? 0), 0);

export const sumLeafProcessed = (node: ProgressNode): number =>
  node.children?.length
    ? node.children.reduce((sum, child) => sum + sumLeafProcessed(child), 0)
    : node.processed ?? 0;

const computeAssets = (agent: Agent, update: ProgressUpdate): number => {
  let candidate = agent.assets;
  if (
    update.totalAssetsIngested !== undefined &&
    update.totalAssetsIngested !== null
  ) {
    candidate = update.totalAssetsIngested;
  } else if (update.globalCounters?.length) {
    candidate = sumGlobalCounters(update.globalCounters);
  } else if (update.progress) {
    candidate = sumLeafProcessed(update.progress);
  }

  return agent.isDatabaseAutoClassification
    ? candidate
    : Math.max(candidate, agent.assets);
};

/**
 * Sum of every counter's `total`, but only when all totals are known. Returns
 * null when there are no counters or any total is still unknown, so callers can
 * distinguish "no reliable target yet" from a genuine zero.
 */
const sumKnownCounterTotals = (counters?: GlobalCounter[]): number | null =>
  counters?.length &&
  counters.every(
    (counter) => counter.total !== null && counter.total !== undefined
  )
    ? counters.reduce((sum, counter) => sum + (counter.total ?? 0), 0)
    : null;

const computeTarget = (
  agent: Agent,
  update: ProgressUpdate,
  assets: number
): number => {
  const knownTotal = sumKnownCounterTotals(update.globalCounters);
  let target = agent.target;
  if (knownTotal !== null) {
    target = knownTotal;
  } else if (
    !agent.isDatabaseAutoClassification &&
    target === 0 &&
    assets > 0
  ) {
    target = Math.max(assets, 1);
  }

  return target;
};

/**
 * Progress percentage is derived purely from globalCounters (done vs total),
 * never from totalAssetsIngested. The two live on different scales — done/total
 * count entities that survive scope pruning, while totalAssetsIngested counts
 * leaf assets — so mixing them yields a misleading percentage. Falls back to the
 * previous pct when counters are absent or their totals are not all known, and
 * stays monotonic for agents without checkpoint recovery.
 */
const computeProgressPct = (agent: Agent, update: ProgressUpdate): number => {
  const counters = update.globalCounters ?? [];
  const total = sumKnownCounterTotals(counters);
  let raw = agent.pct;
  if (total !== null && total > 0) {
    raw = Math.min(
      100,
      Math.round((sumGlobalCounters(counters) / total) * 100)
    );
  }

  return agent.isDatabaseAutoClassification ? raw : Math.max(raw, agent.pct);
};

const computeEta = (agent: Agent, update: ProgressUpdate): number | null =>
  update.estimatedSecondsRemaining === undefined
    ? agent.eta
    : update.estimatedSecondsRemaining;

const buildRunningFields = (
  agent: Agent,
  update: ProgressUpdate
): Pick<Agent, AgentFields> => {
  const assets = computeAssets(agent, update);
  const target = computeTarget(agent, update, assets);
  const table = update.globalCounters?.find(
    (counter) => counter.entityType === 'Table'
  );
  const restored = table ? table.restored ?? 0 : agent.restored;
  const unknownTableTotal =
    agent.isDatabaseAutoClassification && table && table.total == null;

  return {
    status: 'running',
    pct: unknownTableTotal ? 0 : computeProgressPct(agent, update),
    assets,
    restored: agent.isDatabaseAutoClassification ? restored : undefined,
    target: unknownTableTotal ? 0 : target,
    eta: computeEta(agent, update),
    finishedAt: undefined,
  };
};

const buildCompletedFields = (
  agent: Agent,
  update: ProgressUpdate
): Pick<Agent, AgentFields> => {
  const assets = computeAssets(agent, update);

  return {
    status: agent.isDatabaseAutoClassification ? agent.status : 'success',
    pct: 100,
    assets,
    target: Math.max(assets, 1),
    eta: 0,
    finishedAt: getShortRelativeTime(update.timestamp),
  };
};

const buildFailedFields = (
  agent: Agent,
  update: ProgressUpdate
): Pick<Agent, AgentFields> => {
  const assets = computeAssets(agent, update);
  const target = computeTarget(agent, update, assets);

  return {
    status: 'failed',
    pct: agent.pct,
    assets,
    target,
    eta: null,
    finishedAt: getShortRelativeTime(update.timestamp),
  };
};

/**
 * Applies one SSE progress update to an agent view-model. Pure: never mutates
 * the input agent, no I/O. Errors/warnings are intentionally untouched — the
 * stream payload carries no such counts; they are reconciled from
 * pipelineStatuses once every run has finished.
 */
export const applyProgressToAgent = (
  agent: Agent,
  update: ProgressUpdate
): Agent => {
  let fields;
  if (update.updateType === ProgressUpdateType.PipelineComplete) {
    fields = buildCompletedFields(agent, update);
  } else if (update.updateType === ProgressUpdateType.Error) {
    fields = buildFailedFields(agent, update);
  } else {
    fields = buildRunningFields(agent, update);
  }

  // The event names the run it belongs to, which is how a run that started
  // while the page was open becomes tailable without refetching the pipeline.
  return { ...agent, ...fields, currentRunId: update.runId };
};

/**
 * Resets the live-progress fields of an agent when a new run starts, so the
 * previous run's counters never bleed into the new run's bar.
 */
export const resetAgentProgress = (agent: Agent): Agent => ({
  ...agent,
  pct: 0,
  assets: 0,
  restored: undefined,
  target: 0,
  errors: agent.isDatabaseAutoClassification ? 0 : agent.errors,
  warnings: agent.isDatabaseAutoClassification ? 0 : agent.warnings,
  eta: null,
  finishedAt: undefined,
});
