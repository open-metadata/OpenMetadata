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
  Alert,
  Badge,
  DatePicker,
  parseDate,
  SlideoutMenu,
  Typography,
} from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import { DateTime } from 'luxon';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import type { EntityType } from '../../../enums/entity.enum';
import {
  DifferenceKind,
  type Difference,
} from '../../../generated/api/lineage/lineageComparison';
import type { LineageQuery } from '../../../generated/api/lineage/lineageQuery';
import { lineageComparisonQuery } from '../../../rest/queries/lineageQuery';
import { getEntityLinkFromType } from '../../../utils/EntityLinkUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import Loader from '../../common/Loader/Loader';
import { getResultLabels } from './ImpactAnalysis.constants';

const DIFFERENCES_SHOWN = 100;

const KIND_COLORS = {
  [DifferenceKind.Added]: 'success',
  [DifferenceKind.Removed]: 'error',
  [DifferenceKind.Changed]: 'warning',
} as const;

const toDay = (time: DateTime) => parseDate(time.toFormat('yyyy-MM-dd'));

/** Past lineage is kept for assets, not for their columns. */
const withoutColumns = (query: LineageQuery): LineageQuery => ({
  ...query,
  roots: query.roots.map((root) => ({ ...root, columns: undefined })),
  match: { ...query.match, column: undefined },
});

const DifferenceRow = ({ difference }: { difference: Difference }) => {
  const { t } = useTranslation();
  const resultLabels = getResultLabels(t);
  const { asset, kind, depthBefore, depthAfter, resultBefore, resultAfter } =
    difference;
  const kindLabels = {
    [DifferenceKind.Added]: t('label.added'),
    [DifferenceKind.Removed]: t('label.removed'),
    [DifferenceKind.Changed]: t('label.changed'),
  };
  const changes = [
    depthBefore !== depthAfter
      ? `${t('label.depth')}: ${depthBefore ?? '-'} → ${depthAfter ?? '-'}`
      : undefined,
    resultBefore && resultAfter && resultBefore !== resultAfter
      ? `${resultLabels[resultBefore]} → ${resultLabels[resultAfter]}`
      : undefined,
  ].filter(Boolean);

  return (
    <li className="tw:flex tw:flex-wrap tw:items-center tw:gap-2">
      <Badge color={KIND_COLORS[kind]} size="sm">
        {kindLabels[kind]}
      </Badge>
      <Link
        to={getEntityLinkFromType(
          asset.fullyQualifiedName ?? '',
          asset.type as EntityType
        )}>
        {getEntityName(asset)}
      </Link>
      <Typography className="tw:text-tertiary" size="text-xs">
        {changes.join(' · ')}
      </Typography>
    </li>
  );
};

interface ImpactCompareDrawerProps {
  isOpen: boolean;
  query: LineageQuery;
  /** The time to open with, such as when a saved analysis was last looked at. */
  since?: number;
  onClose: () => void;
}

/** What the answer has gained and lost since a day. */
const ImpactCompareDrawer = ({
  isOpen,
  query,
  since,
  onClose,
}: ImpactCompareDrawerProps) => {
  const { t } = useTranslation();
  const [asOf, setAsOf] = useState(since);
  const { data, isLoading, isError } = useQuery({
    ...lineageComparisonQuery({
      query: {
        ...withoutColumns(query),
        offset: 0,
        limit: DIFFERENCES_SHOWN,
      },
      asOf,
    }),
    enabled: isOpen && asOf !== undefined,
  });

  useEffect(() => setAsOf(since), [since]);

  return (
    <SlideoutMenu
      aria-label={t('label.impact-compare')}
      data-testid="impact-compare"
      isOpen={isOpen}
      width={560}
      onOpenChange={(open) => !open && onClose()}>
      <SlideoutMenu.Header
        title={t('label.impact-compare')}
        onClose={onClose}
      />
      <SlideoutMenu.Content>
        <DatePicker
          aria-label={t('label.date')}
          maxValue={toDay(DateTime.now())}
          triggerVariant="input"
          value={asOf ? toDay(DateTime.fromMillis(asOf)) : null}
          onChange={(date) =>
            setAsOf(
              date ? DateTime.fromISO(date.toString()).toMillis() : undefined
            )
          }
        />
        {query.roots.some(({ columns }) => columns?.length) ? (
          <Typography className="tw:text-tertiary" size="text-sm">
            {t('message.impact-compare-assets-only')}
          </Typography>
        ) : null}
        {isLoading ? <Loader /> : null}
        {isError ? (
          <Alert variant="error">{t('server.unexpected-error')}</Alert>
        ) : null}
        {data ? (
          <>
            <Typography data-testid="impact-compare-counts" size="text-sm">
              {t('message.impact-compare-counts', {
                added: data.added,
                removed: data.removed,
                changed: data.changed,
                unchanged: data.unchanged ?? 0,
              })}
            </Typography>
            <ul className="tw:flex tw:flex-col tw:gap-2">
              {data.data.map((difference) => (
                <DifferenceRow
                  difference={difference}
                  key={difference.asset.id}
                />
              ))}
            </ul>
          </>
        ) : null}
      </SlideoutMenu.Content>
    </SlideoutMenu>
  );
};

export default ImpactCompareDrawer;
