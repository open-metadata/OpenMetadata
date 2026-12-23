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
  Grid,
  Typography,
} from '@openmetadata/ui-core-components';
import type { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { getTextFromHtmlString } from '../../../utils/BlockEditorPureUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import RegistryAssetTitle from './RegistryAssetTitle';
import { formatReviewCreatedAt, RegistryRow } from './RegistryBrowse.utils';
import RegistryOwner from './RegistryOwner';
import {
  autoFill,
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
    <Grid
      className="tw:auto-rows-max tw:content-start tw:overflow-y-auto tw:py-5 tw:normal-nums"
      gap="4"
      style={autoFill(400)}>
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
                <Typography
                  as="div"
                  className="tw:min-h-10 tw:text-secondary"
                  ellipsis={{ rows: 2 }}
                  size="text-sm">
                  {(row.description &&
                    getTextFromHtmlString(row.description)) ||
                    t('label.no-description')}
                </Typography>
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
                    <Typography size="text-xs">
                      {t('label.no-entity', {
                        entity: t('label.domain-lowercase'),
                      })}
                    </Typography>
                  )}
                  {facts(row).map(({ key, text, alert }) => (
                    <Box align="center" gap={1} key={key}>
                      <Typography aria-hidden color="quaternary" size="text-xs">
                        ·
                      </Typography>
                      <Typography
                        color={alert ? 'danger' : undefined}
                        size="text-xs"
                        weight={alert ? 'medium' : undefined}>
                        {text}
                      </Typography>
                    </Box>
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
                      <Typography color="quaternary" size="text-xs">
                        {t('message.updated-date', { date: updated })}
                      </Typography>
                    )}
                    {reviewAction(row)}
                  </Box>
                </Box>
              </Box>
            </Card.Content>
          </Card>
        );
      })}
    </Grid>
  );
}
