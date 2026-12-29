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
  Table,
  Typography,
} from '@openmetadata/ui-core-components';
import { useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Rule } from '../../../../../../generated/entity/policies/policy';
import { getEntityNameLabel } from '../../../../../../utils/EntityNameUtils';
import {
  appliesTo,
  categories,
  Category,
  category,
  Level,
  matchesCategory,
  summary,
} from './PermissionMatrix.utils';
import { RuleSentence } from './RuleSentence';
import { isSpecial } from './RuleStorage.utils';

interface MatrixRow {
  resource: string;
  operation: string;
  access: string;
}
interface PermissionMatrixProps {
  rules?: Rule[];
  rows?: MatrixRow[];
}

export function PermissionMatrix({
  rules = [],
  rows = [],
}: PermissionMatrixProps) {
  const { t } = useTranslation();
  const [selection, select] = useState<{ resource: string; id: Category }>();
  const resources = useMemo(
    () =>
      [
        ...new Set([
          ...rules.flatMap((rule) => rule.resources),
          ...rows.map((row) => row.resource),
        ]),
      ].sort(),
    [rules, rows]
  );
  const columns = [
    { id: 'resource', label: t('label.resource') },
    ...categories.map((id) => ({ id, label: t('label.' + id) })),
  ];
  const relevant = (resource: string, id: Category) =>
    rows.filter(
      (row) => row.resource === resource && category(row.operation) === id
    );
  const level = (resource: string, id: Category): Level => {
    const values = relevant(resource, id).map((row) =>
      row.access.toLowerCase()
    );
    if (values.length && values.every((value) => value === 'notallow')) {
      return 'none';
    }
    if (!values.length) {
      return summary(rules, id, resource);
    }
    if (values.every((value) => ['allow', 'full'].includes(value))) {
      return 'full';
    }
    if (values.every((value) => ['deny', 'blocks'].includes(value))) {
      return 'blocks';
    }

    return 'limited';
  };
  const cell = (resource: string, id: Category) => {
    const access = level(resource, id);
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
    <Box direction="col" gap={2}>
      <Box className="tw:overflow-x-auto" direction="col">
        <Table aria-label={t('label.permission-plural')} size="compact">
          <Table.Header columns={columns}>
            {(column) => (
              <Table.Head
                id={column.id}
                isRowHeader={column.id === 'resource'}
                key={column.id}
                label={column.label}
              />
            )}
          </Table.Header>
          <Table.Body
            dependencies={[rows, rules]}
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
      {selection && (
        <Card size="sm" variant="muted">
          <Card.Header
            extra={
              <Button
                color="tertiary"
                size="xs"
                onPress={() => select(undefined)}>
                {t('label.close')}
              </Button>
            }
            title={selection.resource + ' · ' + t('label.' + selection.id)}
          />
          <Card.Content>
            {rules
              .filter(
                (rule) =>
                  appliesTo(rule, selection.resource) &&
                  rule.operations.some(
                    (op) => !isSpecial(op) && matchesCategory(op, selection.id)
                  )
              )
              .map((rule) => (
                <RuleSentence
                  key={rule.fullyQualifiedName ?? JSON.stringify(rule)}
                  rule={rule}
                />
              ))}
            {relevant(selection.resource, selection.id).map((row) => (
              <Typography as="p" key={row.operation} size="text-sm">
                {row.operation} · {row.access}
              </Typography>
            ))}
          </Card.Content>
        </Card>
      )}
    </Box>
  );
}
