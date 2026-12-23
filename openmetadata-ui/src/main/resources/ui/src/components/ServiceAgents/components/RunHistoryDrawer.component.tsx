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
  Badge,
  Box,
  Button,
  Card,
  SlideoutMenu,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  AlignLeft,
  LinkExternal01,
  PlayFilled,
} from '@openmetadata/ui-core-components/icons';
import { isEmpty, isUndefined } from 'lodash';
import {
  FC,
  ReactNode,
  useCallback,
  useEffect,
  useId,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import {
  formatDuration,
  getUtcOffsetLabel,
} from '../../../utils/date-time/DateTimeUtils';
import NoDataPlaceholder from '../../common/EmptyPlaceholder/NoDataPlaceholder';
import {
  Agent,
  AgentActionPermissions,
  AgentRun,
  RenderRunAction,
  RunStatus,
} from '../AgentsPage.interface';
import { useAgentActionAvailability } from '../hooks/useAgentActionAvailability';
import { useAgentRuns } from '../hooks/useAgentRuns';
import {
  AGENT_TYPE_ICON,
  canRunAgent,
  fmtNum,
  RUN_META,
} from '../utils/agents.utils';
import RunGlyph from './RunGlyph.component';
import RunStepRow from './RunStepRow.component';

// ---- stat tile ----
interface StatTileProps {
  value: string;
  label: string;
  testId?: string;
  tone?: 'error' | 'warn' | 'ok';
}

const STAT_TONE_CLASS: Record<string, string> = {
  error: 'tw:text-error-primary',
  warn: 'tw:text-utility-warning-700',
  ok: 'tw:text-utility-success-700',
};

const StatTile: FC<StatTileProps> = ({ value, label, testId, tone }) => (
  <Card
    className="tw:flex-1 tw:rounded-xl tw:border tw:border-secondary tw:bg-primary tw:px-3.5 tw:py-3"
    data-testid={testId}
    variant="ghost">
    <div
      className={`tw:text-xl tw:font-bold tw:leading-tight tw:tracking-tight tw:tabular-nums ${
        (tone && STAT_TONE_CLASS[tone]) ?? 'tw:text-primary'
      }`}>
      {value}
    </div>
    <div className="tw:mt-0.5 tw:text-xs tw:leading-tight tw:text-tertiary">
      {label}
    </div>
  </Card>
);

// ---- run history rail ----
interface RunHistoryProps {
  runs: AgentRun[];
  selectedId?: string;
  onSelect: (id: string) => void;
}

const RunHistory: FC<RunHistoryProps> = ({ runs, selectedId, onSelect }) => {
  const { t } = useTranslation();
  const railRef = useRef<HTMLDivElement>(null);
  const selectedRef = useRef<HTMLButtonElement>(null);

  // The rail only fits four or five of the ten cards, and the default selection is the newest run —
  // which is now the rightmost card, outside the initial scroll window. Drive `scrollLeft` directly
  // instead of `scrollIntoView`: the drawer body is `overflow-y-auto`, so `scrollIntoView` would also
  // move it vertically.
  useEffect(() => {
    const rail = railRef.current;
    const card = selectedRef.current;

    if (!rail || !card) {
      return;
    }

    rail.scrollLeft =
      card.offsetLeft - (rail.clientWidth - card.clientWidth) / 2;
  }, [runs, selectedId]);

  return (
    <Box
      className="tw:shrink-0 tw:gap-2 tw:overflow-x-auto tw:pb-1"
      ref={railRef}>
      {runs.map((r) => {
        const m = RUN_META[r.status];
        const label = t(m.labelKey);
        const isSelected = r.id === selectedId;
        const [startDate, startTime] = r.startedAt.split(' · ');

        return (
          <button
            // Selection is a 2px brand border rather than an outward glow: the rail is
            // `overflow-x-auto`, which forces the block axis to `auto` too, so anything drawn outside
            // the card's box gets clipped. Unselected cards carry the same 2px width so selecting one
            // doesn't resize it.
            className={`tw:relative tw:w-[132px] tw:shrink-0 tw:cursor-pointer tw:overflow-hidden tw:rounded-xl tw:border tw:px-3 tw:py-2.5 tw:text-left ${
              isSelected
                ? 'tw:border-utility-brand-600 tw:bg-primary'
                : 'tw:border-secondary tw:bg-secondary'
            }`}
            data-testid="run-history-item"
            key={r.id}
            ref={isSelected ? selectedRef : undefined}
            type="button"
            onClick={() => onSelect(r.id)}>
            <div
              className={`tw:absolute tw:bottom-0 tw:left-0 tw:top-0 tw:w-1 ${m.barClassName}`}
            />
            <Box align="center" className="tw:mb-1.5 tw:gap-1.5">
              <RunGlyph size={14} status={r.status as RunStatus} />
              <span
                className={`tw:whitespace-nowrap tw:text-xs tw:font-semibold tw:leading-none ${m.textClassName}`}>
                {label}
              </span>
            </Box>
            <div className="tw:truncate tw:text-xs tw:font-medium tw:leading-tight tw:text-secondary">
              {startDate}
            </div>
            <div className="tw:mt-px tw:text-xs tw:leading-tight tw:text-quaternary">
              {[
                startTime,
                isUndefined(r.durationMs)
                  ? undefined
                  : formatDuration(r.durationMs, 2),
              ]
                .filter(Boolean)
                .join(' · ')}
            </div>
          </button>
        );
      })}
    </Box>
  );
};

const RunTiming: FC<{ run: AgentRun }> = ({ run }) => {
  const { t } = useTranslation();

  return (
    <div className="tw:text-xs tw:text-tertiary">
      {[
        `${run.startedAt} (${getUtcOffsetLabel()})`,
        isUndefined(run.durationMs)
          ? undefined
          : t('message.ran-for-duration', {
              duration: formatDuration(run.durationMs, 2),
            }),
      ]
        .filter(Boolean)
        .join(' · ')}
    </div>
  );
};

// ---- selected run detail ----
interface SelectedRunPanelProps {
  run?: AgentRun;
  isLoading: boolean;
  action?: ReactNode;
}

const ACTIONABLE_RUN_STATUSES = new Set<RunStatus>(['failed', 'partial']);

const SelectedRunPanel: FC<SelectedRunPanelProps> = ({
  run,
  isLoading,
  action,
}) => {
  const { t } = useTranslation();
  const meta = run ? RUN_META[run.status] : undefined;
  const tot = run?.totals;

  if (!run || !meta || !tot) {
    return (
      <div className="tw:px-1 tw:py-10 tw:text-center tw:text-sm tw:text-quaternary">
        {isLoading ? `${t('label.loading')}...` : t('message.no-recent-runs')}
      </div>
    );
  }

  const runLabel = t(meta.labelKey);

  return (
    <>
      {/* selected run header */}
      <Box align="center" className="tw:mb-3.5 tw:mt-5.5 tw:gap-2.5">
        <RunGlyph size={20} status={run.status} />
        <div className="tw:flex-1">
          <div className="tw:text-md tw:font-bold tw:text-primary tw:leading-none">
            {runLabel}
          </div>
          <RunTiming run={run} />
        </div>
        <Badge
          className="tw:font-semibold"
          color={meta.color}
          data-testid="selected-run-status"
          size="sm"
          type="pill-color">
          {runLabel}
        </Badge>
        {action}
      </Box>

      {/* stat strip */}
      <Box className="tw:mb-5.5 tw:gap-2.5">
        <StatTile
          label={t('label.processed')}
          testId="run-stat-processed"
          value={fmtNum(tot.records)}
        />
        <StatTile
          label={t('label.filtered-lowercase')}
          testId="run-stat-filtered"
          value={fmtNum(tot.filtered)}
        />
        <StatTile
          label={t('label.updated-lowercase')}
          testId="run-stat-updated"
          value={fmtNum(tot.updated)}
        />
        <StatTile
          label={t('label.warning-plural-lowercase')}
          testId="run-stat-warnings"
          tone={tot.warnings ? 'warn' : undefined}
          value={fmtNum(tot.warnings)}
        />
        <StatTile
          label={t('label.error-plural-lowercase')}
          testId="run-stat-errors"
          tone={tot.errors ? 'error' : undefined}
          value={fmtNum(tot.errors)}
        />
      </Box>

      {/* steps card */}
      <Card
        className="tw:shrink-0 tw:rounded-2xl tw:border tw:border-secondary tw:bg-primary tw:px-4.5 tw:py-1 tw:shadow-xs"
        data-testid="run-steps-card"
        variant="ghost">
        <Box
          align="center"
          className={`tw:pb-2.5 tw:pt-3.5 ${
            isEmpty(run.steps) ? '' : 'tw:border-b tw:border-secondary'
          }`}
          justify="between">
          <span className="tw:text-sm tw:font-semibold tw:text-secondary">
            {t('label.steps')}
          </span>
          <span className="tw:text-xs tw:text-quaternary">
            {run.steps.length} {t('label.steps-lowercase')}
          </span>
        </Box>
        {isEmpty(run.steps) ? (
          // EmptyPlaceholder's shell is absolutely positioned and fills its nearest
          // positioned ancestor, so the host has to be relative and carry its own height.
          <div
            className="tw:relative tw:min-h-[120px]"
            data-testid="run-steps-empty">
            <NoDataPlaceholder title={t('message.no-steps-available')} />
          </div>
        ) : (
          run.steps.map((s, idx) => (
            <RunStepRow
              isLast={idx === run.steps.length - 1}
              key={s.name}
              step={s}
            />
          ))
        )}
      </Card>
    </>
  );
};

// ---- drawer ----
interface RunHistoryDrawerProps {
  agent: Agent;
  open: boolean;
  initialRunId?: string;
  // Must be a stable reference (memoize with `useCallback`) — it feeds
  // `useAgentRuns`' effect deps, so an inline function re-fetches every render.
  fetchRuns?: () => Promise<AgentRun[]>;
  permissions?: AgentActionPermissions;
  onClose: () => void;
  // `run` is set only when a run other than the latest is selected.
  onOpenLogs: (agent: Agent, run?: AgentRun) => void;
  onRun: (agent: Agent) => void;
  agentLinkProps?: {
    href: string;
    label: string;
  };
  renderRunAction?: RenderRunAction;
}

const RunHistoryDrawer: FC<RunHistoryDrawerProps> = ({
  agent,
  open,
  initialRunId,
  fetchRuns,
  permissions,
  onClose,
  onOpenLogs,
  onRun,
  agentLinkProps,
  renderRunAction,
}) => {
  const titleId = useId();
  const { t } = useTranslation();
  const { isPending, isUnavailable } = useAgentActionAvailability();
  const { runs, isLoading } = useAgentRuns(agent.fqn, true, fetchRuns);
  const [selId, setSelId] = useState<string | undefined>();
  const Icon = AGENT_TYPE_ICON[agent.type] ?? (() => null);

  // `runs` is oldest-first, so the newest run — the sensible default selection — is the last one.
  const latestRun = runs.at(-1);

  useEffect(() => {
    if (latestRun && !runs.some((r) => r.id === selId)) {
      const initialRun = initialRunId
        ? runs.find((r) => r.id === initialRunId)
        : undefined;
      setSelId((initialRun ?? latestRun).id);
    }
  }, [runs, latestRun, initialRunId, selId]);

  const run = runs.find((r) => r.id === selId) ?? latestRun;

  const handleOpenChange = useCallback(
    (isOpen: boolean) => {
      if (!isOpen) {
        onClose();
      }
    },
    [onClose]
  );

  return (
    <SlideoutMenu
      isDismissable
      aria-labelledby={titleId}
      className="tw:z-50"
      data-testid="run-history-drawer"
      dialogClassName="tw:gap-0"
      isOpen={open}
      width={720}
      onOpenChange={handleOpenChange}>
      <SlideoutMenu.Header
        className="tw:gap-3 tw:border-b tw:border-secondary tw:bg-primary tw:px-5.5 tw:py-4.5"
        onClose={onClose}>
        <Box align="center" className="tw:flex-1 tw:gap-3 tw:mr-8">
          <span className="tw:grid tw:size-9.5 tw:shrink-0 tw:place-items-center tw:rounded-xl tw:bg-tertiary tw:text-fg-secondary">
            <Icon height={18} width={18} />
          </span>
          <div className="tw:flex-1 tw:min-w-0">
            {/* The ellipsis tooltip already surfaces the full name on hover, so a
                native `title` here would only stack an OS-styled duplicate that
                ignores the theme and fires even when the name is not clipped. */}
            <Typography
              ellipsis={{ rows: 1, tooltip: true }}
              id={titleId}
              size="text-md"
              weight="bold">
              {agent.name}
            </Typography>
            <div className="tw:text-xs tw:text-quaternary">
              {t('label.run-history-and-details')}
            </div>
          </div>
          {agentLinkProps && (
            <Button
              color="link-color"
              data-testid="agent-link-button"
              href={agentLinkProps.href}
              iconTrailing={LinkExternal01}
              target="_blank">
              {agentLinkProps.label}
            </Button>
          )}
          {/* Raw logs and Run now both go through the pipeline service; the run history below
              does not, so the drawer stays useful when those two are closed down. */}
          <Button
            className="tw:font-semibold"
            color={
              agent.status === 'failed' ? 'secondary-destructive' : 'secondary'
            }
            data-testid="raw-logs-button"
            iconLeading={AlignLeft}
            isDisabled={isPending || isUnavailable}
            size="sm"
            onClick={() =>
              onOpenLogs(
                agent,
                run?.runId && run.id !== latestRun?.id ? run : undefined
              )
            }>
            {t('label.raw-logs')}
          </Button>
          {canRunAgent(agent, permissions) && (
            <Button
              className="tw:font-semibold"
              color="primary"
              data-testid="drawer-run-now-button"
              iconLeading={PlayFilled}
              isDisabled={isPending || isUnavailable}
              size="sm"
              onClick={() => onRun(agent)}>
              {t('label.run-now')}
            </Button>
          )}
        </Box>
      </SlideoutMenu.Header>

      <SlideoutMenu.Content className="tw:overflow-y-auto tw:px-5.5 tw:pb-10 tw:pt-5 tw:bg-disabled_subtle tw:gap-0">
        {/* run history rail */}
        <div className="tw:mb-2.5 tw:text-xs tw:font-semibold tw:uppercase tw:tracking-wider tw:text-quaternary">
          {t('label.recent-run-plural')}
        </div>
        <RunHistory runs={runs} selectedId={selId} onSelect={setSelId} />

        <SelectedRunPanel
          action={
            run && ACTIONABLE_RUN_STATUSES.has(run.status)
              ? renderRunAction?.(agent, run, onClose)
              : undefined
          }
          isLoading={isLoading}
          run={run}
        />
      </SlideoutMenu.Content>
    </SlideoutMenu>
  );
};

export default RunHistoryDrawer;
