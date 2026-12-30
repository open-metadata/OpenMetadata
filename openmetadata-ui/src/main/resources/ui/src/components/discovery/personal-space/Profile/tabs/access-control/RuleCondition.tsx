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
  ButtonGroup,
  ButtonGroupItem,
  ButtonUtility,
  Input,
  NativeSelect,
  TextArea,
  Typography,
} from '@openmetadata/ui-core-components';
import { Plus, XClose } from '@openmetadata/ui-core-components/icons';
import { groupBy, uniqueId } from 'lodash';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Function as PolicyFunction } from '../../../../../../generated/type/function';
import { validateRuleCondition } from '../../../../../../rest/rolesAPIV1';
import {
  Condition,
  parseCondition,
  printCondition,
} from './RuleCondition.utils';
import { RuleSection } from './RulePermissions';

interface NodeProps {
  node: Condition;
  functions: PolicyFunction[];
  onChange: (node: Condition) => void;
}

const TAGS = 'access-tags';
const ORIGIN = 'debug-from';
const REQUESTER = 'access-requester';
const secondaryGroups: Record<string, string> = {
  domain: 'task',
  [REQUESTER]: 'user',
};
const conditionLabels: Record<string, [string, string]> = {
  isOwner: ['ownership', 'owner'],
  noOwner: ['ownership', 'no-owner-lowercase'],
  matchTeam: ['ownership', 'access-same-team'],
  isReviewer: ['ownership', 'reviewer'],
  isServiceOwner: ['ownership', 'access-service-owner'],
  matchAnyTag: [TAGS, 'access-any-tag'],
  matchAllTags: [TAGS, 'access-all-tags'],
  matchAnyCertification: [TAGS, 'certification'],
  matchAnyDomain: ['domain', 'domain'],
  hasDomain: ['domain', 'has-domain'],
  noDomain: ['domain', 'no-domain'],
  matchAnyServiceType: [ORIGIN, 'service-type'],
  matchAnyServiceName: [ORIGIN, 'service-name'],
  matchAnyServiceEnvironment: [ORIGIN, 'environment'],
  matchAnyServiceTag: [ORIGIN, 'tag'],
  inAnyTeam: [REQUESTER, 'team'],
  hasAnyRole: [REQUESTER, 'role'],
  isImpersonated: [REQUESTER, 'allow-impersonation'],
  impersonatedBy: [REQUESTER, 'bot'],
  isTaskFiler: ['task', 'created-by'],
  isTaskAssignee: ['task', 'assignee'],
  isTaskReviewer: ['task', 'reviewer'],
  isAdminUser: ['user', 'admin'],
  isBotUser: ['user', 'bot'],
};

function example(fn: PolicyFunction) {
  const name = fn.name?.replace(/\(\)$/, '') ?? '';

  return String(
    fn.examples?.find(
      (value) => typeof value === 'string' && value.startsWith(name + '(')
    ) ?? name + '()'
  );
}

const EMPTY_TAG = "matchAnyTag('')";

function ConditionValue({
  value,
  onChange,
}: {
  value: string;
  onChange: (next: string) => void;
}) {
  const { t } = useTranslation();
  const tag = /^matchAnyTag\('((?:[^']|'')*)'\)$/.exec(value);
  if (!tag) {
    return (
      <Input
        aria-label={t('label.expression')}
        className="tw:flex-1"
        size="sm"
        value={value}
        onChange={onChange}
      />
    );
  }

  return (
    <Input
      isRequired
      aria-label={t('label.tag')}
      hint={value === EMPTY_TAG ? t('label.invalid-condition') : undefined}
      isInvalid={value === EMPTY_TAG}
      placeholder={t('label.tag')}
      size="sm"
      value={tag[1].replaceAll("''", "'")}
      onChange={(text) =>
        onChange("matchAnyTag('" + text.replaceAll("'", "''") + "')")
      }
    />
  );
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
    value: example(fn),
    label: conditionLabels[fn.name ?? '']
      ? t('label.' + conditionLabels[fn.name ?? ''][1])
      : fn.name ?? '',
  }));

  return (
    <Box direction="col" gap={3}>
      {group.items.map((child, index) => {
        const edit = (next: Condition) =>
          onChange({
            ...group,
            items: group.items.map((item, i) => (i === index ? next : item)),
          });
        const selected =
          typeof child === 'string'
            ? options.find((option) =>
                child
                  .replace(/^!/, '')
                  .startsWith(option.value.split('(')[0] + '(')
              )
            : undefined;

        return (
          <Box align="start" gap={2} key={ids[index]}>
            {typeof child === 'string' ? (
              <>
                <NativeSelect
                  aria-label={t('label.condition')}
                  className="tw:w-44 tw:shrink-0"
                  options={[
                    { value: '', label: t('label.custom') },
                    ...options,
                  ]}
                  selectClassName="tw:min-w-0 tw:w-full tw:py-2 tw:pl-3 tw:text-sm tw:font-normal"
                  value={selected?.value ?? ''}
                  onChange={(event) => edit(event.target.value)}
                />
                {/^!?isOwner\(\)$/.test(child) ? (
                  <NativeSelect
                    aria-label={t('label.owner')}
                    options={[
                      { value: 'isOwner()', label: t('label.access-owner') },
                      {
                        value: '!isOwner()',
                        label: t('label.access-not-owner'),
                      },
                    ]}
                    selectClassName="tw:py-2 tw:pl-3 tw:text-sm tw:font-normal"
                    value={child}
                    onChange={(event) => edit(event.target.value)}
                  />
                ) : (
                  <ConditionValue value={child} onChange={edit} />
                )}
              </>
            ) : (
              <Box
                className="tw:flex-1 tw:border-l tw:border-secondary tw:pl-3"
                direction="col">
                <ConditionNode
                  functions={functions}
                  node={child}
                  onChange={edit}
                />
              </Box>
            )}
            <ButtonUtility
              icon={XClose}
              size="xl"
              tooltip={t('label.remove')}
              onPress={() => {
                setIds(ids.filter((_, i) => i !== index));
                onChange({
                  ...group,
                  items: group.items.filter((_, i) => i !== index),
                });
              }}
            />
          </Box>
        );
      })}
      <Box align="center" gap={2} wrap="wrap">
        <Button
          color="secondary"
          data-testid="add-condition"
          iconLeading={Plus}
          size="xs"
          onPress={() => append(options[0]?.value ?? '')}>
          {t('label.add-condition-button')}
        </Button>
        <Button
          color="secondary"
          data-testid="add-group"
          size="xs"
          onPress={() =>
            append({
              any: true,
              items: [
                functions.some((fn) => fn.name === 'matchAnyTag')
                  ? EMPTY_TAG
                  : options[0]?.value ?? '',
              ],
            })
          }>
          {t('label.add-entity', {
            entity: t('label.group').toLocaleLowerCase(),
          })}
        </Button>
        {(group.items.length > 1 ||
          (typeof node !== 'string' && group.items.length > 0)) && (
          <NativeSelect
            aria-label={t('label.group')}
            options={[
              { value: 'all', label: t('label.all') },
              { value: 'any', label: t('label.any-one') },
            ]}
            selectClassName="tw:py-2 tw:pl-3 tw:text-sm tw:font-normal"
            value={group.any ? 'any' : 'all'}
            onChange={(event) =>
              onChange({ ...group, any: event.target.value === 'any' })
            }
          />
        )}
      </Box>
    </Box>
  );
}
interface RuleConditionProps {
  value: string;
  compact?: boolean;
  functions: PolicyFunction[];
  onChange: (value: string) => void;
}

export function RuleCondition({
  compact = false,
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

  const sorted = Object.keys(conditionLabels);
  const groups = groupBy(
    [...functions].sort(
      (a, b) => sorted.indexOf(a.name ?? '') - sorted.indexOf(b.name ?? '')
    ),
    (fn) => conditionLabels[fn.name ?? '']?.[0] ?? 'other'
  );
  const pick = (expression: string) => {
    setText(false);
    setNode(parseCondition(expression));
    onChange(expression);
  };
  const edit = (next: Condition) => {
    const commit = (expression: string) => {
      setLastValue(expression);
      onChange(expression);
    };
    setNode(next);
    if (typeof next === 'string') {
      commit(next);

      return;
    }
    if (!next.items.length) {
      commit('');

      return;
    }
    const first = next.items[0];
    commit(
      next.items.length === 1 && typeof first === 'string'
        ? first
        : printCondition(next)
    );
  };
  const active = Boolean(value) || text;
  const shortcuts = (key: string, secondary = false) => (
    <Box align="start" className="tw:min-w-0" gap={3} key={key}>
      <Typography
        className={
          secondary
            ? 'tw:shrink-0 tw:pt-1.5 tw:text-tertiary'
            : 'tw:w-36 tw:shrink-0 tw:pt-1.5 tw:text-tertiary'
        }
        size="text-xs">
        {t('label.' + key)}
      </Typography>
      <Box gap={2} wrap="wrap">
        {groups[key].map((fn) => (
          <Button
            color="secondary"
            data-testid={'start-' + fn.name}
            key={fn.name}
            size="xs"
            onPress={() => pick(example(fn))}>
            {conditionLabels[fn.name ?? '']
              ? t('label.' + conditionLabels[fn.name ?? ''][1])
              : fn.name}
          </Button>
        ))}
      </Box>
    </Box>
  );

  return (
    <RuleSection label={t('label.condition')}>
      <ButtonGroup
        disallowEmptySelection
        aria-label={t('label.condition')}
        className="tw:shrink-0"
        selectedKeys={[active ? 'when' : 'always']}
        size="sm"
        onSelectionChange={(keys) => {
          if (keys.has('always')) {
            pick('');
          } else if (!active) {
            const owner =
              functions.find((fn) => fn.name === 'isOwner') ?? functions[0];
            if (owner) {
              pick(example(owner));
            } else {
              setText(true);
            }
          }
        }}>
        <ButtonGroupItem id="always">
          {t('label.access-always')}
        </ButtonGroupItem>
        <ButtonGroupItem data-testid="condition-scope-when" id="when">
          {t('label.access-when')}
        </ButtonGroupItem>
      </ButtonGroup>
      {!active ? (
        <Box data-testid="condition-starts" direction="col" gap={2}>
          <Typography className="tw:text-tertiary" size="text-sm">
            {t('label.access-condition-help')}
          </Typography>
          {Object.keys(groups).map((key) => {
            if (!compact) {
              return shortcuts(key);
            }
            const partner = secondaryGroups[key];
            if (
              Object.keys(secondaryGroups).some(
                (primary) => groups[primary] && secondaryGroups[primary] === key
              )
            ) {
              return null;
            }

            return partner && groups[partner] ? (
              <Box className="tw:gap-x-6 tw:gap-y-2" key={key} wrap="wrap">
                {shortcuts(key)}
                {shortcuts(partner, true)}
              </Box>
            ) : (
              shortcuts(key)
            );
          })}
        </Box>
      ) : (
        <>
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
              onChange={edit}
            />
          )}
          <Box align="center" gap={2} justify="between">
            {text ? (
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
              </Box>
            ) : (
              <code className="tw:text-xs tw:text-tertiary tw:break-all">
                {value}
              </code>
            )}
            <Button color="link-color" size="sm" onPress={() => setText(!text)}>
              {t(text ? 'label.group' : 'label.access-as-text')}
            </Button>
          </Box>
        </>
      )}
    </RuleSection>
  );
}
