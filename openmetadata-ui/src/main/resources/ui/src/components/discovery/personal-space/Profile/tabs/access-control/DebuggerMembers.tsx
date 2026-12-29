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
  Decision,
} from '../../../../../../generated/api/permissions/accessEvaluation';
import { decisions, reasons, sourcePath } from './Debugger.utils';

export function DebuggerMembers({ result }: { result: AccessResult }) {
  const { t } = useTranslation();

  return (
    <Card data-testid="debugger-members" variant="muted">
      <Card.Header
        subtitle={t('label.debug-checked', {
          checked: result.membersChecked,
          total: result.membersTotal,
        })}
        title={t('label.debug-members') + ' · ' + result.members.length}
      />
      {result.members.length > 0 && (
        <Card.Content>
          <Box direction="col" gap={3}>
            {result.members.map(({ principal, saved }) => (
              <Box align="baseline" gap={2} key={principal.name} wrap="wrap">
                <Typography weight="medium">{principal.name}</Typography>
                <Badge
                  color={
                    saved.decision === Decision.Allow ? 'success' : 'error'
                  }>
                  {t(decisions[saved.decision])}
                </Badge>
                <Typography className="tw:break-words" size="text-sm">
                  {t(reasons[saved.reason])}{' '}
                  {saved.decidedBy && sourcePath(saved.decidedBy)}
                </Typography>
              </Box>
            ))}
          </Box>
        </Card.Content>
      )}
    </Card>
  );
}
