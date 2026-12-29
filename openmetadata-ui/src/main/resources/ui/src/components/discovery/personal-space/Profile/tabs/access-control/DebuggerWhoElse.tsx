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
  Box,
  Button,
  Card,
  Typography,
} from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  AccessPrincipal,
  AccessResult,
  Decision,
  Reason,
  Type,
} from '../../../../../../generated/api/permissions/accessEvaluation';
import { evaluateAccess } from '../../../../../../rest/permissionAPI';
import { searchPrincipals } from './Debugger.api';
import { reasons } from './Debugger.utils';
import { DebuggerStatus } from './DebuggerStatus';

interface ComparisonProps {
  result: AccessResult;
  onSelect?: (item: AccessPrincipal, label: string) => void;
}

const answers = {
  [Decision.Allow]: { color: 'success', label: 'label.yes' },
  [Decision.Deny]: { color: 'error', label: 'label.no' },
  [Decision.Conditional]: {
    color: 'warning',
    label: 'label.debug-conditional',
  },
} as const;

const keyFor = ({ type, name }: AccessPrincipal) => type + ':' + name;

async function comparePage(
  { principal, check, saved }: AccessResult,
  page: number,
  signal: AbortSignal
) {
  const { more, items } = await searchPrincipals('', page, signal);
  const selected = keyFor(principal);
  const principals = items
    .map((item) => item.principal)
    .filter((item) => keyFor(item) !== selected);
  if (signal.aborted) {
    throw signal.reason;
  }
  const results = principals.length
    ? (await evaluateAccess({ principals, checks: [check] }, signal)).data
        .results
    : [];
  // Keep the selected identity in catalog order without evaluating it twice.
  const decisions = new Map(
    results.map((item) => [keyFor(item.principal), item.saved])
  );
  decisions.set(selected, saved);
  const matches = items
    .map(({ principal, displayName, isBot }) => {
      const decision = decisions.get(keyFor(principal));
      if (!decision) {
        throw new Error('Incomplete permission comparison');
      }

      return {
        principal,
        displayName: displayName || principal.name,
        isBot,
        saved: decision,
      };
    })
    .sort(
      (a, b) =>
        Number(b.principal.type === Type.Team) -
        Number(a.principal.type === Type.Team)
    );

  return { more, matches };
}

export function DebuggerWhoElse({ result, onSelect }: ComparisonProps) {
  const { t } = useTranslation();
  const [page, setPage] = useState(1);
  const query = useQuery({
    queryKey: ['debugger-who', result.principal, result.check, page],
    retry: false,
    gcTime: 0,
    queryFn: ({ signal }) => comparePage(result, page, signal),
  });

  return (
    <Box direction="col" gap={3}>
      <DebuggerStatus query={query} />
      {query.data && (
        <Card className="tw:py-2" data-testid="who-else" variant="muted">
          {!query.data.matches.length && (
            <Typography className="tw:px-4" size="text-sm">
              {t('label.no-results-found')}
            </Typography>
          )}
          {query.data.matches.map(
            ({ principal, displayName, isBot, saved }) => {
              const badge = answers[saved.decision];
              const reason =
                saved.reason === Reason.Admin
                  ? t('label.admin')
                  : saved.decidedBy?.policy || t(reasons[saved.reason]);
              let hint = reason;
              if (principal.type === Type.Team || isBot) {
                hint =
                  t(principal.type === Type.Team ? 'label.team' : 'label.bot') +
                  '. ' +
                  reason;
              }

              return (
                <button
                  className={
                    'tw:flex tw:w-full tw:cursor-pointer tw:items-center tw:gap-3 tw:px-4 tw:py-2.5 tw:text-left ' +
                    'tw:outline-focus-ring tw:hover:bg-primary_hover tw:focus-visible:outline-2 tw:focus-visible:-outline-offset-2'
                  }
                  disabled={!onSelect}
                  key={keyFor(principal)}
                  type="button"
                  onClick={() => onSelect?.(principal, displayName)}>
                  <Badge color={badge.color} size="sm" type="color">
                    {t(badge.label)}
                  </Badge>
                  <Typography
                    className="tw:text-primary tw:min-w-0 tw:break-words"
                    size="text-sm"
                    weight="semibold">
                    {displayName}
                  </Typography>
                  <Typography
                    className="tw:text-tertiary tw:min-w-0 tw:break-words"
                    size="text-sm">
                    {hint}
                  </Typography>
                </button>
              );
            }
          )}
        </Card>
      )}
      {(page > 1 || query.data?.more) && (
        <Box align="center" gap={2}>
          <Button
            color="secondary"
            isDisabled={page === 1}
            size="sm"
            onPress={() => setPage(page - 1)}>
            {t('label.previous')}
          </Button>
          <Typography size="text-sm">{page}</Typography>
          <Button
            color="secondary"
            isDisabled={!query.data?.more}
            size="sm"
            onPress={() => setPage(page + 1)}>
            {t('label.next')}
          </Button>
        </Box>
      )}
    </Box>
  );
}
