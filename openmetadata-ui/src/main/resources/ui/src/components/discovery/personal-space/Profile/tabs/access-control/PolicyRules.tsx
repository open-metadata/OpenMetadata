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
import { Plus } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { isEqual } from 'lodash';
import { useContext, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  Effect,
  Operation,
  Policy,
  Rule,
} from '../../../../../../generated/entity/policies/policy';
import { useUnsavedChangesPrompt } from '../../../../../../hooks/discovery/personal-space/useUnsavedChangesPrompt';
import { patchPolicy } from '../../../../../../rest/rolesAPIV1';
import { getEntityName } from '../../../../../../utils/EntityNameUtils';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../../utils/ToastUtils';
import UnsavedChangesPrompt from '../../components/UnsavedChangesPrompt';
import { AccessControlExtensionsContext } from './AccessControlExtensions.context';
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
          resources: ['table'],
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
  setDraft,
}: {
  rules: Rule[];
  saving: boolean;

  setDraft: (rules: Rule[]) => void;
}) {
  const { t } = useTranslation();

  return (
    <>
      <Box gap={2}>
        {!rules.some(
          (rule) =>
            rule.operations.includes(Operation.ExecuteSparqlQuery) &&
            rule.effect === Effect.Deny
        ) && (
          <Button
            color="tertiary"
            isDisabled={saving}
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
  const [collapsed, setCollapsed] = useState(false);
  const [draft, setDraft] = useState<Rule[]>();
  const [saving, setSaving] = useState(false);
  const [editing, setEditing] = useState<RuleSet[]>();
  const agentTypes = useContext(AccessControlExtensionsContext)?.agentTypes;
  const groups = useMemo(
    () =>
      groupRules(
        draft ?? policy.rules,
        agentTypes?.map(({ key }) => key)
      ),
    [draft, policy.rules, agentTypes]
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
  const dirty = [editing, draft].some(Boolean) && !isEqual(rules, policy.rules);
  const { runGuarded, promptProps } = useUnsavedChangesPrompt(dirty);
  const cancel = () => {
    setCollapsed(false);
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
      setCollapsed(false);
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
  const editor = (
    <RuleEditor
      reservedNames={storeRules(
        groups.filter((_, index) => index !== selected)
      ).map((rule) => rule.name)}
      sets={sets}
      onChange={setEditing}
    />
  );

  const cardSummary = (open: boolean, group: RuleSet[]) => {
    const current = sets[0].rule;
    if (open && !current.operations.length) {
      return (
        <Typography size="text-sm" weight="medium">
          {current.name || t('label.ontology-add-rule')}
        </Typography>
      );
    }

    const preview = open ? sets : group;
    if (
      preview.length > 1 &&
      preview.every(
        ({ rule, agent }) =>
          !agent && rule.description === preview[0].rule.description
      )
    ) {
      return (
        <RuleSentence
          additionalScopes={preview.slice(1).map((set) => set.rule)}
          rule={preview[0].rule}
        />
      );
    }

    return storeRules([preview]).map((item) => (
      <RuleSentence key={item.name} rule={item} />
    ));
  };
  const canToggle = (current: boolean) =>
    canEdit && (current || (!dirty && !adding));
  const finish = () => {
    if (dirty) {
      setCollapsed(!collapsed);
    } else {
      cancel();
    }
  };
  const isClosedSpecial = (rule: Rule, open: boolean) =>
    rule.operations.length && rule.operations.every(isSpecial) && !open;
  const card = (group: RuleSet[], index: number) => {
    const { rule } = group[0];
    const current = active && selected === index;
    const open = current && !collapsed;
    if (isClosedSpecial(rule, open)) {
      return null;
    }

    return (
      <Card
        className="tw:overflow-visible!"
        data-testid={'rule-' + rule.name}
        key={index === groups.length ? 'new-rule' : rule.name}
        variant="muted">
        <Box align="start" className="tw:px-4 tw:py-3" gap={3}>
          <Box
            className="tw:min-h-7 tw:min-w-0 tw:flex-1"
            direction="col"
            gap={1}>
            {cardSummary(current, group)}
          </Box>
          {canToggle(current) && (
            <Button
              aria-expanded={open}
              color="secondary"
              data-testid={'edit-rule-' + rule.name}
              isDisabled={disabled}
              size="xs"
              onPress={() => (current ? finish() : onEdit(rule.name))}>
              {t(open ? 'label.done' : 'label.edit')}
            </Button>
          )}
        </Box>
        {open && (
          <>
            {editor}
            {!adding && (
              <Box className="tw:px-4 tw:pb-4 tw:pt-1" justify="end">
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
                    color="secondary-destructive"
                    data-testid={'delete-rule-' + rule.name}
                    isDisabled={disabled}
                    size="sm">
                    {t('label.delete-entity', {
                      entity: t('label.rule-lowercase'),
                    })}
                  </Button>
                </ConfirmPopover>
              </Box>
            )}
          </>
        )}
      </Card>
    );
  };
  const shared = () => {
    const roles = policy.roles ?? [];
    if (roles.length < 2) {
      return null;
    }

    return (
      <details className="tw:text-warning-primary tw:text-sm">
        <summary className="tw:cursor-pointer">
          {t('label.access-shared', {
            names:
              roles.length + ' ' + t('label.role-plural').toLocaleLowerCase(),
          })}
        </summary>
        {roles.map(getEntityName).join(', ')}
      </details>
    );
  };
  const showSpecial = () =>
    !active &&
    (canEdit || rules.some((rule) => rule.operations.some(isSpecial)));
  const expandSpecial = () =>
    Boolean(draft) ||
    rules.some(
      (item) =>
        item.operations.includes(Operation.Impersonate) ||
        (item.operations.includes(Operation.ExecuteSparqlQuery) &&
          item.effect === Effect.Deny)
    );
  const showChanges = () => editingPolicy && (dirty || adding);
  const showAdd = () => canEdit && !adding;
  const missingTypes = () =>
    active && editing && sets.some(({ rule }) => !rule.resources.length);
  const canSave = () => !disabled && validRules(rules);

  const actions = () => (
    <Box align="center" gap={2} wrap="wrap">
      <Typography
        className="tw:flex-1 tw:text-primary"
        size="text-md"
        weight="semibold">
        {t('label.rule-plural')}
      </Typography>
      {shared()}
      {showChanges() && (
        <>
          <Button
            color="secondary"
            isDisabled={saving}
            size="sm"
            onPress={() => runGuarded(cancel)}>
            {t(dirty ? 'label.discard' : 'label.cancel')}
          </Button>
          <UnsavedChangesPrompt {...promptProps} />
          <Button
            data-testid="save-rule"
            isDisabled={!canSave()}
            isLoading={saving}
            size="sm"
            onPress={() => void save(rules)}>
            {t('label.save-changes')}
          </Button>
        </>
      )}
      {showAdd() && (
        <Button
          color="secondary"
          data-testid="add-rule"
          iconLeading={Plus}
          isDisabled={disabled || dirty}
          size="sm"
          onPress={() => onEdit()}>
          {t('label.ontology-add-rule')}
        </Button>
      )}
    </Box>
  );

  return (
    <Box align="start" data-testid="policy-detail" gap={6} wrap="wrap">
      <Box
        className="tw:min-w-0 tw:flex-1 tw:basis-96"
        data-testid="policy-rules"
        direction="col"
        gap={3}>
        {actions()}
        {missingTypes() && (
          <Typography
            aria-live="polite"
            className="tw:text-warning-primary"
            size="text-sm">
            {t('label.access-pick-type')}
          </Typography>
        )}
        {missing && (
          <Typography size="text-sm">
            {t('label.no-entity-found', { entity: t('label.rule') })}
          </Typography>
        )}
        {adding && card(sets, groups.length)}
        {groups.map(card)}
        {showSpecial() && (
          <details
            className="tw:text-sm tw:text-secondary"
            open={expandSpecial()}>
            <summary className="tw:cursor-pointer tw:py-2 tw:font-medium">
              {t('label.access-special')}
            </summary>
            <PolicySpecial
              disabled={disabled}
              rules={rules}
              onChange={setDraft}
            />
            {showActions && (
              <RuleActions rules={rules} saving={saving} setDraft={setDraft} />
            )}
          </details>
        )}
      </Box>
      <Box className="tw:w-full tw:shrink-0 tw:lg:w-80" direction="col" gap={4}>
        <RulePreview policy={policy} rules={rules} />
      </Box>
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
