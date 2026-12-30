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
  Typography,
} from '@openmetadata/ui-core-components';
import { Plus } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { uniqueId } from 'lodash';
import { useContext, useEffect, useState } from 'react';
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
import { AccessControlExtensionsContext } from './AccessControlExtensions.context';
import { RuleAssetTypes } from './RuleAssetTypes';
import { RuleCondition } from './RuleCondition';
import { RulePermissions } from './RulePermissions';

import { RuleServiceAgents } from './RuleServiceAgents';
import {
  anyAsset,
  RuleSet,
  supportsAgents,
  updateSet,
} from './RuleStorage.utils';

interface RuleEditorProps {
  sets: RuleSet[];
  reservedNames?: string[];
  onChange: (sets: RuleSet[]) => void;
}

export function RuleEditor({
  sets,
  onChange,
  reservedNames = [],
}: RuleEditorProps) {
  const { t } = useTranslation();
  const [picker, setPicker] = useState<number | undefined>(() =>
    sets[0]?.position === undefined && !sets[0]?.rule.name ? 0 : undefined
  );
  const agentTypes = useContext(AccessControlExtensionsContext)?.agentTypes;
  const applyChange = (set: RuleSet, patch: Partial<Rule>) =>
    updateSet(
      set,
      patch,
      undefined,
      supportsAgents(set.rule) ? undefined : agentTypes?.map(({ key }) => key)
    );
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
    replace(index, applyChange(sets[index], patch));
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

  // New sets share the footer. Persisted rules keep their own metadata.
  const updateMetadata = (
    index: number,
    patch: Partial<Pick<Rule, 'name' | 'description'>>
  ) => {
    if (index || sets.length === 1) {
      update(index, patch);

      return;
    }
    const primary = applyChange(sets[0], patch);
    const names = new Set([
      ...reservedNames,
      primary.rule.name,
      ...sets
        .filter((set) => set.position !== undefined)
        .map((set) => set.rule.name),
    ]);
    let number = 2;
    onChange([
      primary,
      ...sets.slice(1).map((set) => {
        if (set.position !== undefined) {
          return set;
        }
        while (names.has(primary.rule.name + '-' + number)) {
          number++;
        }

        return applyChange(
          set,
          patch.name === undefined
            ? patch
            : { name: primary.rule.name + '-' + number++ }
        );
      }),
    ]);
  };
  const metadata = (set: RuleSet, index: number) => (
    <Box
      className="tw:border-t tw:border-secondary tw:pt-5"
      gap={4}
      wrap="wrap">
      <Input
        className="tw:min-w-36 tw:flex-1"
        data-testid="rule-name"
        label={t('label.rule-name')}
        size="sm"
        value={set.rule.name}
        onChange={(name) => updateMetadata(index, { name })}
      />
      <Input
        className="tw:min-w-48 tw:flex-2"
        label={
          t('label.description') +
          ', ' +
          t('label.optional').toLocaleLowerCase()
        }
        placeholder={t('label.access-rule-description')}
        size="sm"
        value={set.rule.description ?? ''}
        onChange={(description) => updateMetadata(index, { description })}
      />
    </Box>
  );
  const removeSet = (index: number) => {
    setPicker(undefined);
    const remaining = sets.filter((_, i) => i !== index);
    if (
      index === 0 &&
      remaining[0].position === undefined &&
      !reservedNames.includes(first.name) &&
      !remaining.some((item) => item.rule.name === first.name)
    ) {
      remaining[0] = applyChange(remaining[0], { name: first.name });
    }
    onChange(remaining);
  };
  const split = () => {
    setPicker(sets.length);
    let number = sets.length + 1;
    const names = new Set([
      ...reservedNames,
      ...sets.map((set) => set.rule.name),
    ]);
    while (names.has(first.name + '-' + number)) {
      number++;
    }
    onChange([
      ...sets,
      {
        key: uniqueId('asset-set-'),
        rule: {
          name: first.name + '-' + number,
          description: first.description,
          condition: 'isOwner()',
          operations: first.operations,
          effect: first.effect,
          resources: [],
        },
      },
    ]);
  };

  return (
    <Box
      className="tw:border-t tw:border-secondary tw:p-4"
      data-testid="rule-form"
      direction="col"
      gap={5}>
      {failed && (
        <Button color="secondary" onPress={() => retry(attempt + 1)}>
          {t('label.retry')}
        </Button>
      )}
      <RulePermissions
        actions={actions}
        rule={first}
        onChange={(patch) =>
          onChange(sets.map((set) => applyChange(set, patch)))
        }
      />
      {sets.map((set, index) => (
        <Box
          className={
            sets.length > 1
              ? 'tw:rounded-lg tw:border tw:border-primary tw:p-3'
              : ''
          }
          data-testid={'rule-line-' + index}
          direction="col"
          gap={5}
          key={set.position ?? set.key ?? 'initial'}>
          <RuleAssetTypes
            excluded={sets
              .filter((item) => item !== set)
              .flatMap((item) => item.rule.resources)}
            metadata={
              index > 0 && set.position !== undefined
                ? metadata(set, index)
                : undefined
            }
            open={picker === index}
            rule={set.rule}
            saved={set.position !== undefined}
            setOpen={(open) => setPicker(open ? index : undefined)}
            types={resources}
            onChange={(items) => update(index, { resources: items })}
            onRemove={sets.length > 1 ? () => removeSet(index) : undefined}
          />
          {supportsAgents(set.rule) && (
            <RuleServiceAgents
              set={set}
              onChange={(next) => replace(index, next)}
            />
          )}
          <RuleCondition
            compact={sets.length > 1}
            functions={functions}
            value={set.rule.condition ?? ''}
            onChange={(condition) =>
              update(index, { condition: condition || undefined })
            }
          />
        </Box>
      ))}
      {!anyAsset(first) && (
        <Box align="center" gap={3} wrap="wrap">
          <Button
            color="secondary"
            data-testid="split-rule"
            iconLeading={Plus}
            size="xs"
            onPress={split}>
            {t('label.access-split')}
          </Button>
          <Typography className="tw:text-tertiary" size="text-xs">
            {t('label.access-split-note')}
          </Typography>
        </Box>
      )}
      {metadata(sets[0], 0)}
    </Box>
  );
}
