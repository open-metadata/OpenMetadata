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
  Button,
  Input,
  NativeSelect,
  TextArea,
  Typography,
} from '@openmetadata/ui-core-components';
import { uniqueId } from 'lodash';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Function as PolicyFunction } from '../../../../../../generated/type/function';
import { validateRuleCondition } from '../../../../../../rest/rolesAPIV1';
import {
  Condition,
  parseCondition,
  printCondition,
} from './RuleCondition.utils';

interface NodeProps {
  node: Condition;
  functions: PolicyFunction[];
  onChange: (node: Condition) => void;
}

function ConditionNode({ node, functions, onChange }: NodeProps) {
  const { t } = useTranslation();
  const group =
    typeof node === 'string' ? { any: false, items: node ? [node] : [] } : node;
  const [ids, setIds] = useState(() =>
    group.items.map(() => uniqueId('expression-'))
  );
  const append = (child: Condition) => {
    setIds([...ids, uniqueId('expression-')]);
    onChange({ ...group, items: [...group.items, child] });
  };
  const options = functions.map((fn) => ({
    label: fn.name ?? '',
    value: String(fn.examples?.[0] ?? fn.name + '()'),
  }));

  return (
    <Box
      className="tw:border-l tw:border-secondary tw:pl-3"
      direction="col"
      gap={2}>
      <NativeSelect
        aria-label={t('label.group')}
        options={[
          { value: 'all', label: t('label.all') },
          { value: 'any', label: t('label.any-one') },
        ]}
        value={group.any ? 'any' : 'all'}
        onChange={(event) =>
          onChange({ ...group, any: event.target.value === 'any' })
        }
      />
      {group.items.map((child, index) => {
        const edit = (next: Condition) =>
          onChange({
            ...group,
            items: group.items.map((item, i) => (i === index ? next : item)),
          });

        return (
          <Box align="start" gap={2} key={ids[index]}>
            <Box className="tw:flex-1" direction="col">
              {typeof child === 'string' ? (
                <Input
                  aria-label={t('label.expression')}
                  value={child}
                  onChange={edit}
                />
              ) : (
                <ConditionNode
                  functions={functions}
                  node={child}
                  onChange={edit}
                />
              )}
            </Box>
            <Button
              color="tertiary-destructive"
              size="xs"
              onPress={() => {
                setIds(ids.filter((_, i) => i !== index));
                onChange({
                  ...group,
                  items: group.items.filter((_, i) => i !== index),
                });
              }}>
              {t('label.remove')}
            </Button>
          </Box>
        );
      })}
      <Box align="center" gap={2}>
        <NativeSelect
          aria-label={t('label.add-condition')}
          options={[{ value: '', label: t('label.add-condition') }, ...options]}
          value=""
          onChange={(event) => append(event.target.value)}
        />
        <Button
          color="secondary"
          size="sm"
          onPress={() => append({ any: false, items: [] })}>
          {t('label.add-entity', { entity: t('label.group') })}
        </Button>
      </Box>
    </Box>
  );
}

interface RuleConditionProps {
  value: string;
  functions: PolicyFunction[];
  onChange: (value: string) => void;
}

export function RuleCondition({
  value,
  functions,
  onChange,
}: RuleConditionProps) {
  const { t } = useTranslation();
  const [text, setText] = useState(false);
  const [node, setNode] = useState<Condition>(() => parseCondition(value));
  const [lastValue, setLastValue] = useState(value);
  const [revision, setRevision] = useState(0);
  if (value !== lastValue) {
    setLastValue(value);
    setNode(parseCondition(value));
    setRevision(revision + 1);
  }
  const [validation, setValidation] = useState<{
    expression: string;
    valid: boolean;
  }>();
  const validate = async () => {
    try {
      const response = await validateRuleCondition(encodeURIComponent(value));
      setValidation({
        expression: value,
        valid: [200, 204].includes(response.status),
      });
    } catch {
      setValidation({ expression: value, valid: false });
    }
  };

  return (
    <Box direction="col" gap={2}>
      <Box align="center" justify="between">
        <Typography size="text-sm" weight="semibold">
          {t('label.condition')}
        </Typography>
        <Button color="link-color" size="xs" onPress={() => setText(!text)}>
          {text
            ? t('label.group')
            : t('label.edit-entity', { entity: t('label.text') })}
        </Button>
      </Box>
      {text ? (
        <TextArea
          aria-label={t('label.condition')}
          value={value}
          onChange={(expression) => {
            setNode(parseCondition(expression));
            onChange(expression);
          }}
        />
      ) : (
        <ConditionNode
          functions={functions}
          key={revision}
          node={node}
          onChange={(next) => {
            setNode(next);
            const expression =
              typeof next !== 'string' && !next.items.length
                ? ''
                : printCondition(next);
            setLastValue(expression);
            onChange(expression);
          }}
        />
      )}
      {value && (
        <Box align="center" gap={2}>
          <Button color="secondary" size="xs" onPress={validate}>
            {t('label.validate')}
          </Button>
          <Typography aria-live="polite" size="text-sm">
            {validation?.expression === value &&
              t(
                validation.valid
                  ? 'label.valid-condition'
                  : 'label.invalid-condition'
              )}
          </Typography>
          <Button
            color="tertiary"
            size="xs"
            onPress={() => {
              setNode('');
              onChange('');
            }}>
            {t('label.reset')}
          </Button>
        </Box>
      )}
    </Box>
  );
}
