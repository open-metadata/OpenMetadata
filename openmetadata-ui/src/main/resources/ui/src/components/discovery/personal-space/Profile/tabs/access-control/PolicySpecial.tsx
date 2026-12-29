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
  Box,
  NativeSelect,
  Typography,
} from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import {
  Operation,
  Rule,
} from '../../../../../../generated/entity/policies/policy';
import { setSpecial, specialMode, SpecialMode } from './PolicySpecial.utils';
import { RuleSentence } from './RuleSentence';

interface PolicySpecialProps {
  rules: Rule[];
  disabled: boolean;
  onChange: (rules: Rule[]) => void;
}

export function PolicySpecial({
  rules,
  disabled,
  onChange,
}: PolicySpecialProps) {
  const { t } = useTranslation();
  const impersonate = specialMode(rules, Operation.Impersonate);
  const graph = rules.filter(
    (rule) =>
      rule.operations.includes(Operation.ExecuteSparqlQuery) &&
      rule.effect === 'deny'
  );

  return (
    <Box direction="col" gap={2}>
      <NativeSelect
        disabled={disabled || impersonate === 'custom'}
        label={t('label.allow-impersonation')}
        options={[
          { value: 'none', label: t('label.none') },
          { value: 'safe', label: t('label.access-no-admin-bots') },
          { value: 'allow', label: t('label.everyone') },
          { value: 'block', label: t('label.denied') },
          ...(impersonate === 'custom'
            ? [{ value: 'custom', label: t('label.custom') }]
            : []),
        ]}
        value={impersonate}
        onChange={(event) =>
          onChange(
            setSpecial(
              rules,
              Operation.Impersonate,
              event.target.value as SpecialMode
            )
          )
        }
      />
      {impersonate === 'custom' &&
        rules
          .filter((rule) => rule.operations.includes(Operation.Impersonate))
          .map((rule) => <RuleSentence key={rule.name} rule={rule} />)}
      {graph.length > 0 && (
        <>
          <Typography size="text-sm" weight="medium">
            {t('label.graph')} · {t('label.query')}
          </Typography>
          {graph.map((rule) => (
            <RuleSentence key={rule.name} rule={rule} />
          ))}
        </>
      )}
    </Box>
  );
}
