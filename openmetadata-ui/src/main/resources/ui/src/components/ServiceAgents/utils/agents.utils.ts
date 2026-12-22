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

import {
  BookClosed,
  Code01,
  Database,
  Grid01,
  LayersThree01,
  PlatformLineage,
  Shield01,
  Sparkle,
  Zap,
} from '@openmetadata/ui-core-components/icons';
import { TFunction } from 'i18next';
import { PIPELINE_SERVICE_PLATFORM } from '../../../constants/ServiceType.constant';
import { convertSecondsToHumanReadableFormat } from '../../../utils/date-time/DateTimeUtils';
import {
  Agent,
  AgentActionPermissions,
  AgentStatus,
  RunStatus,
} from '../AgentsPage.interface';

// Safe default while permissions are unresolved — actions stay hidden until an
// explicit permission set is provided.
export const NO_AGENT_PERMISSIONS: AgentActionPermissions = {
  trigger: false,
  edit: false,
  delete: false,
};

export const ALL_AGENT_PERMISSIONS: AgentActionPermissions = {
  trigger: true,
  edit: true,
  delete: true,
};

/** A running or queued agent has a run in flight. */
export const isAgentActive = (status?: AgentStatus): boolean =>
  status === 'running' || status === 'queued';

// Single source of truth for every run entry point. An agent that is already
// running or queued must not be triggerable again — a second trigger would
// queue a duplicate run behind the one still waiting. A paused agent is not
// triggerable either; `enabled` defaults to true in the IngestionPipeline
// schema, so only an explicit false means paused. Nor is an agent that was
// never deployed: Airflow has nothing to run until it is. `deployed` is left
// unset on platforms that run without a deploy, so this applies to Airflow only.
export const canRunAgent = (
  agent: Agent,
  permissions: AgentActionPermissions = NO_AGENT_PERMISSIONS
): boolean =>
  permissions.trigger &&
  agent.enabled !== false &&
  agent.deployed !== false &&
  !isAgentActive(agent.status);

// Only Airflow runs a pipeline from what deploy put there. Other platforms
// (Kubernetes runs a Job with the saved config inline) can run an undeployed
// agent, so their deploy state must not hide Run or show the badge. Until the
// status request names the platform it is 'unknown', and Airflow's rule holds,
// so Run never shows on an agent that might not be able to run.
export const isDeployRequiredToRun = (platform?: string): boolean =>
  !platform || platform === 'unknown' || platform === PIPELINE_SERVICE_PLATFORM;

// Deploy takes Run's place on an agent that was never deployed.
export const shouldShowDeployInsteadOfRun = (
  agent: Agent,
  permissions: AgentActionPermissions = NO_AGENT_PERMISSIONS
): boolean => permissions.edit && agent.deployed === false;

export const fmtNum = (n: number): string => n.toLocaleString();

export type EtaState = 'idle' | 'wrapping' | 'seconds' | 'duration';

export interface EtaInfo {
  state: EtaState;
  value?: number;
  /** Pre-formatted multi-unit duration, e.g. `17h 41m`. Set only for the `duration` state. */
  duration?: string;
}

export const getEtaInfo = (s: number | null): EtaInfo => {
  let result: EtaInfo = { state: 'idle' };
  if (s !== null) {
    if (s <= 0) {
      result = { state: 'wrapping' };
    } else if (s < 60) {
      result = { state: 'seconds', value: s };
    } else {
      // Anything past a minute rolls up into hours/days rather than reading as "~1061 min left".
      // Capped at two units so a long ETA stays glanceable.
      result = {
        state: 'duration',
        duration: convertSecondsToHumanReadableFormat(s, 2),
      };
    }
  }

  return result;
};

export const UNIT_LABEL_KEY: Record<string, string> = {
  queries: 'label.query-plural-lowercase',
  assets: 'label.asset-plural-lowercase',
  models: 'label.model-plural-lowercase',
};

export const UNIT_VERB_LABEL_KEY: Record<string, string> = {
  scanned: 'label.queries-scanned',
  processed: 'label.queries-processed',
  ingested: 'label.assets-ingested',
  profiled: 'label.assets-profiled',
  parsed: 'label.models-parsed',
};

export const getUnitLabelKey = (unit: string): string =>
  UNIT_LABEL_KEY[unit] ?? 'label.asset-plural-lowercase';

export const getUnitVerbLabelKey = (verb: string): string =>
  UNIT_VERB_LABEL_KEY[verb] ?? 'label.assets-ingested';

// An agent shows its last completed run's metric once it has succeeded, or
// (for an agent that has never run in this session) once it has some history
// to report — either processed assets or a recorded finish time.
export const shouldShowLastRunMetric = (
  agent: Agent,
  isSuccess: boolean,
  isNone: boolean
): boolean => {
  const showTerminalClassification =
    Boolean(agent.isDatabaseAutoClassification) &&
    ['partial', 'failed'].includes(agent.status);
  const hasPreviousRun =
    isNone && (agent.assets > 0 || Boolean(agent.finishedAt));

  return isSuccess || showTerminalClassification || hasPreviousRun;
};

export const getFinishedSuffix = (agent: Agent, t: TFunction): string =>
  agent.finishedAt
    ? ` · ${t('label.finished-lowercase')} ${agent.finishedAt}`
    : '';

const EM_DASH = '—';

export const formatEtaLong = (info: EtaInfo, t: TFunction): string => {
  const byState: Record<EtaState, string> = {
    idle: EM_DASH,
    wrapping: t('label.wrapping-up'),
    seconds: t('message.seconds-left', { count: info.value }),
    duration: t('message.duration-left', { duration: info.duration }),
  };

  return byState[info.state];
};

export const formatEtaShort = (info: EtaInfo, t: TFunction): string => {
  const byState: Record<EtaState, string> = {
    idle: EM_DASH,
    wrapping: t('label.wrapping-up'),
    seconds: t('message.seconds-short', { count: info.value }),
    // The formatted duration already carries its own h/m/s suffixes, so it needs no wrapper copy.
    duration: info.duration ?? EM_DASH,
  };

  return byState[info.state];
};

export const AGENT_TYPE_ICON: Record<string, SvgComponent> = {
  Metadata: Database,
  Usage: Zap,
  Profiler: Grid01,
  Lineage: PlatformLineage,
  'Auto Classification': Sparkle,
  dbt: Code01,
  Tier: LayersThree01,
  Documentation: BookClosed,
  'Data Quality': Shield01,
};

export const AGENT_TYPE_LABEL_KEY: Record<string, string> = {
  Metadata: 'label.metadata',
  Usage: 'label.usage',
  Profiler: 'label.profiler',
  Lineage: 'label.lineage',
  'Auto Classification': 'label.auto-classification',
  dbt: 'label.dbt-lowercase',
  Tier: 'label.tier',
  Documentation: 'label.documentation',
  'Data Quality': 'label.data-quality',
};

export const getAgentTypeLabelKey = (type: string): string =>
  AGENT_TYPE_LABEL_KEY[type] ?? 'label.metadata';

export type AgentBadgeColor =
  | 'brand'
  | 'error'
  | 'gray'
  | 'success'
  | 'warning';

export interface PillMeta {
  color: AgentBadgeColor;
  pulse?: boolean;
}

export const STATUS_PILL_META: Record<AgentStatus, PillMeta> = {
  running: { color: 'brand', pulse: true },
  success: { color: 'success' },
  partial: { color: 'warning' },
  failed: { color: 'error' },
  stopped: { color: 'warning' },
  queued: { color: 'gray' },
  none: { color: 'gray' },
};

export interface RunMeta {
  labelKey: string;
  color: AgentBadgeColor;
  barClassName: string;
  textClassName: string;
}

export const RUN_META: Record<RunStatus, RunMeta> = {
  success: {
    labelKey: 'label.success',
    color: 'success',
    barClassName: 'tw:bg-utility-success-500',
    textClassName: 'tw:text-utility-success-700',
  },
  partial: {
    labelKey: 'label.partial-success',
    color: 'warning',
    barClassName: 'tw:bg-utility-warning-500',
    textClassName: 'tw:text-utility-warning-700',
  },
  failed: {
    labelKey: 'label.failed',
    color: 'error',
    barClassName: 'tw:bg-utility-error-500',
    textClassName: 'tw:text-utility-error-700',
  },
  running: {
    labelKey: 'label.running',
    color: 'brand',
    barClassName: 'tw:bg-utility-brand-500',
    textClassName: 'tw:text-utility-brand-700',
  },
  skipped: {
    labelKey: 'label.did-not-run',
    color: 'gray',
    barClassName: 'tw:bg-utility-gray-300',
    textClassName: 'tw:text-quaternary',
  },
};

export const RUN_DOT_CLASS: Record<string, string> = {
  failed: 'tw:bg-utility-error-500',
  partial: 'tw:bg-utility-warning-500',
  success: 'tw:bg-utility-success-500',
  skipped: 'tw:bg-utility-gray-300',
};

const IDLE_ICON_CLASS = 'tw:text-fg-quaternary';

export const AGENT_ICON_CLASS: Record<AgentStatus, string> = {
  running: 'tw:text-fg-brand-primary',
  failed: 'tw:text-fg-error-primary',
  success: 'tw:text-fg-success-primary',
  partial: 'tw:text-fg-warning-primary',
  stopped: IDLE_ICON_CLASS,
  queued: IDLE_ICON_CLASS,
  none: IDLE_ICON_CLASS,
};
