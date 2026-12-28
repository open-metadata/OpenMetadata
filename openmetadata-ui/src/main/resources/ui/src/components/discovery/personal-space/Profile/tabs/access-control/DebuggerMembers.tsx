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
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import {
  AccessPrincipal,
  AccessResult,
  Decision,
  Type,
} from '../../../../../../generated/api/permissions/accessEvaluation';
import { getUsers } from '../../../../../../rest/userAPI';
import { decisions, reasons, sourcePath } from './Debugger.utils';

const badgeColors = {
  [Decision.Allow]: 'success',
  [Decision.Deny]: 'error',
  [Decision.Conditional]: 'warning',
} as const;

function useRoster(result: AccessResult) {
  const {
    members,
    membersChecked: checked,
    membersTotal: total,
    principal,
  } = result;
  const complete = checked === total;
  const { data } = useQuery({
    queryKey: ['debugger-roster', principal.type, principal.name, checked],
    enabled: principal.type === Type.Team && complete && checked > 0,
    gcTime: 0,
    retry: false,
    queryFn: () =>
      getUsers({
        limit: checked,
        ...(principal.name === 'Organization'
          ? { isBot: false }
          : { team: principal.name }),
      }),
  });

  if (
    principal.type !== Type.Team ||
    !complete ||
    data?.paging.total !== checked ||
    data.data.length !== checked
  ) {
    return undefined;
  }
  // The evaluator returns only exceptions. Never infer a match for a partial or inconsistent roster.
  const names = new Set(data.data.map((user) => user.name));

  return members.every(({ principal: member }) => names.has(member.name))
    ? data.data
    : undefined;
}

export function DebuggerMembers({
  result,
  onMember,
}: {
  result: AccessResult;
  onMember?: (item: AccessPrincipal, label: string) => void;
}) {
  const { t } = useTranslation();
  const { members, membersChecked: checked, membersTotal: total } = result;
  const complete = checked === total;
  const roster = useRoster(result);
  const exceptions = new Map(
    members.map((member) => [member.principal.name, member.saved])
  );
  const rows =
    roster?.map((user) => ({
      name: user.name,
      label: user.displayName || user.name,
    })) ??
    members.map(({ principal: member }) => ({
      name: member.name,
      label: member.name,
    }));
  const same = complete && total > 0 && members.length === 0;
  const sameTitle =
    total === 1 ? t('label.debug-same') : t('label.debug-agree', { total });

  return (
    <Card data-testid="debugger-members" variant="muted">
      <Box className="tw:px-4 tw:pt-4 tw:pb-2" direction="col">
        <h3 className="tw:m-0 tw:flex tw:text-primary">
          <Typography size="text-md" weight="semibold">
            {same
              ? sameTitle
              : t('label.debug-members') + ' · ' + members.length}
          </Typography>
        </h3>
        <Typography className="tw:text-tertiary" size="text-sm">
          {roster
            ? t('label.debug-members-help')
            : t('label.debug-checked', { checked, total })}
        </Typography>
      </Box>
      <Box className="tw:pb-2" direction="col">
        {rows.map(({ name, label }) => {
          const change = exceptions.get(name);
          const decision = change?.decision ?? result.saved.decision;

          return (
            <button
              className="tw:flex tw:w-full tw:items-center tw:gap-3 tw:px-4 tw:py-2.5 tw:text-left tw:hover:bg-primary_hover tw:focus-visible:outline-2 tw:focus-visible:-outline-offset-2"
              disabled={!onMember}
              key={name}
              type="button"
              onClick={() => onMember?.({ name, type: Type.User }, label)}>
              <Badge color={badgeColors[decision]} size="sm" type="color">
                {t(decisions[decision])}
              </Badge>
              <Typography size="text-sm" weight="semibold">
                {label}
              </Typography>
              <Typography
                className="tw:min-w-0 tw:break-words tw:text-tertiary"
                size="text-sm">
                {change ? t(reasons[change.reason]) : t('label.debug-same')}
                {change?.decidedBy && ' · ' + sourcePath(change.decidedBy)}
              </Typography>
            </button>
          );
        })}
      </Box>
    </Card>
  );
}
