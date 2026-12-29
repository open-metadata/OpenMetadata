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

import { Box, Button, Typography } from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { AccessResult } from '../../../../../../generated/api/permissions/accessEvaluation';
import { evaluateAccess } from '../../../../../../rest/permissionAPI';
import { searchPrincipals } from './Debugger.api';
import { decisions, reasons, sourcePath } from './Debugger.utils';
import { DebuggerStatus } from './DebuggerStatus';

export function DebuggerWhoElse({
  result: { principal, check, saved },
}: {
  result: AccessResult;
}) {
  const { t } = useTranslation();
  const [page, setPage] = useState(1);
  const query = useQuery({
    queryKey: ['debugger-who', principal, check, saved.decision, page],
    retry: false,
    gcTime: 0,
    queryFn: async ({ signal }) => {
      const { more, items } = await searchPrincipals('', page, signal);
      const principals = items
        .map((item) => item.principal)
        .filter(
          (item) => item.name !== principal.name || item.type !== principal.type
        );
      if (signal.aborted) {
        throw signal.reason;
      }
      const results = principals.length
        ? (await evaluateAccess({ principals, checks: [check] }, signal)).data
            .results
        : [];

      return {
        more,
        matches: results.filter(
          (item) => item.saved.decision === saved.decision
        ),
      };
    },
  });

  return (
    <Box data-testid="who-else" direction="col" gap={3}>
      <DebuggerStatus query={query} />
      {query.data && (
        <>
          {!query.data.matches.length && (
            <Typography>{t('label.no-results-found')}</Typography>
          )}
          {query.data.matches.map(({ principal: item, saved: decision }) => (
            <Box
              align="baseline"
              gap={3}
              key={item.type + ':' + item.name}
              wrap="wrap">
              <Typography weight="medium">
                {item.name} · {t('label.' + item.type)}
              </Typography>
              <Typography size="text-sm">
                {t(decisions[decision.decision])} ·{' '}
                {t(reasons[decision.reason])}{' '}
                {decision.decidedBy && sourcePath(decision.decidedBy)}
              </Typography>
            </Box>
          ))}
        </>
      )}
      <Box align="center" gap={2}>
        <Button
          color="secondary"
          isDisabled={page === 1}
          onPress={() => setPage(page - 1)}>
          {t('label.previous')}
        </Button>
        <Typography>{page}</Typography>
        <Button
          color="secondary"
          isDisabled={!query.data?.more}
          onPress={() => setPage(page + 1)}>
          {t('label.next')}
        </Button>
      </Box>
    </Box>
  );
}
