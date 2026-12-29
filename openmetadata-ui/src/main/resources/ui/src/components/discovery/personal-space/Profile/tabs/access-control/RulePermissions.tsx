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
  Card,
  Checkbox,
  Input,
  Typography,
} from '@openmetadata/ui-core-components';
import { Search } from '@openmetadata/ui-core-components/icons';
import { ReactNode, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  Effect,
  Operation,
  Rule,
} from '../../../../../../generated/entity/policies/policy';
import {
  categories,
  category,
  Category,
  isSeparate,
  operationLabel,
} from './PermissionMatrix.utils';
import { changeOperation, isSpecial } from './RuleStorage.utils';

export function RuleSection({
  label,
  children,
}: {
  label: string;
  children: ReactNode;
}) {
  return (
    <fieldset
      aria-label={label}
      className="tw:flex tw:min-w-0 tw:items-start tw:gap-4">
      <Typography
        className="tw:w-20 tw:shrink-0 tw:pt-2 tw:text-primary"
        size="text-sm"
        weight="semibold">
        {label}
      </Typography>
      <Box className="tw:min-w-0 tw:flex-1" direction="col" gap={3}>
        {children}
      </Box>
    </fieldset>
  );
}

interface RulePermissionsProps {
  rule: Rule;
  actions: Operation[];
  onChange: (patch: Partial<Rule>) => void;
}
const broad: Partial<Record<Category, Operation>> = {
  edit: Operation.EditAll,
  view: Operation.ViewAll,
};

export function RulePermissions({
  rule,
  actions,
  onChange,
}: RulePermissionsProps) {
  const { t } = useTranslation();
  const ops = rule.operations;
  const all = ops.includes(Operation.All);
  const [open, setCategory] = useState<Category>();
  const [search, setSearch] = useState('');
  const setOpen = (next?: Category) => {
    setCategory(next);
    setSearch('');
  };
  const [limited, setLimited] = useState<Category[]>([]);
  const separate = actions.filter(isSeparate);
  const other = (id: Category) =>
    ops.filter((op) => isSeparate(op) || category(op) !== id);
  const field = (op: Operation) => {
    const label = operationLabel(op, t);
    const prefix = t('label.' + category(op)) + ' ';

    return label.startsWith(prefix) ? label.slice(prefix.length) : label;
  };

  const actionNote = (id: Category) => {
    if (id === 'view') {
      return t('label.access-all-view');
    }

    return t('label.all-entity', {
      entity: t(broad[id] ? 'label.field-plural' : 'label.action-plural'),
    });
  };
  const selectable = (op: Operation) => {
    if (op === Operation.EditTask && ops.includes(Operation.EditAll)) {
      return false;
    }

    return op !== Operation.All && !isSpecial(op) && !isSeparate(op);
  };
  const actionState = (id: Category) => {
    const items = actions.filter(
      (op) => selectable(op) && category(op) === id && op !== broad[id]
    );
    const picked = items.filter((op) => ops.includes(op));
    const op = broad[id];
    const complete = op
      ? ops.includes(op)
      : items.length > 0 && picked.length === items.length;
    const some = !complete && (limited.includes(id) || picked.length > 0);
    const label = t(id === 'task' ? 'label.task-plural' : 'label.' + id);
    const canLimit = items.length > 0 && Boolean(op || items.length > 1);

    return {
      items,
      picked,
      complete,
      some,
      label,
      canLimit,
      note: actionNote(id),
    };
  };
  const selection = (id: Category, complete: boolean, some: boolean) => ({
    isIndeterminate: some && Boolean(broad[id]),
    isSelected: complete || (some && !broad[id]),
  });
  const choose = (id: Category, items: Operation[], checked: boolean) => {
    const op = broad[id];
    if (op && !checked && !ops.includes(op)) {
      return;
    }
    const selected = op ? [op] : items;
    setOpen(undefined);
    setLimited(limited.filter((x) => x !== id));
    onChange({
      operations: checked
        ? selected.reduce(
            (next, item) => changeOperation(next, item, true),
            other(id)
          )
        : other(id),
    });
  };

  return (
    <>
      <RuleSection label={t('label.effect')}>
        <ButtonGroup
          disallowEmptySelection
          aria-label={t('label.effect')}
          className="tw:shrink-0"
          selectedKeys={[rule.effect]}
          size="sm"
          onSelectionChange={(keys) =>
            onChange({
              effect: keys.has(Effect.Deny) ? Effect.Deny : Effect.Allow,
            })
          }>
          <ButtonGroupItem id={Effect.Allow}>
            {t('label.access-allow')}
          </ButtonGroupItem>
          <ButtonGroupItem id={Effect.Deny}>
            {t('label.access-block')}
          </ButtonGroupItem>
        </ButtonGroup>
      </RuleSection>
      <RuleSection
        label={t(
          rule.effect === Effect.Allow
            ? 'label.access-can'
            : 'label.access-cannot'
        )}>
        <Box align="start" gap={3} wrap="wrap">
          {' '}
          <ButtonGroup
            disallowEmptySelection
            aria-label={t('label.permissions')}
            className="tw:shrink-0"
            selectedKeys={[all ? 'anything' : 'choosing']}
            size="sm"
            onSelectionChange={(keys) => {
              if (keys.has('anything') === all) {
                return;
              }
              setOpen(undefined);
              setLimited([]);
              onChange({ operations: all ? [] : [Operation.All] });
            }}>
            <ButtonGroupItem
              data-testid="permission-scope-anything"
              id="anything">
              {t('label.access-anything')}
            </ButtonGroupItem>
            <ButtonGroupItem id="choosing">
              {t('label.access-chosen-actions')}
            </ButtonGroupItem>
          </ButtonGroup>
          {!all && separate.length > 0 && (
            <details
              className="tw:min-w-0 tw:flex-1 tw:text-sm tw:text-secondary"
              open={separate.some((op) => ops.includes(op))}>
              <summary className="tw:cursor-pointer tw:py-1">
                {t('label.other')}
              </summary>
              <Box gap={3} wrap="wrap">
                {separate.map((op) => (
                  <Checkbox
                    isSelected={ops.includes(op)}
                    key={op}
                    label={operationLabel(op, t)}
                    onChange={(checked) =>
                      onChange({
                        operations: changeOperation(ops, op, checked),
                      })
                    }
                  />
                ))}
              </Box>
            </details>
          )}
        </Box>
        {all ? (
          <Typography className="tw:text-tertiary" size="text-sm">
            {t('label.access-all-note')}
          </Typography>
        ) : (
          <Box direction="col" gap={1}>
            {categories.map((id) => {
              const { items, picked, complete, some, label, canLimit, note } =
                actionState(id);
              if (
                !items.length &&
                !(broad[id] && actions.includes(broad[id]))
              ) {
                return null;
              }

              return (
                <Box
                  align="start"
                  data-testid={'action-' + id}
                  gap={3}
                  key={id}>
                  <Checkbox
                    className="tw:w-24 tw:shrink-0 tw:py-1.5"
                    {...selection(id, complete, some)}
                    label={label}
                    onChange={(checked) => choose(id, items, checked)}
                  />
                  <Box className="tw:min-w-0 tw:flex-1" direction="col" gap={2}>
                    {complete && (
                      <Box align="center" className="tw:min-h-8" gap={3}>
                        <Typography className="tw:text-tertiary" size="text-sm">
                          {note}
                        </Typography>
                        {canLimit && (
                          <Button
                            color="link-color"
                            data-testid={'limit-' + id}
                            size="sm"
                            onPress={() => {
                              setLimited([...limited, id]);
                              setOpen(id);
                              onChange({ operations: other(id) });
                            }}>
                            {t('label.access-limit')}
                          </Button>
                        )}
                      </Box>
                    )}
                    {some && (
                      <>
                        <Box
                          align="center"
                          className="tw:min-h-8"
                          gap={1}
                          wrap="wrap">
                          <Typography
                            className="tw:mr-1 tw:text-tertiary"
                            size="text-sm">
                            {t('label.ontology-only-values')}
                          </Typography>
                          {picked.map((op) => (
                            <BadgeWithButton
                              buttonLabel={t('label.remove-entity', {
                                entity: field(op),
                              })}
                              color="brand"
                              key={op}
                              size="md"
                              type="color"
                              onButtonClick={() => {
                                setLimited([...limited, id]);
                                onChange({
                                  operations: changeOperation(ops, op, false),
                                });
                              }}>
                              {field(op)}
                            </BadgeWithButton>
                          ))}
                          <Button
                            aria-expanded={open === id}
                            color="secondary"
                            size="xs"
                            onPress={() =>
                              setOpen(open === id ? undefined : id)
                            }>
                            {t(open === id ? 'label.done' : 'label.change')}
                          </Button>
                          <span className="tw:ml-2">
                            <Button
                              color="link-color"
                              size="sm"
                              onPress={() => choose(id, items, true)}>
                              {t('label.remove-entity', {
                                entity: t('label.limit').toLocaleLowerCase(),
                              })}
                            </Button>
                          </span>
                        </Box>
                        {open === id && (
                          <Card>
                            <Box className="tw:p-3" direction="col" gap={3}>
                              <Input
                                aria-label={t('label.search')}
                                icon={Search}
                                inputDataTestId="operation-search"
                                placeholder={t('label.search')}
                                size="sm"
                                value={search}
                                onChange={setSearch}
                              />
                              <Box
                                className="tw:grid tw:grid-cols-1 tw:sm:grid-cols-2 tw:xl:grid-cols-3"
                                gap={3}>
                                {items
                                  .sort()
                                  .filter((op) =>
                                    (field(op) + ' ' + op)
                                      .toLocaleLowerCase()
                                      .includes(
                                        search.trim().toLocaleLowerCase()
                                      )
                                  )
                                  .map((op) => (
                                    <Checkbox
                                      data-testid={'operation-' + op}
                                      isSelected={picked.includes(op)}
                                      key={op}
                                      label={field(op)}
                                      onChange={(checked) =>
                                        onChange({
                                          operations: changeOperation(
                                            ops,
                                            op,
                                            checked
                                          ),
                                        })
                                      }
                                    />
                                  ))}
                              </Box>
                            </Box>
                          </Card>
                        )}
                      </>
                    )}
                  </Box>
                </Box>
              );
            })}
          </Box>
        )}
      </RuleSection>
    </>
  );
}
