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
  Checkbox,
  NativeSelect,
  Typography,
} from '@openmetadata/ui-core-components';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  Effect,
  Operation,
  Rule,
} from '../../../../../../generated/entity/policies/policy';
import { categories, category, operationLabel } from './PermissionMatrix.utils';
import { changeOperation, isSpecial } from './RuleStorage.utils';

interface RulePermissionsProps {
  rule: Rule;
  actions: Operation[];
  onChange: (patch: Partial<Rule>) => void;
}

export function RulePermissions({
  rule,
  actions,
  onChange,
}: RulePermissionsProps) {
  const { t } = useTranslation();
  const ops = rule.operations;
  const all = ops.includes(Operation.All);
  const [limited, setLimited] = useState<string[]>(() =>
    ['view', 'edit'].filter((id) =>
      ops.some((op) => category(op) === id && !op.endsWith('All'))
    )
  );
  const toggle = (op: Operation, checked: boolean) =>
    onChange({ operations: changeOperation(ops, op, checked) });

  return (
    <Box direction="col" gap={3}>
      <NativeSelect
        label={t('label.effect')}
        options={[
          { value: Effect.Allow, label: t('label.allowed') },
          { value: Effect.Deny, label: t('label.denied') },
        ]}
        value={rule.effect}
        onChange={(event) => onChange({ effect: event.target.value as Effect })}
      />
      <Checkbox
        isSelected={all}
        label={t('label.access-anything')}
        onChange={(checked) => toggle(Operation.All, checked)}
      />
      {!all &&
        categories.map((id) => {
          const items = actions.filter(
            (op) =>
              op !== Operation.All && !isSpecial(op) && category(op) === id
          );
          const broad: Operation | undefined = (
            { edit: Operation.EditAll, view: Operation.ViewAll } as Partial<
              Record<string, Operation>
            >
          )[id];
          const isLimited = limited.includes(id);
          if (!items.length) {
            return null;
          }

          return (
            <Box direction="col" gap={1} key={id}>
              {broad ? (
                <Box align="center" gap={3}>
                  <Checkbox
                    isIndeterminate={
                      isLimited && items.some((op) => ops.includes(op))
                    }
                    isSelected={ops.includes(broad)}
                    label={t('label.' + id)}
                    onChange={(checked) => {
                      if (isLimited && !checked) {
                        return;
                      }
                      setLimited(limited.filter((key) => key !== id));
                      onChange({
                        operations: [
                          ...ops.filter((op) => category(op) !== id),
                          ...(checked ? [broad] : []),
                        ],
                      });
                    }}
                  />
                  {ops.includes(broad) && (
                    <>
                      <Typography size="text-xs">
                        {t('label.all-entity', {
                          entity: t('label.field-plural'),
                        })}
                      </Typography>
                      <Button
                        color="link-color"
                        size="xs"
                        onPress={() => {
                          setLimited([...limited, id]);
                          toggle(broad, false);
                        }}>
                        {t('label.access-limit')}
                      </Button>
                    </>
                  )}
                </Box>
              ) : (
                <Typography size="text-sm" weight="medium">
                  {t('label.' + id)}
                </Typography>
              )}
              {(!broad || isLimited) && (
                <Box gap={3} wrap="wrap">
                  {items
                    .filter((op) => op !== broad)
                    .map((op) => (
                      <Checkbox
                        isSelected={ops.includes(op)}
                        key={op}
                        label={operationLabel(op, t)}
                        onChange={(checked) => toggle(op, checked)}
                      />
                    ))}
                </Box>
              )}
            </Box>
          );
        })}
    </Box>
  );
}
