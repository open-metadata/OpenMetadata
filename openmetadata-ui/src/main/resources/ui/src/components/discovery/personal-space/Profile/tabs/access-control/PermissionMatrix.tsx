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
  Badge,
  Box,
  Button,
  Card,
  Table,
  Typography,
} from '@openmetadata/ui-core-components';
import { isEqual, kebabCase, upperFirst } from 'lodash';
import { useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Rule } from '../../../../../../generated/entity/policies/policy';
import { getEntityNameLabel } from '../../../../../../utils/EntityNameUtils';
import {
  appliesTo,
  categories,
  Category,
  category,
  matchesCategory,
  operationLabel,
  summary,
} from './PermissionMatrix.utils';
import { RuleSentence } from './RuleSentence';
import { isSpecial } from './RuleStorage.utils';

interface MatrixRow {
  resource: string;
  operation: string;
  access: string;
  policy?: string;
}
interface PermissionMatrixProps {
  rules?: Rule[];
  rows?: MatrixRow[];
}

const matrixLabels = {
  all: 'label.all',
  conditional: 'label.debug-conditional',
  blocked: 'label.debug-blocked',
  none: 'label.none',
};
const matrixTone = {
  all: 'tw:bg-utility-success-50 tw:text-utility-success-700',
  blocked: 'tw:bg-utility-error-50 tw:text-utility-error-700',
  conditional: 'tw:bg-utility-warning-50 tw:text-utility-warning-700',
  partial: 'tw:bg-utility-brand-50 tw:text-utility-brand-700',
  none: 'tw:text-quaternary',
};

const resourceOrder = [
  'table',
  'dashboard',
  'pipeline',
  'topic',
  'glossaryTerm',
  'ontology',
  'databaseService',
  'ingestionPipeline',
  'task',
  'user',
  'team',
  'role',
  'policy',
];

function matrixRows(rows: MatrixRow[]) {
  const grouped = new Map<string, MatrixRow[]>();
  for (const row of rows) {
    const group = grouped.get(row.resource) ?? [];
    group.push(row);
    grouped.set(row.resource, group);
  }
  // A combined label is safe only when every operation and its policy agree.
  const comparable = (resource: string) =>
    grouped
      .get(resource)
      ?.map(({ operation, access, policy }) => ({ operation, access, policy }))
      .sort((a, b) => a.operation.localeCompare(b.operation));
  const combined =
    grouped.has('role') && isEqual(comparable('role'), comparable('policy'));
  if (combined) {
    grouped.delete('policy');
  }
  const rank = (name: string) =>
    resourceOrder.includes(name)
      ? resourceOrder.indexOf(name)
      : resourceOrder.length;
  const resources = [...grouped.keys()].sort(
    (a, b) => rank(a) - rank(b) || a.localeCompare(b)
  );

  return { combined, resources, grouped };
}

function evaluatedLevel(values: MatrixRow[]): keyof typeof matrixTone {
  if (values.every((row) => row.access === 'Allow')) {
    return 'all';
  }
  if (values.every((row) => row.access === 'Deny')) {
    return 'blocked';
  }
  if (values.some((row) => row.access === 'Allow')) {
    return 'partial';
  }

  return values.some((row) => row.access === 'Conditional')
    ? 'conditional'
    : 'none';
}

const outcomes: Record<
  string,
  { label: string; color: 'success' | 'error' | 'warning' | 'gray' }
> = {
  Allow: { label: 'label.allowed', color: 'success' },
  Deny: { label: 'label.denied', color: 'error' },
  Conditional: { label: 'label.debug-conditional', color: 'warning' },
  NotAllow: { label: 'label.debug-no-rule', color: 'gray' },
};

function visibleMatrix(
  resources: string[],
  hasRules: boolean,
  expanded: boolean
) {
  const primary = resources.filter((resource) =>
    resourceOrder.includes(resource)
  );
  const showMore =
    hasRules && primary.length > 0 && primary.length < resources.length;
  const visibleResources = showMore && !expanded ? primary : resources;

  return { primary, showMore, visibleResources };
}

type MatrixCell = { resource: string; id: Category };

function selectedCell(
  choice: MatrixCell | null | undefined,
  rules: Rule[],
  edits: MatrixRow[]
): MatrixCell | null | undefined {
  // Resource descriptors may arrive after the role. A closed detail stays closed.
  if (
    choice === undefined &&
    rules.length &&
    evaluatedLevel(edits) === 'partial'
  ) {
    return { resource: 'table', id: 'edit' };
  }

  return choice;
}

export function PermissionMatrix({
  rules = [],
  rows = [],
}: PermissionMatrixProps) {
  const { t, i18n } = useTranslation();
  const [choice, select] = useState<MatrixCell | null>();
  const [expanded, setExpanded] = useState(false);
  const matrix = useMemo(() => matrixRows(rows), [rows]);
  const resources = useMemo(
    () => [...new Set(rules.flatMap((rule) => rule.resources))].sort(),
    [rules]
  );
  const evaluated = rows.length > 0;
  const { primary, showMore, visibleResources } = visibleMatrix(
    matrix.resources,
    rules.length > 0,
    expanded
  );
  const categoryLabel = (id: Category) =>
    t(id === 'task' ? 'label.task-plural' : 'label.' + id);
  const resourceLabel = (resource: string) => {
    if (resource === 'role' && matrix.combined) {
      return t('label.debug-roles-policies');
    }
    if (resource === 'ingestionPipeline') {
      return t('label.debug-ingestions');
    }
    const label = t('label.' + kebabCase(resource) + '-plural', {
      defaultValue: getEntityNameLabel(resource) || resource,
    });

    return i18n.language.startsWith('en')
      ? upperFirst(label.toLocaleLowerCase())
      : label;
  };
  const columns = [
    { id: 'resource', label: t('label.resource') },
    ...categories.map((id) => ({ id, label: t('label.' + id) })),
  ];
  const relevant = (resource: string, id: Category) =>
    (matrix.grouped.get(resource) ?? []).filter(
      (row) => category(row.operation) === id
    );
  const selection = selectedCell(choice, rules, relevant('table', 'edit'));
  const evaluatedCell = (resource: string, id: Category) => {
    const items = relevant(resource, id);
    if (!items.length) {
      return null;
    }
    const access = evaluatedLevel(items);
    const label =
      access === 'partial'
        ? t('label.current-of-total', {
            current: items.filter((item) => item.access === 'Allow').length,
            total: items.length,
          })
        : t(matrixLabels[access]);
    const selected = selection?.resource === resource && selection.id === id;

    return (
      <button
        aria-label={
          resourceLabel(resource) + ', ' + categoryLabel(id) + ': ' + label
        }
        aria-pressed={selected}
        className={`tw:block tw:h-8 tw:w-full tw:cursor-pointer tw:rounded-md tw:border-2 tw:text-xs tw:font-medium tw:outline-focus-ring tw:hover:opacity-80 tw:focus-visible:outline-2 ${
          matrixTone[access]
        } ${selected ? 'tw:border-brand' : 'tw:border-transparent'}`}
        type="button"
        onClick={() => select(selected ? null : { resource, id })}>
        {label}
      </button>
    );
  };
  const cell = (resource: string, id: Category) => {
    const access = summary(rules, id, resource);
    if (access === 'none') {
      return '—';
    }

    return (
      <Button
        aria-label={[
          resource,
          t('label.' + id),
          t('label.access-' + access),
        ].join(' ')}
        color={access === 'blocks' ? 'link-destructive' : 'link-color'}
        size="xs"
        onPress={() => select({ resource, id })}>
        {t('label.access-' + access)}
      </Button>
    );
  };

  return (
    <Box direction="col" gap={evaluated ? 4 : 2}>
      {evaluated ? (
        <Card
          className="tw:overflow-x-auto"
          data-testid="permission-matrix"
          variant="muted">
          <table
            aria-label={t('label.permission-plural')}
            className="tw:w-full tw:min-w-160 tw:table-fixed tw:text-left">
            <thead>
              <tr className="tw:border-b tw:border-secondary">
                <th className="tw:w-[22%] tw:px-4 tw:py-2" scope="col">
                  <Typography
                    className="tw:text-tertiary"
                    size="text-xs"
                    weight="semibold">
                    {t('label.debug-asset-type')}
                  </Typography>
                </th>
                {categories.map((id) => (
                  <th className="tw:py-2 tw:text-center" key={id} scope="col">
                    <Typography
                      className="tw:text-tertiary"
                      size="text-xs"
                      weight="semibold">
                      {categoryLabel(id)}
                    </Typography>
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {visibleResources.map((resource) => (
                <tr
                  className="tw:border-b tw:border-secondary tw:last:border-b-0"
                  key={resource}>
                  <th className="tw:px-4 tw:py-1.5" scope="row">
                    <Typography
                      className="tw:text-primary"
                      size="text-sm"
                      weight="medium">
                      {resourceLabel(resource)}
                    </Typography>
                  </th>
                  {categories.map((id) => (
                    <td className="tw:p-1" key={id}>
                      {evaluatedCell(resource, id)}
                    </td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </Card>
      ) : (
        <Box className="tw:overflow-x-auto" direction="col">
          <Table aria-label={t('label.permission-plural')} size="compact">
            <Table.Header columns={columns}>
              {(column) => (
                <Table.Head
                  id={column.id}
                  isRowHeader={column.id === 'resource'}
                  key={column.id}
                  label={column.label}
                  width={
                    evaluated && column.id === 'resource' ? '22%' : undefined
                  }
                />
              )}
            </Table.Header>
            <Table.Body
              dependencies={[rows, rules, selection]}
              items={resources.map((resource) => ({
                id: 'resource-' + resource,
                resource,
              }))}>
              {({ id, resource }) => (
                <Table.Row columns={columns} id={id} key={id}>
                  {(column) => (
                    <Table.Cell key={column.id}>
                      {column.id === 'resource'
                        ? getEntityNameLabel(resource) || resource
                        : cell(resource, column.id as Category)}
                    </Table.Cell>
                  )}
                </Table.Row>
              )}
            </Table.Body>
          </Table>
        </Box>
      )}
      {selection && (
        <Card data-testid="cell-detail" size="sm" variant="muted">
          <Card.Header
            extra={
              <Button color="tertiary" size="xs" onPress={() => select(null)}>
                {t('label.close')}
              </Button>
            }
            title={
              evaluated
                ? categoryLabel(selection.id) +
                  ', ' +
                  resourceLabel(selection.resource)
                : selection.resource + ' · ' + t('label.' + selection.id)
            }
          />
          <Card.Content>
            {!evaluated &&
              rules
                .filter(
                  (rule) =>
                    appliesTo(rule, selection.resource) &&
                    rule.operations.some(
                      (op) =>
                        !isSpecial(op) && matchesCategory(op, selection.id)
                    )
                )
                .map((rule) => (
                  <RuleSentence
                    key={rule.fullyQualifiedName ?? JSON.stringify(rule)}
                    rule={rule}
                  />
                ))}
            {rules.length > 0 && evaluated ? (
              <Box direction="col" gap={3}>
                {[
                  ...new Set(
                    relevant(selection.resource, selection.id).map(
                      (row) => row.access + '|' + (row.policy ?? '')
                    )
                  ),
                ].map((key) => {
                  const items = relevant(
                    selection.resource,
                    selection.id
                  ).filter(
                    (row) => row.access + '|' + (row.policy ?? '') === key
                  );
                  const { policy, access } = items[0];
                  const outcome = outcomes[access];

                  return (
                    <Box direction="col" gap={1} key={key}>
                      <Typography className="tw:text-tertiary" size="text-xs">
                        {t(
                          access === 'NotAllow'
                            ? 'label.access-excluded'
                            : outcome.label
                        )}{' '}
                        {policy}
                      </Typography>
                      <Box gap={1} wrap="wrap">
                        {items.map((row) => (
                          <Badge
                            color={outcome.color}
                            key={row.operation}
                            size="sm"
                            type="color">
                            {row.operation === 'EditCertification'
                              ? upperFirst(t('label.access-certify-action'))
                              : operationLabel(row.operation, t)}
                          </Badge>
                        ))}
                      </Box>
                    </Box>
                  );
                })}
              </Box>
            ) : (
              relevant(selection.resource, selection.id).map((row) => {
                const outcome = outcomes[row.access];

                return (
                  <Box align="center" gap={2} key={row.operation}>
                    <Badge color={outcome.color} size="sm" type="color">
                      {t(outcome.label)}
                    </Badge>
                    <Typography size="text-sm">
                      {operationLabel(row.operation, t)}
                    </Typography>
                    <Typography className="tw:text-tertiary" size="text-sm">
                      {row.policy}
                    </Typography>
                  </Box>
                );
              })
            )}
          </Card.Content>
        </Card>
      )}
      {showMore && (
        <Button
          aria-expanded={expanded}
          className="tw:self-start"
          color="link-gray"
          size="sm"
          onPress={() => {
            if (
              expanded &&
              selection &&
              !primary.includes(selection.resource)
            ) {
              select(null);
            }
            setExpanded(!expanded);
          }}>
          {expanded
            ? t('label.show-less')
            : t('label.show-all-count', { count: matrix.resources.length })}
        </Button>
      )}
    </Box>
  );
}
