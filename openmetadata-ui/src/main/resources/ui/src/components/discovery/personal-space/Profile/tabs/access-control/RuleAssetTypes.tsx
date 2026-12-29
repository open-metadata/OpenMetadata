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
  BadgeWithButton,
  Box,
  Button,
  ButtonGroup,
  ButtonGroupItem,
  ButtonUtility,
  Card,
  Checkbox,
  Input,
  Typography,
} from '@openmetadata/ui-core-components';
import { Edit01, Search, XClose } from '@openmetadata/ui-core-components/icons';
import { groupBy, kebabCase, upperFirst } from 'lodash';
import { ReactNode, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ResourceDescriptor } from '../../../../../../generated/entity/policies/accessControl/resourceDescriptor';
import { Rule } from '../../../../../../generated/entity/policies/policy';
import {
  getEntityNameLabel,
  getPluralizeEntityName,
} from '../../../../../../utils/EntityNameUtils';
import { RuleSection } from './RulePermissions';
import { anyAsset } from './RuleStorage.utils';

interface RuleAssetTypesProps {
  types: ResourceDescriptor[];
  rule: Rule;
  excluded: string[];
  onRemove?: () => void;
  metadata?: ReactNode;
  saved: boolean;
  open: boolean;
  setOpen: (value: boolean) => void;
  onChange: (types: string[]) => void;
}
const groupLabels: Record<string, string> = {
  'Data assets': 'ontology-data-assets',
  Services: 'service-plural',
  'AI assets': 'access-ai-assets',
  Governance: 'governance',
  'Data quality': 'data-quality',
  Knowledge: 'knowledge',
  Insights: 'insight-plural',
  Automation: 'automation',
  'People and access': 'identity-and-access',
  Collaboration: 'data-collaboration',
  Platform: 'platform',
  Other: 'other',
};

// The preview favors frequently used types. The expanded list keeps the catalog order.
const examples: Record<string, string[]> = {
  'Data assets': ['table', 'dashboard', 'pipeline', 'topic', 'chart'],
  Services: [
    'databaseService',
    'dashboardService',
    'pipelineService',
    'messagingService',
    'apiService',
  ],
  'AI assets': ['aiApplication', 'llmModel', 'mcpServer', 'aiSkill'],
  Governance: ['glossary', 'glossaryTerm', 'ontology', 'metric', 'domain'],
  'Data quality': ['testCase', 'testSuite', 'dataQualityDimension'],
  Knowledge: ['contextFile', 'folder', 'contextMemory'],
};

function previewTypes(group: string, items: string[]) {
  const preferred = (examples[group] ?? []).filter((type) =>
    items.includes(type)
  );

  return [...new Set([...preferred, ...items])].slice(0, 5);
}

export function RuleAssetTypes({
  types,
  rule,
  excluded,
  onRemove,
  metadata,
  saved,
  open,
  setOpen,
  onChange,
}: RuleAssetTypesProps) {
  const { t, i18n } = useTranslation();
  const [editing, setEditing] = useState(false);
  const [search, setSearch] = useState('');

  const [expanded, setExpanded] = useState<string[]>([]);
  const any = anyAsset(rule);
  const selected = rule.resources;
  const index = new Map(
    types.flatMap(({ name, group }) => (name ? [[name, group] as const] : []))
  );
  const available = [...new Set([...index.keys(), ...selected])].filter(
    (type) => !excluded.includes(type) && type.toLowerCase() !== 'all'
  );
  const groupOf = (name: string) => index.get(name) || 'Other';
  const label = (name: string) => getEntityNameLabel(name) || name;
  const plural = (name: string) => {
    const value = getPluralizeEntityName(name) || name;

    return i18n.language.startsWith('en')
      ? upperFirst(value.toLowerCase())
      : value;
  };
  const previewLabel = (type: string, position: number) => {
    const key = 'label.' + kebabCase(type) + '-plural';
    const value = i18n.exists?.(key)
      ? t(key)
      : getPluralizeEntityName(type) || type;
    if (!i18n.language.startsWith('en')) {
      return value;
    }
    const words = value.replace(/\b[A-Z][a-z]+/g, (word) => word.toLowerCase());
    const label = type.endsWith('Service')
      ? words.replace(/ service$/, ' services')
      : words;

    return position === 0 ? upperFirst(label) : label;
  };
  const groupName = (group: string) =>
    groupLabels[group] ? t('label.' + groupLabels[group]) : group;
  const query = search.trim().toLowerCase();
  const groups = groupBy(
    available.filter((type) =>
      [type, label(type), plural(type), groupName(groupOf(type))]
        .join(' ')
        .toLowerCase()
        .includes(query)
    ),
    groupOf
  );
  const order = Object.keys(groupLabels);
  const chips = Object.entries(groupBy(selected, groupOf)).flatMap(
    ([group, members]) => {
      const typesInGroup = types.filter(
        (type) => type.group === group && type.name
      );

      return members.length > 1 &&
        typesInGroup.length === members.length &&
        typesInGroup.every((type) => members.includes(type.name ?? ''))
        ? [{ title: groupName(group), members }]
        : members.map((name) => ({ title: plural(name), members: [name] }));
    }
  );
  const remove = (items: string[]) =>
    onChange(selected.filter((type) => !items.includes(type)));

  const toggleLabel = () => {
    if (open) {
      return t('label.done');
    }

    return t(selected.length ? 'label.change' : 'label.access-choose');
  };
  const setActions = () =>
    onRemove && (
      <Box className="tw:ml-auto">
        {metadata && (
          <ButtonUtility
            aria-expanded={editing}
            data-testid="edit-set-details"
            icon={Edit01}
            size="xl"
            tooltip={t('label.edit-entity', { entity: rule.name })}
            onPress={() => setEditing(!editing)}
          />
        )}
        <ButtonUtility
          data-testid="remove-asset-set"
          icon={XClose}
          size="xl"
          tooltip={t('label.remove-entity', {
            entity: rule.name || t('label.asset-plural-lowercase'),
          })}
          onPress={onRemove}
        />
      </Box>
    );

  return (
    <RuleSection label={t('label.on-title')}>
      <Box align="center" className="tw:min-h-9" gap={2} wrap="wrap">
        {!onRemove && (
          <ButtonGroup
            disallowEmptySelection
            aria-label={t('label.asset-type')}
            className="tw:shrink-0"
            selectedKeys={[any ? 'any' : 'some']}
            size="sm"
            onSelectionChange={(keys) => {
              if (keys.has('any') === any) {
                return;
              }
              setSearch('');
              setOpen(any);
              onChange(any ? [] : ['all']);
            }}>
            <ButtonGroupItem data-testid="asset-scope-any" id="any">
              {t('label.access-any-asset')}
            </ButtonGroupItem>
            <ButtonGroupItem data-testid="asset-scope-some" id="some">
              {t('label.access-chosen-assets')}
            </ButtonGroupItem>
          </ButtonGroup>
        )}
        {!any && (
          <>
            {chips.map(({ title, members }) => (
              <BadgeWithButton
                buttonLabel={t('label.remove-entity', {
                  entity: members.length === 1 ? label(members[0]) : title,
                })}
                color="brand"
                key={members[0]}
                size="md"
                type="color"
                onButtonClick={() => remove(members)}>
                {title}
              </BadgeWithButton>
            ))}
            <Button
              aria-expanded={open}
              color="secondary"
              data-testid="choose-assets"
              size="xs"
              onPress={() => setOpen(!open)}>
              {toggleLabel()}
            </Button>
          </>
        )}
        {setActions()}
      </Box>
      {editing && metadata}
      {!any && open && (
        <Card className="tw:p-3" data-testid="asset-type-picker">
          <Input
            aria-label={t('label.asset-type')}
            icon={Search}
            inputDataTestId="asset-type-search"
            placeholder={t('label.access-search-types', {
              total: available.length,
            })}
            size="sm"
            value={search}
            onChange={setSearch}
          />
          {saved &&
            available.some(
              (name) =>
                !selected.includes(name) &&
                selected.some((item) => groupOf(item) === groupOf(name))
            ) && (
              <Typography className="tw:text-tertiary" size="text-xs">
                {t('label.access-new-types')}
              </Typography>
            )}
          <div className="tw:mt-2 tw:max-h-96 tw:divide-y tw:divide-secondary tw:overflow-y-auto">
            {Object.keys(groups)
              .sort((a, b) => order.indexOf(a) - order.indexOf(b))
              .map((group) => {
                const items = groups[group];
                const count = items.filter((type) =>
                  selected.includes(type)
                ).length;
                const show = expanded.includes(group) || Boolean(query);
                const preview = previewTypes(group, items)
                  .map(previewLabel)
                  .join(', ');
                const hint =
                  items.length > 5
                    ? preview +
                      ' ' +
                      t('label.access-more', { total: items.length - 5 })
                    : preview;

                return (
                  <div
                    className="tw:py-2"
                    data-testid={'asset-group-' + group}
                    key={group}>
                    <Box align="center" justify="between">
                      <Checkbox
                        hint={show ? undefined : hint}
                        isIndeterminate={count > 0 && count < items.length}
                        isSelected={count === items.length}
                        label={
                          <>
                            {groupName(group)}{' '}
                            <span className="tw:font-normal tw:text-tertiary">
                              {items.length}
                            </span>
                          </>
                        }
                        onChange={(checked) =>
                          checked
                            ? onChange([...new Set([...selected, ...items])])
                            : remove(items)
                        }
                      />
                      {!query && (
                        <Button
                          aria-expanded={show}
                          color="tertiary"
                          size="xs"
                          onPress={() =>
                            setExpanded(
                              show
                                ? expanded.filter((key) => key !== group)
                                : [...expanded, group]
                            )
                          }>
                          {t(show ? 'label.hide' : 'label.show')}
                        </Button>
                      )}
                    </Box>
                    {show && (
                      <Box className="tw:mt-2 tw:pl-5" gap={3} wrap="wrap">
                        {items.map((type) => (
                          <Checkbox
                            isSelected={selected.includes(type)}
                            key={type}
                            label={label(type)}
                            onChange={(checked) =>
                              checked
                                ? onChange([...selected, type])
                                : remove([type])
                            }
                          />
                        ))}
                      </Box>
                    )}
                  </div>
                );
              })}
            {!Object.keys(groups).length && (
              <Typography size="text-sm">
                {t('label.no-results-found')}
              </Typography>
            )}
          </div>
        </Card>
      )}
    </RuleSection>
  );
}
