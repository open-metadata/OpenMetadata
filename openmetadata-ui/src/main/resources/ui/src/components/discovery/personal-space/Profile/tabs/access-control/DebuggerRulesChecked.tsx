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
  Table,
  Typography,
} from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { AccessResult } from '../../../../../../generated/api/permissions/accessEvaluation';
import type { PermissionDebugInfo } from '../../../../../../rest/permissionAPI';
import { reasons, ruleIndex, sourcePath, stepResult } from './Debugger.utils';
import { RuleSentence } from './RuleSentence';

export function DebuggerRulesChecked({
  info,
  result: { saved },
}: {
  info?: PermissionDebugInfo;
  result: AccessResult;
}) {
  const { t } = useTranslation();
  const rules = info && ruleIndex(info);
  if (!saved.steps?.length) {
    return <Typography>{t(reasons[saved.reason])}</Typography>;
  }

  return (
    <Box className="tw:overflow-x-auto" direction="col">
      <Table
        aria-label={t('label.debug-rules')}
        data-testid="rules-checked"
        size="compact">
        <Table.Header>
          <Table.Head isRowHeader id="rule" label={t('label.rule')} />
          <Table.Head id="source" label={t('label.source')} />
          <Table.Head id="result" label={t('label.result')} />
        </Table.Header>
        <Table.Body>
          {saved.steps.map((step) => {
            const { source } = step;
            const rule = rules?.get(
              JSON.stringify([source.policy, source.rule])
            );

            return (
              <Table.Row id={sourcePath(source)} key={sourcePath(source)}>
                <Table.Cell>
                  <Typography weight="medium">{source.rule}</Typography>
                  {rule ? (
                    <RuleSentence rule={rule} />
                  ) : (
                    <Typography as="p" size="text-sm">
                      {t(
                        step.effect === 'allow'
                          ? 'label.allowed'
                          : 'label.denied'
                      )}{' '}
                      {step.condition}
                    </Typography>
                  )}
                </Table.Cell>
                <Table.Cell>
                  {[...source.path, source.role, source.policy]
                    .filter(Boolean)
                    .join(' → ')}
                </Table.Cell>
                <Table.Cell>
                  <Badge color={step.matched ? 'brand' : 'gray'}>
                    {t(stepResult(saved, step))}
                  </Badge>
                  {step.conditionResult !== undefined && (
                    <Typography as="p" size="text-xs">
                      {t('label.condition')} ·{' '}
                      {t(step.conditionResult ? 'label.true' : 'label.false')}
                    </Typography>
                  )}
                </Table.Cell>
              </Table.Row>
            );
          })}
        </Table.Body>
      </Table>
    </Box>
  );
}
