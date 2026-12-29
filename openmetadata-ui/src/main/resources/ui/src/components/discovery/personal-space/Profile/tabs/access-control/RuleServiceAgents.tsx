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

import { Box, Checkbox, Typography } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { operationLabel } from './PermissionMatrix.utils';
import { agentOperations, RuleSet, updateSet } from './RuleStorage.utils';

interface RuleServiceAgentsProps {
  set: RuleSet;
  onChange: (set: RuleSet) => void;
}

export function RuleServiceAgents({ set, onChange }: RuleServiceAgentsProps) {
  const { t } = useTranslation();

  return (
    <Box direction="col" gap={1}>
      <Checkbox
        isSelected={Boolean(set.agent)}
        label={t('label.agent-plural')}
        onChange={(value) => onChange(updateSet(set, {}, value))}
      />
      <Typography className="tw:text-tertiary" size="text-xs">
        {t('label.ingestion-pipeline')} ·{' '}
        {agentOperations(set.rule)
          .map((op) => operationLabel(op, t))
          .join(', ')}
      </Typography>
    </Box>
  );
}
