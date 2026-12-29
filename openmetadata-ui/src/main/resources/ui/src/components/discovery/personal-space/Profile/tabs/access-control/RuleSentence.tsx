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

import { Badge, Box, Typography } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import {
  Effect,
  Rule,
} from '../../../../../../generated/entity/policies/policy';
import { getEntityNameLabel } from '../../../../../../utils/EntityNameUtils';
import { operationLabel } from './PermissionMatrix.utils';
import { anyAsset } from './RuleStorage.utils';

export function RuleSentence({ rule }: { rule: Rule }) {
  const { t } = useTranslation();
  const allow = rule.effect === Effect.Allow;
  const assets = anyAsset(rule)
    ? t('label.all-asset-plural')
    : rule.resources.map((type) => getEntityNameLabel(type) || type).join(', ');
  const operations = rule.operations
    .map((operation) => operationLabel(operation, t))
    .join(', ');

  return (
    <Box align="baseline" gap={2} wrap="wrap">
      <Badge color={allow ? 'success' : 'error'} size="sm">
        {t(allow ? 'label.allowed' : 'label.denied')}
      </Badge>
      <Typography className="tw:break-words" size="text-sm">
        {t('label.access-rule-sentence', { operations, assets })}
      </Typography>
      {rule.condition && (
        <code className="tw:rounded tw:bg-secondary tw:text-secondary tw:text-xs tw:break-all tw:px-1">
          {rule.condition}
        </code>
      )}
    </Box>
  );
}
