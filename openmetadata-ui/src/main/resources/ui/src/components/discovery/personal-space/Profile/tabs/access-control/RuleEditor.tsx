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

import { Box, Button, Card, Input } from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { uniqueId } from 'lodash';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ResourceDescriptor } from '../../../../../../generated/entity/policies/accessControl/resourceDescriptor';
import {
  Operation,
  Rule,
} from '../../../../../../generated/entity/policies/policy';
import { Function as PolicyFunction } from '../../../../../../generated/type/function';
import {
  getPolicyFunctions,
  getPolicyResources,
} from '../../../../../../rest/rolesAPIV1';
import { showErrorToast } from '../../../../../../utils/ToastUtils';
import { RuleAssetTypes } from './RuleAssetTypes';
import { RuleCondition } from './RuleCondition';
import { RulePermissions } from './RulePermissions';
import { RuleSentence } from './RuleSentence';
import { RuleServiceAgents } from './RuleServiceAgents';
import {
  anyAsset,
  RuleSet,
  supportsAgents,
  updateSet,
} from './RuleStorage.utils';

interface RuleEditorProps {
  sets: RuleSet[];
  onChange: (sets: RuleSet[]) => void;
}

export function RuleEditor({ sets, onChange }: RuleEditorProps) {
  const { t } = useTranslation();
  const [resources, setResources] = useState<ResourceDescriptor[]>([]);
  const [functions, setFunctions] = useState<PolicyFunction[]>([]);
  const [attempt, retry] = useState(0);
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    let current = true;
    setFailed(false);
    Promise.all([getPolicyResources(), getPolicyFunctions()])
      .then(([types, fns]) => {
        if (current) {
          setResources(types.data.filter((resource) => !resource.internal));
          setFunctions(fns.data);
        }
      })
      .catch((error: AxiosError) => {
        if (current) {
          showErrorToast(error);
          setFailed(true);
        }
      });

    return () => {
      current = false;
    };
  }, [attempt]);
  const first = sets[0]?.rule;
  if (!first) {
    return null;
  }
  const replace = (index: number, set: RuleSet) =>
    onChange(sets.map((item, i) => (i === index ? set : item)));
  const update = (index: number, patch: Partial<Rule>) =>
    replace(index, updateSet(sets[index], patch));
  const types = resources.flatMap((resource) =>
    resource.name ? [resource.name] : []
  );
  const nextName = () => {
    let number = sets.length + 1;
    const names = new Set(
      sets.flatMap(({ rule, agent }) => [rule.name, agent?.name])
    );
    while (names.has(first.name + '-' + number)) {
      number++;
    }

    return first.name + '-' + number;
  };
  const selected = sets.flatMap((set) => set.rule.resources);
  const actions = [
    ...new Set<Operation>([
      ...first.operations,
      ...resources
        .filter(
          (resource) =>
            !selected.length ||
            anyAsset(first) ||
            selected.includes(resource.name ?? '')
        )
        .flatMap((resource) => resource.operations ?? []),
    ]),
  ];

  return (
    <Box data-testid="rule-form" direction="col" gap={4}>
      <Input
        isRequired
        data-testid="rule-name"
        label={t('label.rule-name')}
        value={first.name}
        onChange={(name) => update(0, { name })}
      />
      <Input
        label={t('label.description')}
        value={first.description ?? ''}
        onChange={(description) => update(0, { description })}
      />
      {failed && (
        <Button color="secondary" onPress={() => retry(attempt + 1)}>
          {t('label.retry')}
        </Button>
      )}
      <RulePermissions
        actions={actions}
        rule={first}
        onChange={(patch) => onChange(sets.map((set) => updateSet(set, patch)))}
      />
      {sets.map((set, index) => (
        <Card
          key={set.position ?? set.key ?? 'initial'}
          size="sm"
          variant="muted">
          <Card.Header
            extra={
              index > 0 && (
                <Button
                  color="link-destructive"
                  size="xs"
                  onPress={() => onChange(sets.filter((_, i) => index !== i))}>
                  {t('label.remove')}
                </Button>
              )
            }
            title={t('label.asset-type') + ' ' + (index + 1)}
          />
          <Card.Content>
            <Box direction="col" gap={3}>
              {index > 0 && (
                <>
                  <Input
                    isRequired
                    label={t('label.rule-name')}
                    value={set.rule.name}
                    onChange={(name) => update(index, { name })}
                  />
                  <Input
                    label={t('label.description')}
                    value={set.rule.description ?? ''}
                    onChange={(description) => update(index, { description })}
                  />
                </>
              )}
              <RuleAssetTypes
                excluded={sets
                  .filter((item) => item !== set)
                  .flatMap((item) => item.rule.resources)}
                multiple={sets.length > 1}
                rule={set.rule}
                saved={set.position !== undefined}
                types={types}
                onChange={(items) => update(index, { resources: items })}
              />
              {supportsAgents(set.rule) && (
                <RuleServiceAgents
                  set={set}
                  onChange={(next) => replace(index, next)}
                />
              )}
              <RuleCondition
                functions={functions}
                value={set.rule.condition ?? ''}
                onChange={(condition) =>
                  update(index, { condition: condition || undefined })
                }
              />
              {set.rule.operations.length > 0 &&
                set.rule.resources.length > 0 && (
                  <RuleSentence rule={set.rule} />
                )}
            </Box>
          </Card.Content>
        </Card>
      ))}
      {!anyAsset(first) && (
        <Button
          color="secondary"
          size="sm"
          onPress={() =>
            onChange([
              ...sets,
              {
                key: uniqueId('asset-set-'),
                rule: {
                  name: nextName(),
                  operations: first.operations,
                  effect: first.effect,
                  resources: [],
                },
              },
            ])
          }>
          {t('label.add-entity', { entity: t('label.asset-type') })}
        </Button>
      )}
    </Box>
  );
}
