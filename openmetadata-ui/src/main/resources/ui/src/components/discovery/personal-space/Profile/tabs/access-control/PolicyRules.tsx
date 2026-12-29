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
  Card,
  ConfirmPopover,
  Typography,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { isEqual } from 'lodash';
import { useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  Effect,
  Operation,
  Policy,
  Rule,
} from '../../../../../../generated/entity/policies/policy';
import { useUnsavedChangesPrompt } from '../../../../../../hooks/discovery/personal-space/useUnsavedChangesPrompt';
import { patchPolicy } from '../../../../../../rest/rolesAPIV1';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../../utils/ToastUtils';
import UnsavedChangesPrompt from '../../components/UnsavedChangesPrompt';
import { PolicySpecial } from './PolicySpecial';
import { PolicyTestCard } from './PolicyTestCard';
import { validateConditions } from './RuleCondition.utils';
import { RuleEditor } from './RuleEditor';
import { RuleSentence } from './RuleSentence';
import {
  groupRules,
  isSpecial,
  RuleSet,
  storeRules,
  validRules,
} from './RuleStorage.utils';

function selectedGroup(groups: RuleSet[][], editName?: string) {
  if (editName === undefined) {
    return -1;
  }
  if (!editName) {
    return groups.length;
  }

  return groups.findIndex((group) =>
    group.some(
      ({ rule, agent }) => rule.name === editName || agent?.name === editName
    )
  );
}

function resolveDraft(
  groups: RuleSet[][],
  canEdit: boolean,
  editName: string | undefined,
  editing: RuleSet[] | undefined,
  hasDraft: boolean,
  saving: boolean
) {
  const selected = selectedGroup(groups, editName);
  const active = canEdit && selected >= 0;
  const sets = editing ??
    groups[selected] ?? [
      {
        rule: {
          name: '',
          effect: Effect.Allow,
          operations: [],
          resources: ['all'],
        },
      },
    ];
  const all = groups.slice();
  if (active) {
    all[selected] = sets;
  }

  const editingPolicy = active || hasDraft;

  return {
    selected,
    active,
    sets,
    rules: storeRules(all),
    editingPolicy,
    adding: active && selected === groups.length,
    missing: Boolean(editName) && selected < 0,
    disabled: !canEdit || saving,
    showActions: canEdit && !editingPolicy,
  };
}

interface PolicyRulesProps {
  policy: Policy;
  canEdit: boolean;
  editName?: string;
  onEdit: (name?: string) => void;
  onCancel: () => void;
  onSaved: (policy: Policy) => void;
}

function RuleActions({
  rules,
  saving,
  onEdit,
  setDraft,
}: {
  rules: Rule[];
  saving: boolean;
  onEdit: PolicyRulesProps['onEdit'];
  setDraft: (rules: Rule[]) => void;
}) {
  const { t } = useTranslation();

  return (
    <>
      <Box gap={2}>
        <Button
          color="secondary"
          data-testid="add-rule"
          isDisabled={saving}
          size="sm"
          onPress={() => onEdit()}>
          {t('label.add-rule')}
        </Button>
        {!rules.some(
          (rule) =>
            rule.operations.includes(Operation.ExecuteSparqlQuery) &&
            rule.effect === Effect.Deny
        ) && (
          <Button
            color="tertiary"
            size="sm"
            onPress={() =>
              setDraft([
                ...rules,
                {
                  name: 'BlockGraphQuery',
                  effect: Effect.Deny,
                  operations: [Operation.ExecuteSparqlQuery],
                  resources: ['all'],
                },
              ])
            }>
            {t('label.deny')} · {t('label.graph')} · {t('label.query')}
          </Button>
        )}
      </Box>
      {rules
        .filter(
          (rule) =>
            rule.effect === Effect.Deny &&
            rule.operations.length === 1 &&
            rule.operations.includes(Operation.ExecuteSparqlQuery)
        )
        .map((rule) => (
          <Button
            color="secondary"
            key={rule.name}
            size="xs"
            onPress={() => setDraft(rules.filter((item) => item !== rule))}>
            {t('label.remove')} · {rule.name}
          </Button>
        ))}
    </>
  );
}

function RulePreview({ policy, rules }: { policy: Policy; rules: Rule[] }) {
  const { t } = useTranslation();

  return (
    <>
      <PolicyTestCard
        disabled={!validRules(rules) || policy.version === undefined}
        draft={{
          policies: [
            {
              name: policy.name,
              displayName: policy.displayName,
              baseVersion: policy.version,
              rules,
            },
          ],
          roles: [],
          assignments: [],
        }}
        teams={policy.teams?.flatMap((team) => (team.name ? [team.name] : []))}
      />
      {!validRules(rules) && (
        <Typography className="tw:text-error-primary" size="text-sm">
          {t('message.field-text-is-invalid', {
            fieldText: t('label.rule'),
          })}
        </Typography>
      )}
    </>
  );
}

function PolicyRuleSession({
  policy,
  canEdit,
  editName,
  onEdit,
  onCancel,
  onSaved,
}: PolicyRulesProps) {
  const { t } = useTranslation();
  const [draft, setDraft] = useState<Rule[]>();
  const [saving, setSaving] = useState(false);
  const [editing, setEditing] = useState<RuleSet[]>();
  const groups = useMemo(
    () => groupRules(draft ?? policy.rules),
    [draft, policy.rules]
  );
  const {
    selected,
    active,
    sets,
    rules,
    adding,
    missing,
    editingPolicy,
    disabled,
    showActions,
  } = resolveDraft(groups, canEdit, editName, editing, Boolean(draft), saving);
  const dirty = Boolean(editing || draft) && !isEqual(rules, policy.rules);
  const { runGuarded, promptProps } = useUnsavedChangesPrompt(dirty);
  const cancel = () => {
    setDraft(undefined);
    setEditing(undefined);
    onCancel();
  };
  const save = async (next: Rule[]) => {
    const patch = compare({ rules: policy.rules }, { rules: next });
    if (!patch.length) {
      cancel();

      return true;
    }
    setSaving(true);
    try {
      if (!(await validateConditions(next, policy.rules))) {
        showErrorToast(t('label.invalid-condition'));

        return false;
      }
      const updated = await patchPolicy(patch, policy.id);
      setDraft(undefined);
      setEditing(undefined);
      onSaved(updated);
      showSuccessToast(
        t('server.entity-updated-success', { entity: t('label.policy') })
      );

      return true;
    } catch (error) {
      showErrorToast(error as AxiosError);

      return false;
    } finally {
      setSaving(false);
    }
  };
  const editor = <RuleEditor sets={sets} onChange={setEditing} />;
  const regular = groups.map((group, index) => {
    const { rule } = group[0];
    const special = rule.operations.every(isSpecial);
    if (special && selected !== index) {
      return null;
    }

    return (
      <Card
        data-testid={'rule-' + rule.name}
        key={rule.name}
        size="sm"
        variant="muted">
        <Card.Header
          extra={
            !editingPolicy && (
              <Box gap={1}>
                <Button
                  color="tertiary"
                  data-testid={'edit-rule-' + rule.name}
                  isDisabled={disabled}
                  size="xs"
                  onPress={() => onEdit(rule.name)}>
                  {t('label.edit')}
                </Button>
                <ConfirmPopover
                  confirmText={t('label.delete')}
                  data-testid="delete-rule-popover"
                  description={t(
                    'message.are-you-sure-you-want-to-delete-this-entity',
                    { entity: t('label.rule') }
                  )}
                  title={t('label.delete-entity', {
                    entity: storeRules([group])
                      .map((item) => item.name)
                      .join(', '),
                  })}
                  onConfirm={() =>
                    save(storeRules(groups.filter((_, i) => index !== i)))
                  }>
                  <Button
                    color="tertiary-destructive"
                    data-testid={'delete-rule-' + rule.name}
                    isDisabled={disabled}
                    size="xs">
                    {t('label.delete')}
                  </Button>
                </ConfirmPopover>
              </Box>
            )
          }
          title={rule.name}
        />
        <Card.Content>
          {active && selected === index ? (
            editor
          ) : (
            <Box direction="col" gap={2}>
              {storeRules([group]).map((item) => (
                <Box direction="col" gap={1} key={item.name}>
                  {item.name !== rule.name && (
                    <Typography size="text-xs" weight="medium">
                      {item.name}
                    </Typography>
                  )}
                  <RuleSentence rule={item} />
                  {item.description && (
                    <Typography size="text-xs">{item.description}</Typography>
                  )}
                </Box>
              ))}
            </Box>
          )}
        </Card.Content>
      </Card>
    );
  });

  return (
    <Box className="tw:p-4" direction="col" gap={3}>
      {missing && (
        <Typography size="text-sm">
          {t('label.no-entity-found', { entity: t('label.rule') })}
        </Typography>
      )}
      {regular}
      {adding && editor}
      <PolicySpecial
        disabled={disabled || active}
        rules={rules}
        onChange={setDraft}
      />
      {showActions && (
        <RuleActions
          rules={rules}
          saving={saving}
          setDraft={setDraft}
          onEdit={onEdit}
        />
      )}
      {editingPolicy && (
        <>
          <RulePreview policy={policy} rules={rules} />
          <Box gap={2} justify="end">
            <Button
              color="tertiary"
              isDisabled={saving}
              onPress={() => runGuarded(cancel)}>
              {t('label.cancel')}
            </Button>
            <UnsavedChangesPrompt {...promptProps} />
            <Button
              data-testid="save-rule"
              isDisabled={disabled || !validRules(rules)}
              isLoading={saving}
              onPress={() => void save(rules)}>
              {t('label.save')}
            </Button>
          </Box>
        </>
      )}
    </Box>
  );
}

export function PolicyRules(props: PolicyRulesProps) {
  const { policy, editName } = props;

  return (
    <PolicyRuleSession
      {...props}
      key={JSON.stringify([policy.id, policy.version, editName])}
    />
  );
}
