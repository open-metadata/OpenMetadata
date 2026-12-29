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
import { isEqual, kebabCase } from 'lodash';
import { useTranslation } from 'react-i18next';
import {
  AccessDecision,
  AccessResult,
  AccessStep,
  Reason,
} from '../../../../../../generated/api/permissions/accessEvaluation';
import type {
  PermissionDebugInfo,
  PolicyInfo,
} from '../../../../../../rest/permissionAPI';
import {
  inheritanceLevels,
  ruleIndex,
  sourcePath,
  stepResult,
} from './Debugger.utils';
import { describeRule } from './RuleSentence';

const levelPadding = [
  'tw:ps-0',
  'tw:ps-7',
  'tw:ps-14',
  'tw:ps-21',
  'tw:ps-28',
  'tw:ps-35',
];

interface SourceProps {
  policies: PolicyInfo[];
  steps: AccessStep[];
  rules: ReturnType<typeof ruleIndex>;
  saved: AccessDecision;
  title: string;
}

function badgeFor(saved: AccessDecision, step: AccessStep) {
  const status = stepResult(saved, step);
  if (status === 'label.debug-overruled') {
    return { color: 'warning', label: 'label.debug-outvoted' } as const;
  }
  const deciding = status === 'label.debug-decided';
  if (step.effect === 'deny') {
    return {
      color: 'error',
      label: deciding ? 'label.debug-blocks' : 'label.denied',
    } as const;
  }

  return {
    color: 'success',
    label: deciding ? 'label.debug-grants' : 'label.allowed',
  } as const;
}

function PolicySource({ policies, steps, rules, saved, title }: SourceProps) {
  const { t } = useTranslation();
  const matches = steps.filter((step) => step.matched);
  const inactive = policies.filter(
    ({ policy }) => !matches.some(({ source }) => source.policy === policy.name)
  );

  return (
    <Box direction="col" gap={1}>
      <Typography size="text-sm" weight="medium">
        {title}
      </Typography>
      {matches.map((step) => {
        const { source } = step;
        const badge = badgeFor(saved, step);
        const policy = policies.find(
          (item) => item.policy.name === source.policy
        )?.policy;
        const rule = rules.get(JSON.stringify([source.policy, source.rule]));
        const summary = rule?.operations.length
          ? describeRule(rule, t)
          : source.rule;

        return (
          <Box
            align="start"
            className="tw:mt-1"
            gap={2}
            key={sourcePath(source)}
            wrap="wrap">
            <Badge color={badge.color} size="sm" type="color">
              {t(badge.label)}
            </Badge>
            <Box className="tw:min-w-0 tw:flex-1 tw:basis-48" direction="col">
              <Typography size="text-sm">
                {policy?.displayName || source.policy}
              </Typography>
              <Typography className="tw:text-tertiary" size="text-xs">
                {summary}
              </Typography>
            </Box>
          </Box>
        );
      })}
      {inactive.length > 0 && (
        <Typography className="tw:mt-1 tw:text-tertiary" size="text-xs">
          {t('label.debug-inactive', {
            names: inactive
              .map(({ policy }) => policy.displayName || policy.name)
              .join(', '),
          })}
        </Typography>
      )}
    </Box>
  );
}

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
    return (
      <Typography className="tw:text-primary" size="text-sm">
        {t('label.debug-admin-from')}
      </Typography>
    );
  }
  if (!info) {
    return null;
  }
  const levels = inheritanceLevels(info, principal, steps);
  const owners = steps.filter(({ source }) => source.ownerTeam);
  const rules = ruleIndex(info);

  return (
    <Box data-testid="inheritance" direction="col" gap={2}>
      {levels.map((level) => {
        const top = level.steps.some((step) =>
          isEqual(saved.decidedBy, step.source)
        );
        const roleNames = new Set([
          ...level.roles.map(({ role }) => role.name),
          ...level.steps.flatMap(({ source }) =>
            source.role ? [source.role] : []
          ),
        ]);
        const attached = level.steps.filter(({ source }) => !source.role);
        const direct = level.label === 'label.direct-role-plural';
        const type = level.teamType
          ? t('label.' + kebabCase(level.teamType), {
              defaultValue: level.teamType,
            })
          : t('label.team');
        let note =
          type +
          ', ' +
          t(
            level.name === principal.name
              ? 'label.debug-selected'
              : 'label.debug-parent'
          );
        if (direct) {
          note = t(level.label);
        } else if (level.name === 'Organization') {
          note = t('label.debug-everyone');
        }

        return (
          <Box
            className={
              'tw:min-w-0 ' +
              levelPadding[Math.min(level.depth, levelPadding.length - 1)]
            }
            direction="col"
            key={level.label + level.name}>
            <Card isSelected={top} variant="muted">
              <Box align="start" className="tw:p-4" gap={6} wrap="wrap">
                <Box
                  className="tw:w-56 tw:max-w-full tw:break-words"
                  direction="col">
                  <Typography size="text-sm" weight="semibold">
                    {level.title}
                  </Typography>
                  <Typography className="tw:text-tertiary" size="text-xs">
                    {note}
                  </Typography>
                </Box>
                <Box
                  className="tw:min-w-0 tw:flex-1 tw:basis-56 tw:break-words"
                  direction="col"
                  gap={3}>
                  {[...roleNames].map((name) => {
                    const role = level.roles.find((r) => r.role.name === name);

                    return (
                      <PolicySource
                        key={name}
                        policies={role?.policies ?? []}
                        rules={rules}
                        saved={saved}
                        steps={level.steps.filter(
                          ({ source }) => source.role === name
                        )}
                        title={
                          (role?.role.displayName || name) +
                          ' ' +
                          t('label.role-lowercase')
                        }
                      />
                    );
                  })}
                  {(level.policies.length > 0 || attached.length > 0) && (
                    <PolicySource
                      policies={level.policies}
                      rules={rules}
                      saved={saved}
                      steps={attached}
                      title={t('label.debug-attached')}
                    />
                  )}
                  {!roleNames.size &&
                    !level.policies.length &&
                    !attached.length && (
                      <Typography className="tw:text-tertiary" size="text-sm">
                        {t('label.policy-plural')} · {0}
                      </Typography>
                    )}
                </Box>
              </Box>
            </Card>
          </Box>
        );
      })}
      {owners.length > 0 && (
        <Card isSelected={Boolean(saved.decidedBy?.ownerTeam)} variant="muted">
          <Box className="tw:p-4" direction="col" gap={2}>
            <Typography size="text-md" weight="semibold">
              {t('label.debug-owner-team')}
            </Typography>
            {owners.map((step) => (
              <Typography key={sourcePath(step.source)} size="text-sm">
                {t(stepResult(saved, step))} · {sourcePath(step.source)}
              </Typography>
            ))}
          </Box>
        </Card>
      )}
    </Box>
  );
}
