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

import { Badge, Box, Card, Typography } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { AccessResult } from '../../../../../../generated/api/permissions/accessEvaluation';

export function PolicyImpactCard({ results }: { results: AccessResult[] }) {
  const { t } = useTranslation();
  const badges = {
    Allow: { color: 'success', label: 'label.added' },
    Deny: { color: 'error', label: 'label.removed' },
    Conditional: { color: 'warning', label: 'label.changed' },
  } as const;
  const teams = new Set(
    results
      .filter((result) => result.principal.type === 'team')
      .map((result) => result.principal.name)
  );
  const assets = new Set(
    results.map((result) => result.check.assetFqn ?? result.check.resource)
  );
  const changes = results.flatMap(
    ({ check, principal, saved, withDraft, members }) =>
      [{ principal, saved, withDraft }, ...members]
        .filter(
          (item) =>
            item.withDraft && item.saved.decision !== item.withDraft.decision
        )
        .map((item) => ({ ...item, check, subject: principal.name }))
  );

  return (
    <Card size="sm" variant="muted">
      <Card.Header title={t('label.access-impact')} />
      <Card.Content>
        <Box direction="col" gap={2}>
          <Typography size="text-sm">
            {t('label.team-plural')} · {teams.size} / {t('label.asset-plural')}{' '}
            · {assets.size}
          </Typography>
          {changes.length === 0 && (
            <Typography size="text-sm">{t('label.no-change')}</Typography>
          )}
          {changes.map(({ principal, saved, withDraft, check, subject }) => (
            <Box
              align="center"
              gap={2}
              key={JSON.stringify([subject, principal, check])}
              wrap="wrap">
              {withDraft && (
                <Badge color={badges[withDraft.decision].color}>
                  {t(badges[withDraft.decision].label)}
                </Badge>
              )}
              <Typography size="text-sm">
                {[
                  ...new Set([subject, principal.name]),
                  check.assetFqn ?? check.resource,
                  check.operation,
                ].join(' · ')}{' '}
                · {saved.decision} → {withDraft?.decision}
              </Typography>
            </Box>
          ))}
        </Box>
      </Card.Content>
    </Card>
  );
}
