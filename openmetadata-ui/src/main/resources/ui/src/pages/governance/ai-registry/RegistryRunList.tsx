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

import type { BadgeColors } from '@openmetadata/ui-core-components';
import {
  Alert,
  Badge,
  BadgeWithDot,
  Box,
  ButtonGroup,
  ButtonGroupItem,
  Card,
  Grid,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  CheckCircle,
  MlModel,
  Shield01,
  Stars01,
  Table,
  XCircle,
} from '@openmetadata/ui-core-components/icons';
import { DateTime } from 'luxon';
import type { ReactNode } from 'react';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  AgentExecution,
  ExecutionStatus,
} from '../../../generated/entity/ai/agentExecution';
import { formatDate } from '../../../utils/date-time/DateTimeUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { t } from '../../../utils/i18next/LocalUtil';
import { autoFill } from './RegistryPresentation.constants';
import { FieldGrid, RegistryReference } from './RegistrySpecification';
import RegistrySplitView from './RegistrySplitView';

const STATUS_STYLES: Record<
  string,
  { badge: BadgeColors; tile: string; failed: boolean }
> = {
  [ExecutionStatus.Success]: {
    badge: 'success',
    tile: 'tw:bg-utility-success-50 tw:text-utility-success-700',
    failed: false,
  },
  [ExecutionStatus.PartialSuccess]: {
    badge: 'warning',
    tile: 'tw:bg-utility-warning-50 tw:text-utility-warning-700',
    failed: false,
  },
  [ExecutionStatus.Running]: {
    badge: 'brand',
    tile: 'tw:bg-utility-brand-50 tw:text-utility-brand-700',
    failed: false,
  },
};
const FAILED_STYLE = {
  badge: 'error' as BadgeColors,
  tile: 'tw:bg-utility-error-50 tw:text-utility-error-700',
  failed: true,
};
const statusStyle = (status: ExecutionStatus) =>
  STATUS_STYLES[status] ?? FAILED_STYLE;

// Colours of the time bar, in order. A failed tool call is always red.
const BAR_COLORS = [
  'tw:bg-utility-purple-400',
  'tw:bg-utility-pink-400',
  'tw:bg-utility-blue-400',
  'tw:bg-utility-orange-400',
];

const LINK = 'tw:text-primary tw:hover:text-brand-secondary';

const seconds = (ms?: number) =>
  ms == null ? undefined : `${(ms / 1000).toFixed(1)} s`;
const money = (value?: number) =>
  value == null
    ? undefined
    : value.toLocaleString(undefined, {
        style: 'currency',
        currency: 'USD',
        maximumFractionDigits: 3,
      });
const runKey = (run: AgentExecution) => run.id ?? String(run.timestamp);
const runDuration = (run: AgentExecution) =>
  run.metrics?.totalLatencyMs ??
  (run.endTimestamp == null ? undefined : run.endTimestamp - run.timestamp);

interface RunItem {
  key: string;
  icon: ReactNode;
  name: ReactNode;
  detail?: string;
  end?: string;
  badge?: { label: string; color: BadgeColors };
}

function RunCard({
  title,
  items,
  empty,
  iconClassName,
}: {
  title: string;
  items: RunItem[];
  empty: string;
  iconClassName: string;
}) {
  return (
    <Card size="sm">
      <Card.Header
        hasDivider={false}
        title={
          <Box align="center" gap={2}>
            <Typography
              as="h3"
              className="not-prose tw:m-0"
              size="text-sm"
              weight="semibold">
              {title}
            </Typography>
            {items.length > 1 && (
              <Badge color="gray" size="sm" type="color">
                {items.length}
              </Badge>
            )}
          </Box>
        }
      />
      <Card.Content>
        {items.length ? (
          <ul className="tw:m-0 tw:list-none tw:p-0">
            {items.map((item) => (
              <li
                className="tw:flex tw:min-h-13 tw:items-center tw:gap-3"
                key={item.key}>
                <span
                  aria-hidden
                  className={`tw:flex tw:size-9 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-lg tw:border tw:border-secondary ${iconClassName}`}>
                  {item.icon}
                </span>
                <Box className="tw:min-w-0 tw:flex-1" direction="col">
                  <Typography
                    ellipsis
                    className="tw:text-primary"
                    size="text-sm"
                    weight="semibold">
                    {item.name}
                  </Typography>
                  {item.detail && (
                    <Typography
                      ellipsis
                      className="tw:tabular-nums"
                      color="secondary"
                      size="text-xs">
                      {item.detail}
                    </Typography>
                  )}
                </Box>
                {item.end && (
                  <Typography
                    className="tw:shrink-0 tw:tabular-nums"
                    color="secondary"
                    size="text-xs">
                    {item.end}
                  </Typography>
                )}
                {item.badge && (
                  <BadgeWithDot
                    color={item.badge.color}
                    size="sm"
                    type="pill-color">
                    {item.badge.label}
                  </BadgeWithDot>
                )}
              </li>
            ))}
          </ul>
        ) : (
          <Typography as="div" color="secondary" size="text-sm">
            {empty}
          </Typography>
        )}
      </Card.Content>
    </Card>
  );
}

function TimeBar({ run }: { run: AgentExecution }) {
  const { t } = useTranslation();
  const parts = [
    ...(run.modelCalls ?? []).map((call, at) => ({
      key: `model-${call.model?.id}-${call.timestamp ?? at}`,
      name: getEntityName(call.model),
      ms: call.latencyMs ?? 0,
      failed: false,
    })),
    ...(run.toolCalls ?? []).map((call, at) => ({
      key: `tool-${call.tool?.id}-${call.timestamp ?? at}`,
      name: getEntityName(call.tool),
      ms: call.latencyMs ?? 0,
      failed: call.success === false,
    })),
  ]
    .filter(({ ms }) => ms > 0)
    .map((part, index) => ({
      ...part,
      color: part.failed
        ? 'tw:bg-utility-error-500'
        : BAR_COLORS[index % BAR_COLORS.length],
    }));
  if (!parts.length) {
    return null;
  }

  return (
    <Box className="tw:mt-6" direction="col">
      <Typography
        as="h3"
        className="not-prose tw:m-0"
        size="text-sm"
        weight="semibold">
        {t('label.where-the-time-went')}
      </Typography>
      <Box aria-hidden className="tw:mt-3 tw:h-2.5 tw:overflow-hidden" gap={1}>
        {parts.map((part) => (
          <span
            className={`tw:min-w-1 tw:basis-0 tw:first:rounded-l-full tw:last:rounded-r-full ${part.color}`}
            key={part.key}
            style={{ flexGrow: part.ms }}
          />
        ))}
      </Box>
      <ul className="tw:m-0 tw:mt-2.5 tw:flex tw:list-none tw:flex-wrap tw:gap-x-6 tw:gap-y-1.5 tw:p-0">
        {parts.map((part) => (
          <li className="tw:flex tw:items-center tw:gap-1.5" key={part.key}>
            <span
              aria-hidden
              className={`tw:size-2 tw:rounded-xs ${part.color}`}
            />
            <Typography className="tw:text-secondary" size="text-xs">
              {part.name}
            </Typography>
            <Typography
              className="tw:text-primary tw:tabular-nums"
              size="text-xs"
              weight="semibold">
              {seconds(part.ms)}
            </Typography>
          </li>
        ))}
      </ul>
    </Box>
  );
}

const modelItems = (run: AgentExecution): RunItem[] =>
  (run.modelCalls ?? []).map((call, at) => ({
    key: `${call.model?.id}-${call.timestamp ?? at}`,
    icon: <MlModel className="tw:size-5" />,
    name: call.model ? (
      <RegistryReference className={LINK} entity={call.model} />
    ) : (
      '—'
    ),
    detail: [
      call.purpose,
      t('label.tokens-in-out', {
        input: (call.inputTokens ?? 0).toLocaleString(),
        output: (call.outputTokens ?? 0).toLocaleString(),
      }),
    ]
      .filter(Boolean)
      .join(' · '),
    end: [money(call.cost), seconds(call.latencyMs)]
      .filter(Boolean)
      .join(' · '),
  }));

function toolBadge(success?: boolean): RunItem['badge'] {
  if (success == null) {
    return undefined;
  }

  return success
    ? { label: t('label.success'), color: 'success' }
    : { label: t('label.failed'), color: 'error' };
}

const toolItems = (run: AgentExecution): RunItem[] =>
  (run.toolCalls ?? []).map((call, at) => ({
    key: `${call.tool?.id}-${call.timestamp ?? at}`,
    icon: <Stars01 className="tw:size-5" />,
    name: call.tool ? (
      <RegistryReference className={LINK} entity={call.tool} />
    ) : (
      '—'
    ),
    detail: call.errorMessage,
    end: seconds(call.latencyMs),
    badge: toolBadge(call.success),
  }));

const accessItems = (run: AgentExecution): RunItem[] =>
  (run.dataAccessed ?? []).map((access, at) => ({
    key: `${access.dataSource.id}-${access.timestamp ?? at}`,
    icon: <Table className="tw:size-5" />,
    name: <RegistryReference className={LINK} entity={access.dataSource} />,
    detail: [
      access.accessType,
      t('label.column-row-count', {
        columns: access.columns?.length ?? 0,
        rows: (access.recordCount ?? 0).toLocaleString(),
      }),
    ].join(' · '),
    badge: access.piiAccessed
      ? { label: t('label.pii-uppercase'), color: 'warning' }
      : undefined,
  }));

const checkItems = (run: AgentExecution): RunItem[] =>
  (run.complianceChecks ?? []).map((check, at) => ({
    key: `${check.checkName}-${at}`,
    icon: <Shield01 className="tw:size-5" />,
    name: check.checkName ?? '—',
    detail: check.details,
    badge: check.passed
      ? { label: t('label.passed'), color: 'success' }
      : { label: t('label.failed'), color: 'error' },
  }));

function runSummary(run: AgentExecution) {
  const metrics = run.metrics;
  const tokens =
    metrics?.totalTokens ??
    (run.modelCalls ?? []).reduce(
      (sum, call) => sum + (call.inputTokens ?? 0) + (call.outputTokens ?? 0),
      0
    );
  const pii =
    metrics?.piiDataAccessed ??
    (run.dataAccessed?.some((access) => access.piiAccessed) || undefined);
  let piiLabel: string | undefined;
  if (pii != null) {
    piiLabel = t(pii ? 'label.yes' : 'label.no');
  }

  return [
    ['label.duration', seconds(runDuration(run))],
    ['label.token-plural', tokens ? tokens.toLocaleString() : undefined],
    ['label.cost', money(metrics?.totalCost)],
    ['label.personal-data-pii', piiLabel],
  ] as [string, string | undefined][];
}

function RunDetails({ run }: { run: AgentExecution }) {
  const { t } = useTranslation();
  const facts = [
    [
      'label.started',
      DateTime.fromMillis(run.timestamp).toLocaleString(DateTime.DATETIME_MED),
    ],
    ['label.user', run.executedBy],
    ['label.environment', run.environment],
    ['label.agent-version', run.agentVersion],
  ];

  return (
    <>
      {run.errorMessage && (
        <Alert className="tw:mb-5" title={run.errorMessage} variant="error" />
      )}
      <FieldGrid
        block={{
          title: '',
          layout: 'metrics',
          rows: runSummary(run),
        }}
      />
      <Card className="tw:mt-5" size="sm" variant="muted">
        <Card.Content>
          <Grid colGap="3" rowGap="3" style={autoFill(160)}>
            {facts.map(([label, value]) => (
              <Box className="tw:min-w-0" direction="col" key={label}>
                <Typography color="secondary" size="text-xs">
                  {t(label as string)}
                </Typography>
                <Typography
                  ellipsis
                  className="tw:text-primary"
                  size="text-sm"
                  weight="medium">
                  {value || '—'}
                </Typography>
              </Box>
            ))}
          </Grid>
        </Card.Content>
      </Card>
      <TimeBar run={run} />
      <Grid className="tw:mt-6" colGap="3" rowGap="3" style={autoFill(360)}>
        <RunCard
          empty={t('message.no-models-in-run')}
          iconClassName="tw:text-utility-purple-700"
          items={modelItems(run)}
          title={t('label.model-plural')}
        />
        <RunCard
          empty={t('message.no-tools-in-run')}
          iconClassName="tw:text-utility-pink-700"
          items={toolItems(run)}
          title={t('label.tool-plural')}
        />
        <RunCard
          empty={t('message.no-data-in-run')}
          iconClassName="tw:text-utility-blue-700"
          items={accessItems(run)}
          title={t('label.data-access')}
        />
        <RunCard
          empty={t('message.no-checks-in-run')}
          iconClassName="tw:text-utility-success-700"
          items={checkItems(run)}
          title={t('label.validation')}
        />
      </Grid>
    </>
  );
}

export default function RegistryRunList({ runs }: { runs: AgentExecution[] }) {
  const { t } = useTranslation();
  const [selectedId, setSelectedId] = useState<string>();
  const [onlyFailed, setOnlyFailed] = useState(false);
  const sorted = [...runs].sort((a, b) => b.timestamp - a.timestamp);
  const failed = sorted.filter((run) => statusStyle(run.status).failed);
  // After a refresh there may be no failed runs left; then every run shows again.
  const visible = onlyFailed && failed.length ? failed : sorted;
  const run = visible.find((item) => runKey(item) === selectedId) ?? visible[0];
  const style = statusStyle(run.status);

  return (
    <RegistrySplitView
      badge={
        <BadgeWithDot color={style.badge} size="sm" type="pill-color">
          {run.status}
        </BadgeWithDot>
      }
      header={
        <>
          <Typography
            as="h2"
            className="not-prose tw:m-0"
            size="text-sm"
            weight="semibold">
            {t('label.recent-run-plural')}
          </Typography>
          <ButtonGroup
            disallowEmptySelection
            aria-label={t('label.show-run-plural')}
            className="tw:ms-auto"
            selectedKeys={[onlyFailed && failed.length ? 'failed' : 'all']}
            size="sm"
            onSelectionChange={(keys) => {
              const showFailed = [...keys][0] === 'failed';
              setOnlyFailed(showFailed);
              if (showFailed && !statusStyle(run.status).failed) {
                setSelectedId(runKey(failed[0]));
              }
            }}>
            <ButtonGroupItem id="all">
              {`${t('label.all')} ${sorted.length}`}
            </ButtonGroupItem>
            <ButtonGroupItem id="failed" isDisabled={!failed.length}>
              {`${t('label.failed')} ${failed.length}`}
            </ButtonGroupItem>
          </ButtonGroup>
        </>
      }
      items={visible.map((item) => {
        const itemStyle = statusStyle(item.status);
        const key = runKey(item);

        return {
          id: key,
          group: formatDate(item.timestamp),
          icon: itemStyle.failed ? XCircle : CheckCircle,
          iconLabel: item.status,
          tile: itemStyle.tile,
          title: DateTime.fromMillis(item.timestamp).toLocaleString(
            DateTime.TIME_SIMPLE
          ),
          subtitle: item.executedBy,
          end: seconds(runDuration(item)),
          endNote: key.slice(0, 8),
        };
      })}
      label={t('label.recent-run-plural')}
      nextLabel={t('label.next-run')}
      previousLabel={t('label.previous-run')}
      selectedId={runKey(run)}
      subtitle={runKey(run)}
      title={runKey(run).slice(0, 8)}
      onSelect={setSelectedId}>
      <RunDetails run={run} />
    </RegistrySplitView>
  );
}
