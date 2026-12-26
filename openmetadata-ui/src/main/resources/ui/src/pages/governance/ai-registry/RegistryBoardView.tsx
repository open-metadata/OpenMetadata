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

import {
  Badge,
  BadgeWithDot,
  Box,
  Card,
  DomainTag,
  Dot,
  Typography,
} from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import type { ReactNode } from 'react';
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { getEntityName } from '../../../utils/EntityNameUtils';
import RegistryAssetTitle from './RegistryAssetTitle';
import { formatReviewCreatedAt, RegistryRow } from './RegistryBrowse.utils';
import RegistryOwner from './RegistryOwner';
import {
  REGISTRY_BOARD_COLUMNS,
  REGISTRY_NEUTRAL_COLUMN,
  REGISTRY_RISK_LEVELS,
  REGISTRY_STAGE_COLORS,
  REGISTRY_STAGE_LABELS,
  REGISTRY_STATUS_LABELS,
} from './RegistryPresentation.constants';

const COLUMN_SURFACE =
  'tw:rounded-xl tw:border tw:border-secondary tw:bg-linear-to-b tw:from-surface tw:to-utility-gray-blue-50 tw:to-[120px]';
const NO_VALUE = '—';

interface RegistryBoardViewProps {
  rows: RegistryRow[];
  reviewAction: (row: RegistryRow) => ReactNode;
}

// ponytail: column counts are the loaded page's rows, not per-status server
// totals; add a per-status aggregation when the board stops paginating.
export default function RegistryBoardView({
  rows,
  reviewAction,
}: RegistryBoardViewProps) {
  const { t, i18n } = useTranslation();
  const columns = useMemo(() => {
    const known = REGISTRY_BOARD_COLUMNS.map((column) => ({
      ...column,
      rows: rows.filter((row) => row.status === column.status),
    }));
    const extra = [
      ...new Set(
        rows
          .map((row) => row.status ?? '')
          .filter((s) => !known.some((column) => column.status === s))
      ),
    ].map((status) => ({
      status,
      ...REGISTRY_NEUTRAL_COLUMN,
      rows: rows.filter((row) => (row.status ?? '') === status),
    }));

    const all = [...known, ...extra];

    // Columns with assets come first so the board opens on what is there; order is otherwise kept.
    return [
      ...all.filter((column) => column.rows.length),
      ...all.filter((column) => !column.rows.length),
    ];
  }, [rows]);
  const statusLabel = (status: string) =>
    status ? t(REGISTRY_STATUS_LABELS[status] ?? status) : t('label.no-status');

  const stacked = (label: string, value: ReactNode) => (
    <Box direction="col" gap={1}>
      <dt className="tw:text-xs tw:text-quaternary">{label}</dt>
      <dd className="tw:m-0 tw:flex tw:min-h-5.5 tw:items-center tw:text-xs tw:text-secondary">
        {value}
      </dd>
    </Box>
  );
  const inline = (label: string, value: ReactNode) => (
    <Box align="center">
      <dt className="tw:w-18 tw:shrink-0 tw:text-xs tw:text-quaternary">
        {label}
      </dt>
      <dd className="tw:m-0 tw:flex tw:min-h-5.5 tw:min-w-0 tw:flex-1 tw:items-center tw:text-xs tw:text-secondary">
        {value}
      </dd>
    </Box>
  );
  const pii = (row: RegistryRow) => {
    if (row.accessesPII) {
      return (
        <BadgeWithDot color="warning" size="sm" type="pill-color">
          {t('label.yes')}
        </BadgeWithDot>
      );
    }

    return row.accessesPII === false ? t('label.no') : NO_VALUE;
  };
  const renderCard = (row: RegistryRow) => {
    const risk = row.riskLevel
      ? REGISTRY_RISK_LEVELS[row.riskLevel]
      : undefined;

    return (
      <Card className="tw:shrink-0" key={row.id} size="sm">
        <Box className="tw:p-4" direction="col" gap={3}>
          <RegistryAssetTitle row={row} trailing={reviewAction(row)} />
          <dl className="tw:m-0 tw:grid tw:grid-cols-[120px_1fr_64px] tw:gap-2">
            {stacked(
              t('label.stage'),
              row.developmentStage ? (
                <Badge
                  color={REGISTRY_STAGE_COLORS[row.developmentStage] ?? 'gray'}
                  size="sm"
                  type="color">
                  {t(
                    REGISTRY_STAGE_LABELS[row.developmentStage] ??
                      row.developmentStage
                  )}
                </Badge>
              ) : (
                NO_VALUE
              )
            )}
            {stacked(
              t('label.risk'),
              risk ? (
                <BadgeWithDot color={risk.color} size="sm" type="pill-color">
                  {t(risk.labelKey)}
                </BadgeWithDot>
              ) : (
                NO_VALUE
              )
            )}
            {stacked(t('label.pii-uppercase'), pii(row))}
          </dl>
          <dl className="tw:m-0 tw:flex tw:flex-col tw:gap-2 tw:border-t tw:border-secondary tw:pt-3">
            {inline(
              t('label.domain'),
              row.domains?.length ? (
                <Box gap={1} wrap="wrap">
                  {row.domains.map((ref) => (
                    <DomainTag key={ref.id} label={getEntityName(ref)} />
                  ))}
                </Box>
              ) : (
                t('label.no-entity', { entity: t('label.domain-lowercase') })
              )
            )}
            {inline(t('label.owner'), <RegistryOwner owners={row.owners} />)}
            {inline(
              t('label.updated'),
              formatReviewCreatedAt(row.updatedAt, i18n.language) || NO_VALUE
            )}
          </dl>
        </Box>
      </Card>
    );
  };

  return (
    <section
      aria-label={t('label.status-board')}
      className="tw:flex tw:min-h-0 tw:flex-1 tw:gap-3 tw:overflow-x-auto tw:py-5 tw:normal-nums">
      {columns.map(({ status, header, dot, rows: bucket }) => {
        const label = statusLabel(status);

        return (
          <section
            aria-label={`${label}, ${bucket.length}`}
            className={classNames(
              'tw:flex tw:min-h-0 tw:w-90 tw:shrink-0 tw:flex-col tw:overflow-hidden',
              COLUMN_SURFACE
            )}
            key={status || 'none'}>
            <Box
              align="center"
              className={classNames(
                'tw:mx-1.5 tw:mt-1.5 tw:mb-2.5 tw:shrink-0 tw:rounded-lg tw:py-2.5 tw:pr-2.5 tw:pl-3.5',
                header
              )}
              gap={2}>
              <Dot aria-hidden className={dot} size="sm" />
              <Typography
                as="h2"
                className="not-prose tw:m-0"
                size="text-sm"
                weight="semibold">
                {label}
              </Typography>
              <Badge
                className="tw:ml-auto"
                color="gray"
                size="sm"
                type="modern">
                {bucket.length}
              </Badge>
            </Box>
            {bucket.length ? (
              <Box
                className="tw:min-h-0 tw:flex-1 tw:overflow-y-auto tw:px-1.5 tw:pb-1.5"
                direction="col"
                gap={2}>
                {bucket.map(renderCard)}
              </Box>
            ) : (
              <Typography
                as="div"
                className="tw:px-3.5 tw:py-2 tw:text-center"
                color="quaternary"
                size="text-sm">
                {t('label.no-entity', {
                  entity: t('label.asset-plural-lowercase'),
                })}
              </Typography>
            )}
          </section>
        );
      })}
    </section>
  );
}
