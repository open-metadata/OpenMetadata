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
} from '../../../../../../generated/api/permissions/accessEvaluation';
import { decisions, reasons, sourcePath } from './Debugger.utils';
import type { DebuggerProps } from './DebuggerQuestion';

export interface DebuggerVerdictProps extends DebuggerProps {
  result: AccessResult;
}

export function DebuggerVerdict({
  result,
  resultActions: ResultActions,
}: DebuggerVerdictProps) {
  const decision = result.saved;
  const { t } = useTranslation();
  const color = {
    [Decision.Allow]: 'success',
    [Decision.Deny]: 'error',
    [Decision.Conditional]: undefined,
  } as const;
  const ruleReason =
    decision.decision === Decision.Allow
      ? 'label.debug-allow'
      : 'label.debug-deny';
  const reason =
    decision.reason === Reason.Rule &&
    decision.decidedBy &&
    decision.decision !== Decision.Conditional
      ? t(ruleReason, { rule: decision.decidedBy.rule })
      : t(reasons[decision.reason]);

  return (
    <Card color={color[decision.decision]} data-testid="debugger-verdict">
      <Card.Content>
        <Box className="tw:break-words" direction="col" gap={2}>
          <Typography as="h2" size="display-xs" weight="semibold">
            {t(decisions[decision.decision])}
          </Typography>
          <Typography weight="medium">{reason}</Typography>
          {decision.decidedBy && (
            <Box align="center" gap={2} wrap="wrap">
              {[
                ...decision.decidedBy.path,
                decision.decidedBy.role,
                decision.decidedBy.policy,
                decision.decidedBy.rule,
              ]
                .filter(Boolean)
                .map((part, index, path) => (
                  <Box
                    align="center"
                    gap={2}
                    key={JSON.stringify(path.slice(0, index + 1))}>
                    {index > 0 && <span aria-hidden>→</span>}
                    <Typography
                      className="tw:rounded-lg tw:border tw:border-primary tw:bg-surface tw:px-3 tw:py-1.5 tw:break-all"
                      size="text-sm"
                      weight="medium">
                      {part}
                    </Typography>
                  </Box>
                ))}
            </Box>
          )}
          {decision.overruled?.map((source) => (
            <Typography key={sourcePath(source)} size="text-sm">
              {t('label.debug-overruled')} · {sourcePath(source)}
            </Typography>
          ))}
          {ResultActions && <ResultActions result={result} />}
        </Box>
      </Card.Content>
    </Card>
  );
}
