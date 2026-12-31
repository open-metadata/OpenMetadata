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

import { Box, Card, Typography } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import {
  AccessResult,
  Decision,
  Reason,
  Type,
} from '../../../../../../generated/api/permissions/accessEvaluation';
import type { PermissionDebugInfo } from '../../../../../../rest/permissionAPI';
import { decisions, reasons, sourcePath } from './Debugger.utils';

interface DebuggerVerdictProps {
  result: AccessResult;
  displayName: string;
  info?: PermissionDebugInfo;
}

const appearance = {
  [Decision.Allow]: { color: 'success', text: 'success' },
  [Decision.Deny]: { color: 'error', text: 'danger' },
  [Decision.Conditional]: { color: undefined, text: undefined },
} as const;

function verdictPath({
  result: {
    principal,
    saved: { decidedBy: source },
  },
  displayName,
  info,
}: DebuggerVerdictProps) {
  const teams = info?.teamPermissions ?? [];
  const teamName = (name: string) =>
    teams.find(({ team }) => team.name === name)?.team.displayName || name;
  const roles = [
    ...(info?.directRoles ?? []),
    ...teams.flatMap((team) => team.rolePermissions ?? []),
  ];
  const policies = [
    ...roles.flatMap((role) => role.policies ?? []),
    ...teams.flatMap((team) => team.directPolicies ?? []),
  ];
  const policyName = (name: string) =>
    policies.find(({ policy }) => policy.name === name)?.policy.displayName ||
    name;
  const path = source
    ? [...source.path].reverse().map((name, i) => ({
        id: name,
        label:
          source.ownerTeam || i > 0 || principal.type === Type.Team
            ? 'label.team'
            : 'label.user',
        name:
          !source.ownerTeam && i === 0 && name === principal.name
            ? displayName
            : teamName(name),
      }))
    : [];
  if (source?.role) {
    path.push({
      id: source.role,
      label: 'label.role',
      name:
        roles.find(({ role }) => role.name === source.role)?.role.displayName ||
        source.role,
    });
  }
  if (source) {
    path.push({
      id: source.policy,
      label: 'label.policy',
      name: policyName(source.policy),
    });
  }

  return { path, policyName, teamName };
}

function VerdictReason({
  saved,
  teamName,
  policyName,
}: { saved: AccessResult['saved'] } & Omit<
  ReturnType<typeof verdictPath>,
  'path'
>) {
  const { t } = useTranslation();
  const source = saved.decidedBy;
  if (saved.reason === Reason.Admin) {
    return (
      <Typography className="tw:text-primary" size="text-sm">
        {t('label.debug-admin-explanation')}
      </Typography>
    );
  }
  if (
    !source ||
    saved.reason !== Reason.Rule ||
    saved.decision === Decision.Conditional
  ) {
    return <Typography size="text-sm">{t(reasons[saved.reason])}</Typography>;
  }
  const reason = t(
    saved.decision === Decision.Allow
      ? 'label.debug-allow'
      : 'label.debug-deny',
    { rule: policyName(source.policy) }
  );
  let suffix = '';
  if (source.ownerTeam) {
    suffix = t('label.debug-owner-team') + ' · ' + teamName(source.ownerTeam);
  } else if (source.path.length > 1) {
    suffix = t('label.debug-inherited', { name: teamName(source.path[0]) });
  }

  return (
    <Typography size="text-sm">
      {reason} {suffix}
    </Typography>
  );
}

export function DebuggerVerdict({
  result,
  displayName,
  info,
}: DebuggerVerdictProps) {
  const { t } = useTranslation();
  const { saved } = result;
  const source = saved.decidedBy;
  const { color, text } = appearance[saved.decision];
  const { path, policyName, teamName } = verdictPath({
    result,
    displayName,
    info,
  });

  if (saved.reason === Reason.Admin) {
    path.push(
      { id: 'person', label: 'label.debug-person', name: displayName },
      { id: 'status', label: 'label.status', name: t('label.admin') }
    );
  }

  return (
    <Card color={color} data-testid="debugger-verdict">
      <Box className="tw:p-5 tw:break-words" direction="col" gap={4}>
        <Box direction="col" gap={1}>
          <h2 className="tw:m-0 tw:flex">
            <Typography color={text} size="display-xs" weight="semibold">
              {t(decisions[saved.decision])}
            </Typography>
          </h2>
          <VerdictReason
            policyName={policyName}
            saved={saved}
            teamName={teamName}
          />
        </Box>
        {path.length > 0 && (
          <ol
            aria-label={source ? sourcePath(source) : t('label.admin')}
            className="tw:m-0 tw:flex tw:list-none tw:flex-wrap tw:items-center tw:gap-y-2 tw:p-0">
            {path.map((item, index) => (
              <li
                className="tw:flex tw:max-w-full tw:items-center"
                key={item.label + ':' + item.id}>
                {index > 0 && (
                  <span
                    aria-hidden="true"
                    className="tw:h-px tw:w-5 tw:bg-fg-quaternary"
                  />
                )}
                <Box
                  className="tw:max-w-full tw:rounded-lg tw:border tw:border-primary tw:bg-primary tw:px-3 tw:py-1.5"
                  direction="col">
                  <Typography className="tw:text-tertiary" size="text-xs">
                    {t(item.label)}
                  </Typography>
                  <Typography size="text-sm" weight="semibold">
                    {item.name}
                  </Typography>
                </Box>
              </li>
            ))}
          </ol>
        )}
        {saved.overruled?.slice(0, 1).map((item) => (
          <Typography
            className="tw:text-secondary"
            key={sourcePath(item)}
            size="text-sm">
            {t('label.debug-beaten', { name: policyName(item.policy) })}
          </Typography>
        ))}
      </Box>
    </Card>
  );
}
