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

import { Box, ProgressBarBase } from '@openmetadata/ui-core-components';
import { Check, StatusRunning } from '@openmetadata/ui-core-components/icons';
import { TFunction } from 'i18next';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { PipelineType } from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { Agent } from '../AgentsPage.interface';
import { fmtNum, formatEtaShort, getEtaInfo } from '../utils/agents.utils';

interface DeploymentSummaryCardProps {
  agents: Agent[];
  /**
   * How many agents the service has in total, when the caller knows it. `agents` is one page of a
   * paginated — and filterable — list, so without this the card would present a page as the whole
   * deployment ("8 of 12 finished" beside a tab badge reading 30). Agents outside the page count as
   * unfinished, making the summary a lower bound rather than an overstatement.
   */
  totalAgents?: number;
}

interface SummaryStatProps {
  label: string;
  testId?: string;
  tone?: 'error' | 'ok' | 'neutral';
  value: string;
}

const STAT_VALUE_CLASS: Record<string, string> = {
  error: 'tw:text-error-primary',
  ok: 'tw:text-success-primary',
  neutral: 'tw:text-primary',
};

interface AgentCounts {
  done: number;
  failed: number;
  partial: number;
  // Stopped runs ended without finishing: not queued, and not holding the banner in progress.
  stopped: number;
  queued: number;
  running: number;
  total: number;
}

function getActiveAgents(agents: Agent[]): Agent[] {
  // Agents with status 'none' have never run — they are not part of any
  // deployment and must not surface as queued/in-progress in the banner.
  return agents.filter((a) => a.status !== 'none');
}

function getAgentCounts(
  activeAgents: Agent[],
  neverRunOnPage: number,
  totalAgents: number | undefined
): AgentCounts {
  // Denominator counts the agents this page cannot see; the render gate below stays on the page's own
  // active agents, so a service whose agents have all never run still shows nothing. `totalAgents`
  // includes the page's never-run agents, which would otherwise surface as "queued" forever.
  const total = Math.max(
    activeAgents.length,
    (totalAgents ?? 0) - neverRunOnPage
  );
  const running = activeAgents.filter((a) => a.status === 'running').length;
  const done = activeAgents.filter((a) => a.status === 'success').length;
  const failed = activeAgents.filter((a) => a.status === 'failed').length;
  const partial = activeAgents.filter((a) => a.status === 'partial').length;
  const stopped = activeAgents.filter((a) => a.status === 'stopped').length;
  const queued = total - done - running - failed - partial - stopped;

  return { done, failed, partial, queued, running, stopped, total };
}

// Assets ingested reflects only the Metadata agent — other agents count
// different units (queries, models) or profile existing assets rather than
// ingesting new ones.
//
// Of several Metadata agents, the newest run wins rather than their sum: each agent's `assets` is
// already its own latest-run figure, so adding them reports the same catalog two or three times
// over — most visibly after re-running one pipeline. A running run carries a fresh timestamp, so
// it takes precedence while it is in flight. (Metadata pipelines with disjoint filters do ingest
// different assets, and this under-reports that case; the card is a deployment snapshot, not an
// all-time total.)
function getLatestMetadataAssets(activeAgents: Agent[]): number {
  const latestMetadataAgent = activeAgents
    .filter(
      (a) =>
        // A queued agent's run has not started, so it has nothing to report; picking it because it is
        // "newest" would blank the figure the moment the next run is scheduled.
        a.pipelineType === PipelineType.Metadata && a.status !== 'queued'
    )
    .reduce<Agent | undefined>((latest, a) => {
      const isNewerRun =
        !latest || (a.lastRunAt ?? 0) > (latest.lastRunAt ?? 0);

      return isNewerRun ? a : latest;
    }, undefined);

  return latestMetadataAgent?.assets ?? 0;
}

function getTotalErrors(activeAgents: Agent[]): number {
  return activeAgents.reduce((sum, a) => sum + a.errors, 0);
}

function getMaxEta(activeAgents: Agent[]): number | null {
  const etas = activeAgents
    .filter((a) => a.status === 'running' && a.eta !== null)
    .map((a) => a.eta as number);

  return etas.length ? Math.max(...etas) : null;
}

function getOverallPercent(activeAgents: Agent[], total: number): number {
  return total > 0
    ? Math.round(activeAgents.reduce((sum, a) => sum + a.pct, 0) / total)
    : 0;
}

function isAllDone(counts: AgentCounts): boolean {
  return (
    counts.running === 0 &&
    counts.done + counts.failed + counts.partial + counts.stopped ===
      counts.total
  );
}

function getFailedSuffix(failed: number, t: TFunction): string {
  return failed > 0 ? ` · ${failed} ${t('label.failed-lowercase')}` : '';
}

function getStoppedSuffix(stopped: number, t: TFunction): string {
  return stopped > 0 ? ` · ${stopped} ${t('label.stopped-lowercase')}` : '';
}

function getAttentionSuffix(counts: AgentCounts, t: TFunction): string {
  const stoppedSuffix = getStoppedSuffix(counts.stopped, t);
  const attention = counts.failed + counts.partial;
  if (attention > 0) {
    return ` · ${attention} ${t('label.need-attention')}${stoppedSuffix}`;
  }

  return stoppedSuffix || ` · ${t('message.everything-healthy')}`;
}

function getSubtitle(
  allDone: boolean,
  counts: AgentCounts,
  t: TFunction
): string {
  if (allDone) {
    return t('message.agents-finished-summary', {
      attentionSuffix: getAttentionSuffix(counts, t),
      done: counts.done,
      total: counts.total,
    });
  }

  const partialSuffix =
    counts.partial > 0
      ? ` · ${counts.partial} ${t('label.partial-success-lowercase')}`
      : '';

  return t('message.agents-deploy-progress', {
    done: counts.done,
    failedSuffix: `${getFailedSuffix(counts.failed, t)}${getStoppedSuffix(
      counts.stopped,
      t
    )}${partialSuffix}`,
    queued: counts.queued,
    running: counts.running,
  });
}

const SummaryStat: FC<SummaryStatProps> = ({
  label,
  testId,
  tone = 'neutral',
  value,
}) => (
  <div className="tw:text-right" data-testid={testId}>
    <div
      className={`tw:text-[22px] tw:font-bold tw:tracking-tight tw:tabular-nums ${STAT_VALUE_CLASS[tone]}`}>
      {value}
    </div>
    <div className="tw:text-xs tw:text-tertiary">{label}</div>
  </div>
);

const DeploymentSummaryCard: FC<DeploymentSummaryCardProps> = ({
  agents,
  totalAgents,
}) => {
  const { t } = useTranslation();
  const activeAgents = getActiveAgents(agents);
  const counts = getAgentCounts(
    activeAgents,
    agents.length - activeAgents.length,
    totalAgents
  );
  const { total } = counts;
  const assets = getLatestMetadataAssets(activeAgents);
  const errors = getTotalErrors(activeAgents);
  const maxEta = getMaxEta(activeAgents);
  const overall = getOverallPercent(activeAgents, total);
  const allDone = isAllDone(counts);

  if (activeAgents.length === 0) {
    return null;
  }

  const etaDisplay = formatEtaShort(getEtaInfo(maxEta), t);
  const subtitle = getSubtitle(allDone, counts, t);

  function renderStatusIcon() {
    return allDone ? (
      <Check size={22} />
    ) : (
      <StatusRunning className="tw:animate-spin tw:text-fg-white" size={22} />
    );
  }

  function renderProgressSection() {
    if (allDone) {
      return null;
    }

    return (
      <div className="tw:mt-4" data-testid="deployment-progress-bar">
        <ProgressBarBase
          className="tw:h-2 tw:rounded-full tw:bg-tertiary"
          progressClassName="tw:rounded-full tw:bg-brand-solid tw:duration-700"
          value={overall}
        />
        <Box
          className="tw:mt-2 tw:text-xs tw:font-medium tw:text-quaternary"
          justify="between">
          <span>
            {t('message.percent-complete-all-agents', { percent: overall })}
          </span>
          <span>{t('message.leave-page-ingestion-continues')}</span>
        </Box>
      </div>
    );
  }

  return (
    <div
      className={`tw:rounded-2xl tw:border tw:p-5 ${
        allDone
          ? 'tw:border-utility-success-200 tw:bg-success-primary'
          : 'tw:border-utility-brand-200 tw:bg-linear-to-b tw:from-brand-25 tw:to-bg-primary tw:dark:from-bg-brand-primary_alt'
      }`}
      data-testid="deployment-summary-card">
      <Box align="center" className="tw:gap-3.5">
        <span
          className={`tw:grid tw:size-11 tw:shrink-0 tw:place-items-center tw:rounded-xl tw:text-fg-white ${
            allDone ? 'tw:bg-utility-success-500' : 'tw:bg-brand-solid'
          }`}>
          {renderStatusIcon()}
        </span>

        <div className="tw:flex-1">
          <div
            className="tw:text-lg tw:font-bold tw:tracking-tight tw:text-primary"
            data-testid="deployment-summary-title">
            {allDone
              ? t('label.deployment-complete')
              : t('message.agents-deploying-ingesting')}
          </div>
          <div
            className="tw:mt-0.5 tw:text-sm tw:text-tertiary"
            data-testid="deployment-summary-subtitle">
            {subtitle}
          </div>
        </div>

        <Box align="center" className="tw:gap-6">
          <SummaryStat
            label={t('label.assets-ingested')}
            testId="summary-assets-ingested"
            value={fmtNum(assets)}
          />
          <SummaryStat
            label={t('label.error-plural-lowercase')}
            testId="summary-errors"
            tone={errors > 0 ? 'error' : 'ok'}
            value={fmtNum(errors)}
          />
          {!allDone && (
            <SummaryStat
              label={t('label.est-remaining')}
              testId="summary-eta-remaining"
              value={etaDisplay}
            />
          )}
        </Box>
      </Box>

      {renderProgressSection()}
    </div>
  );
};

export default DeploymentSummaryCard;
