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

import { ReactNode } from 'react';
import { PipelineType } from '../../generated/entity/services/ingestionPipelines/ingestionPipeline';

export type AgentStatus =
  | 'running'
  | 'success'
  | 'partial'
  | 'failed'
  | 'stopped'
  | 'queued'
  | 'none';

export type RunStatus =
  | 'success'
  | 'partial'
  | 'failed'
  | 'running'
  | 'skipped';

export type AgentTab = 'metadata' | 'ai';

export type LogLevel = 'info' | 'warn' | 'error' | 'debug';

export interface AgentRecentRun {
  id: string;
  status: RunStatus;
}

export interface AgentActionPermissions {
  trigger: boolean;
  edit: boolean;
  delete: boolean;
}

export interface Agent {
  id: string;
  fqn: string;
  pipelineType: PipelineType;
  isDatabaseAutoClassification?: boolean;
  name: string;
  type: string;
  unit: string;
  verb: string;
  status: AgentStatus;
  pct: number;
  eta: number | null;
  assets: number;
  restored?: number;
  target: number;
  errors: number;
  warnings: number;
  recentRuns: AgentRecentRun[];
  // Latest run of any state, including the one in progress — `recentRuns` only
  // keeps completed runs, so it cannot identify a run that is still going. This
  // is what binds the log tail to a run.
  currentRunId?: string;
  schedule?: string;
  scheduleTimezone?: string;
  after?: string;
  finishedAt?: string;
  /**
   * Epoch ms of the run every count above describes, so consumers comparing two agents can tell
   * whose numbers are newer. `finishedAt` cannot serve: it is a pre-formatted relative string and is
   * absent while a run is in flight.
   */
  lastRunAt?: number;
  enabled?: boolean;
  /**
   * False when the saved configuration has never reached the pipeline service.
   * Unset on platforms other than Airflow, which can run an agent without a deploy.
   */
  deployed?: boolean;
  /** True when the service connection sets filters this agent holds differently. */
  filtersDifferFromConnection?: boolean;
}

export interface AgentsState {
  metadata: Agent[];
  ai: Agent[];
}

export interface RunAttention {
  severity: 'error' | 'warning';
  title: string;
  message: string;
  hint?: string;
  stackTrace?: string;
}

export interface RunStep {
  name: string;
  status: RunStatus;
  records: number;
  filtered: number;
  updated: number;
  warnings: number;
  errors: number;
  attention?: RunAttention;
}

export interface RunTotals {
  records: number;
  filtered: number;
  updated: number;
  warnings: number;
  errors: number;
}

export interface AgentRun {
  id: string;
  // The server run id. Absent when the status carries none; `id` is then a timestamp the
  // run-scoped logs endpoint cannot address.
  runId?: string;
  status: RunStatus;
  startedAt: string;
  durationMs?: number;
  totals: RunTotals;
  steps: RunStep[];
}

/**
 * Renders an extra action (e.g. a plugin's "diagnose" button) in the header of
 * a run that failed or partly failed. Receives a callback that closes the
 * run history drawer.
 */
export type RenderRunAction = (
  agent: Agent,
  run: AgentRun,
  onClose: () => void
) => ReactNode;

export interface LogLine {
  time: string;
  level: LogLevel;
  text: string;
}

export interface BreadcrumbItem {
  label: string;
  isLink: boolean;
}

export interface ServiceInfo {
  name: string;
  typeLabel: string;
  iconSrc: string;
  breadcrumb: BreadcrumbItem[];
}
