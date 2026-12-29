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
import {
  AccessResult,
  Reason,
} from '../../../../../../generated/api/permissions/accessEvaluation';
import type { PermissionDebugInfo } from '../../../../../../rest/permissionAPI';
import { inheritanceLevels, sourcePath, stepResult } from './Debugger.utils';

interface DebuggerInheritanceProps {
  info?: PermissionDebugInfo;
  result: AccessResult;
}

export function DebuggerInheritance({
  info,
  result: { principal, saved },
}: DebuggerInheritanceProps) {
  const { t } = useTranslation();
  const steps = saved.steps ?? [];
  if (saved.reason === Reason.Admin) {
    return <Typography>{t('message.admins-skip-every-policy')}</Typography>;
  }
  const levels = info ? inheritanceLevels(info, principal, steps) : [];
  const owners = steps.filter(({ source }) => source.ownerTeam);

  return (
    <Box data-testid="inheritance" direction="col" gap={2}>
      {levels.map((level) => (
        <Card key={level.label + level.name} size="sm" variant="muted">
          <Card.Content>
            <Box align="start" gap={4} wrap="wrap">
              <Box className="tw:basis-48" direction="col">
                <Typography weight="medium">{level.path}</Typography>
                <Typography className="tw:text-tertiary" size="text-xs">
                  {t(level.label)}
                </Typography>
              </Box>
              <Box
                className="tw:min-w-0 tw:flex-1 tw:basis-56 tw:break-words"
                direction="col"
                gap={2}>
                {level.roles.map(({ role, policies }) => (
                  <Typography key={role.id} size="text-sm">
                    {[
                      role.name,
                      ...(policies ?? []).map((item) => item.policy.name),
                    ].join(' → ')}
                  </Typography>
                ))}
                {level.policies.map(({ policy }) => (
                  <Typography key={policy.id} size="text-sm">
                    {policy.name}
                  </Typography>
                ))}
                {level.steps
                  .filter((step) => step.matched)
                  .map((step) => (
                    <Box
                      align="baseline"
                      gap={2}
                      key={sourcePath(step.source)}
                      wrap="wrap">
                      <Badge
                        color={step.effect === 'allow' ? 'success' : 'error'}>
                        {t(stepResult(saved, step))}
                      </Badge>
                      <Typography size="text-sm">
                        {[
                          step.source.role,
                          step.source.policy,
                          step.source.rule,
                        ]
                          .filter(Boolean)
                          .join(' → ')}
                      </Typography>
                    </Box>
                  ))}
                {!level.roles.length && !level.policies.length && (
                  <Typography size="text-sm">
                    {t('label.policy-plural')} · {0}
                  </Typography>
                )}
              </Box>
            </Box>
          </Card.Content>
        </Card>
      ))}
      {owners.length > 0 && (
        <Card size="sm" variant="muted">
          <Card.Header title={t('label.debug-owner-team')} />
          <Card.Content>
            {owners.map((step) => (
              <Typography as="p" key={sourcePath(step.source)}>
                {t(stepResult(saved, step))} · {sourcePath(step.source)}
              </Typography>
            ))}
          </Card.Content>
        </Card>
      )}
    </Box>
  );
}
