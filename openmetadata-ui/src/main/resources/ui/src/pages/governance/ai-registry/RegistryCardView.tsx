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
  BadgeWithDot,
  Box,
  Card,
  DomainTag,
} from '@openmetadata/ui-core-components';
import type { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { getTextFromHtmlString } from '../../../utils/BlockEditorPureUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import RegistryAssetTitle from './RegistryAssetTitle';
import { formatReviewCreatedAt, RegistryRow } from './RegistryBrowse.utils';
import RegistryOwner from './RegistryOwner';
import {
  getRegistryStatusColor,
  REGISTRY_ALERT_VALUES,
  REGISTRY_RISK_LEVELS,
  REGISTRY_STAGE_LABELS,
  REGISTRY_STATUS_LABELS,
} from './RegistryPresentation.constants';

interface RegistryCardViewProps {
  rows: RegistryRow[];
  reviewAction: (row: RegistryRow) => ReactNode;
}

export default function RegistryCardView({
  rows,
  reviewAction,
}: RegistryCardViewProps) {
  const { t, i18n } = useTranslation();
  const facts = (row: RegistryRow) => {
    const list: { key: string; text: string; alert: boolean }[] = [];
    if (row.developmentStage) {
      list.push({
        key: 'stage',
        text: t(
          REGISTRY_STAGE_LABELS[row.developmentStage] ?? row.developmentStage
        ),
        alert: REGISTRY_ALERT_VALUES.has(row.developmentStage),
      });
    }
    const risk = row.riskLevel
      ? REGISTRY_RISK_LEVELS[row.riskLevel]
      : undefined;
    if (risk && row.riskLevel) {
      list.push({
        key: 'risk',
        text: t('message.level-risk', { level: t(risk.labelKey) }),
        alert: REGISTRY_ALERT_VALUES.has(row.riskLevel),
      });
    }
    if (row.accessesPII) {
      list.push({ key: 'pii', text: t('label.uses-pii'), alert: false });
    }

    return list;
  };

  return (
    <div className="tw:grid tw:auto-rows-max tw:grid-cols-[repeat(auto-fill,minmax(min(400px,100%),1fr))] tw:content-start tw:gap-4 tw:overflow-y-auto tw:px-6 tw:py-5 tw:normal-nums">
      {rows.map((row) => {
        const updated = formatReviewCreatedAt(row.updatedAt, i18n.language);

        return (
          <Card className="tw:min-w-0" key={row.id} size="sm">
            <Card.Content>
              <Box direction="col" gap={3}>
                <RegistryAssetTitle
                  row={row}
                  trailing={
                    row.status && (
                      <BadgeWithDot
                        color={getRegistryStatusColor(row.status)}
                        size="sm"
                        type="pill-color">
                        {t(REGISTRY_STATUS_LABELS[row.status] ?? row.status)}
                      </BadgeWithDot>
                    )
                  }
                />
                <p className="tw:m-0 tw:line-clamp-2 tw:min-h-10 tw:text-sm tw:text-secondary">
                  {(row.description &&
                    getTextFromHtmlString(row.description)) ||
                    t('label.no-description')}
                </p>
                <Box
                  align="center"
                  className="tw:min-h-6 tw:text-xs tw:text-tertiary"
                  gap={1}
                  wrap="wrap">
                  {row.domains?.length ? (
                    row.domains.map((ref) => (
                      <DomainTag key={ref.id} label={getEntityName(ref)} />
                    ))
                  ) : (
                    <span>
                      {t('label.no-entity', {
                        entity: t('label.domain-lowercase'),
                      })}
                    </span>
                  )}
                  {facts(row).map(({ key, text, alert }) => (
                    <span key={key}>
                      <span aria-hidden className="tw:mx-1 tw:text-quaternary">
                        ·
                      </span>
                      <span
                        className={
                          alert
                            ? 'tw:font-medium tw:text-error-primary'
                            : undefined
                        }>
                        {text}
                      </span>
                    </span>
                  ))}
                </Box>
                <Box
                  align="center"
                  className="tw:min-h-6 tw:border-t tw:border-secondary tw:pt-3 tw:text-xs"
                  gap={3}
                  justify="between">
                  <RegistryOwner owners={row.owners} />
                  <Box align="center" className="tw:shrink-0" gap={2}>
                    {updated && (
                      <span className="tw:text-quaternary">
                        {t('message.updated-date', { date: updated })}
                      </span>
                    )}
                    {reviewAction(row)}
                  </Box>
                </Box>
              </Box>
            </Card.Content>
          </Card>
        );
      })}
    </div>
  );
}
