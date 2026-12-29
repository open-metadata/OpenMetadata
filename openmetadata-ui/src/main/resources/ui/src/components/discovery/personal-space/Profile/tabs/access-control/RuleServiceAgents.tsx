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

import { Checkbox, Typography } from '@openmetadata/ui-core-components';
import { useContext } from 'react';
import { useTranslation } from 'react-i18next';
import { AccessControlExtensionsContext } from './AccessControlExtensions.context';
import { operationLabel } from './PermissionMatrix.utils';
import { agentOperations, RuleSet, updateSet } from './RuleStorage.utils';

import { RuleSection } from './RulePermissions';
interface RuleServiceAgentsProps {
  set: RuleSet;
  onChange: (set: RuleSet) => void;
}

export function RuleServiceAgents({ set, onChange }: RuleServiceAgentsProps) {
  const { t } = useTranslation();
  const agentTypes = useContext(AccessControlExtensionsContext)?.agentTypes;
  const selected = set.agent?.resources ?? [];

  return (
    <RuleSection label={t('label.agent-plural')}>
      <Checkbox
        isSelected={Boolean(set.agent)}
        label={t('label.access-agents')}
        onChange={(value) =>
          onChange(
            updateSet(
              set,
              {},
              value,
              agentTypes?.map((item) => item.key)
            )
          )
        }
      />
      {set.agent &&
        agentTypes?.map(({ key, labelKey }) => (
          <Checkbox
            isSelected={selected.includes(key)}
            key={key}
            label={t(labelKey)}
            onChange={(checked) => {
              const resources = checked
                ? [...selected, key]
                : selected.filter((type) => type !== key);
              onChange(updateSet(set, {}, true, resources));
            }}
          />
        ))}
      <Typography className="tw:text-tertiary" size="text-xs">
        {t('label.ingestion-pipeline')} ·{' '}
        {agentOperations(set.rule)
          .map((op) => operationLabel(op, t))
          .join(', ')}
      </Typography>
    </RuleSection>
  );
}
