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
  ButtonUtility,
  Dropdown,
  Input,
  Select,
  Skeleton,
  Table,
  TableCard,
  Tabs,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import { Search, Trash01 } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { useContext, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  LIST_PAGE_SIZE_OPTIONS,
  PAGE_SIZE_MEDIUM,
} from '../../../../../../constants/constants';
import { NO_PERMISSION_FOR_ACTION } from '../../../../../../constants/HelperTextUtil';
import { usePermissionProvider } from '../../../../../../context/PermissionProvider/PermissionProvider';
import { EntityType } from '../../../../../../enums/entity.enum';
import { ResourceEntity } from '../../../../../../enums/permissions.enum';
import { Operation } from '../../../../../../generated/entity/policies/policy';
import {
  useHashPagingParams,
  useSettingsHash,
} from '../../../../../../hooks/useSettingsHash';
import { getEntityName } from '../../../../../../utils/EntityNameUtils';
import {
  checkPermission,
  userPermissions,
} from '../../../../../../utils/PermissionsUtils';
import { showErrorToast } from '../../../../../../utils/ToastUtils';
import DeleteEntityPopover from '../../../../../common/DeleteWidget/DeleteEntityPopover';
import { AccessControlView } from './AccessControl.types';
import {
  accessRows,
  isBotReference,
  loadPolicies,
  loadRoles,
  matchesFilters,
} from './AccessList.utils';
import {
  categories,
  Category,
  policySummary,
  summary,
} from './PermissionMatrix.utils';
import { conditionDescription, describeRule } from './RuleSentence';

import { useCurrentUserPreferences } from '../../../../../../hooks/currentUserStore/useCurrentUserStore';
import { AccessSequenceContext } from './AccessControlExtensions.context';
const sizes = [12, ...LIST_PAGE_SIZE_OPTIONS];
interface AccessListProps {
  kind: 'roles' | 'policies';
  onNavigate: (view: AccessControlView) => void;
}

import type { TFunction } from 'i18next';

function accessColumns(roles: boolean, type: EntityType, t: TFunction) {
  const columns = [
    { id: 'name', label: t('label.' + type), className: 'tw:w-[24%]' },
    ...categories.map((id) => ({
      id,
      label: t(id === 'task' ? 'label.task-plural' : 'label.' + id),
      className: 'tw:w-[6.5%] tw:px-2',
    })),
    {
      id: 'assigned',
      label: t(roles ? 'label.access-given' : 'label.applies-to'),
      className: 'tw:w-[18%]',
    },
    {
      id: 'detail',
      label: t(roles ? 'label.policy-plural' : 'label.access-when-title'),
      className: 'tw:w-[19%]',
    },
  ];

  return columns;
}

function orderedRows(rows: ReturnType<typeof accessRows>, roles: boolean) {
  const rank = (scope: string) => {
    if (scope === 'everyone') {
      return 0;
    }

    return roles && scope === 'bot-plural' ? 2 : 1;
  };

  return rows.sort(
    (a, b) =>
      rank(a.scope) - rank(b.scope) ||
      getEntityName(a.entity).localeCompare(getEntityName(b.entity))
  );
}

function makeScopes(roles: boolean) {
  return [
    'all',
    'everyone',
    'team-plural',
    ...(roles ? ['people'] : []),
    'bot-plural',
    'not-used',
  ];
}

function useAccessPaging() {
  const { preferences, setPreference } = useCurrentUserPreferences();
  const preferred = preferences.accessControlPageSize ?? PAGE_SIZE_MEDIUM;
  const {
    page,
    pageSize = sizes.includes(preferred) ? preferred : PAGE_SIZE_MEDIUM,
    setPage,
  } = useHashPagingParams(sizes);
  const selectSize = (size: number) => {
    setPreference({ accessControlPageSize: size });
    setPage(1, undefined, undefined, size);
  };

  return { page, pageSize, setPage, selectSize };
}

export function AccessList({ kind, onNavigate }: AccessListProps) {
  const { t } = useTranslation();
  const setSequence = useContext(AccessSequenceContext);
  const roles = kind === 'roles';
  const type = roles ? EntityType.ROLE : EntityType.POLICY;
  const { permissions } = usePermissionProvider();
  const canDelete = checkPermission(
    Operation.Delete,
    roles ? ResourceEntity.ROLE : ResourceEntity.POLICY,
    permissions
  );
  const canView = userPermissions.hasViewPermissions(
    roles ? ResourceEntity.POLICY : ResourceEntity.ROLE,
    permissions
  );
  const {
    state: { params },
    updateParams,
  } = useSettingsHash();
  const { page, pageSize, setPage, selectSize } = useAccessPaging();
  const [rows, setRows] = useState<ReturnType<typeof accessRows>>([]);
  const [loading, setLoading] = useState(true);
  const [failed, setFailed] = useState(false);
  const [version, reload] = useState(0);
  const scopes = makeScopes(roles);
  const scope = scopes.includes(params.scope) ? params.scope : 'all';
  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    setLoading(true);
    setFailed(false);
    const fetchRows = async () => {
      if (!roles) {
        const [policies, assignments] = await Promise.all([
          loadPolicies(signal),
          canView ? loadRoles(signal) : [],
        ]);

        return accessRows(policies, [], false, assignments);
      }
      const entities = await loadRoles(signal);
      const policies =
        canView && entities.some((role) => role.policies?.length)
          ? await loadPolicies(signal)
          : [];

      return accessRows(entities, policies, true);
    };
    fetchRows()
      .then((data) => {
        if (!signal.aborted) {
          setRows(orderedRows(data, roles));
        }
      })
      .catch((error: AxiosError) => {
        if (!signal.aborted) {
          showErrorToast(error);
          setFailed(true);
        }
      })
      .finally(() => {
        if (!signal.aborted) {
          setLoading(false);
        }
      });

    return () => controller.abort();
  }, [roles, canView, version]);
  const filtered = useMemo(
    () => rows.filter((row) => matchesFilters(row, params)),
    [rows, params]
  );
  const matches = filtered.filter(
    (row) => scope === 'all' || row.scope === scope
  );
  const pages = Math.max(1, Math.ceil(matches.length / pageSize));
  const current = Math.max(1, Math.min(page, pages));
  const domains = [...new Set(rows.flatMap((row) => row.domains))].sort();
  const filter = (key: string, value: string) =>
    updateParams({
      [key]: value || undefined,
      page: undefined,
      cursor: undefined,
      cursorType: undefined,
    });

  const columns = accessColumns(roles, type, t);
  const scopeLabel = (id: string) => {
    if (id === 'people') {
      return t('label.access-direct');
    }
    if (!roles && id === 'team-plural') {
      return t('label.access-teams-roles');
    }

    return t('label.' + id);
  };
  const select = (key: string, values: readonly string[]) => {
    const label = t(
      key === 'permission' ? 'label.access-permission' : 'label.' + key
    );
    const items = [
      {
        id: '',
        label:
          key === 'effect'
            ? t('label.access-effects')
            : t('label.any-entity', { entity: label.toLocaleLowerCase() }),
      },
      ...values.map((id) => ({
        id,
        label:
          key === 'domain'
            ? id
            : t(
                'label.' +
                  ({
                    allow: 'access-allow',
                    deny: 'access-blocks',
                    task: 'task-plural',
                  }[id] ?? id)
              ),
      })),
    ];

    return (
      <Select
        aria-label={label}
        className="tw:w-44"
        data-testid={kind + '-filter-' + key}
        items={items}
        selectedKey={params[key] ?? ''}
        size="sm"
        onSelectionChange={(value) => filter(key, String(value ?? ''))}>
        {(item) => (
          <Select.Item id={item.id} key={item.id} label={item.label} />
        )}
      </Select>
    );
  };
  const renderDetail = ({
    entity,
    links,
    rules,
  }: Pick<(typeof rows)[number], 'entity' | 'links' | 'rules'>) => {
    const conditions = [...new Set(rules.map((rule) => rule.condition || ''))];
    const condition = conditions[0]
      ? conditionDescription(conditions[0], t)
      : t('label.access-always');
    const summary =
      conditions.length > 1 ? t('label.access-varies') : condition;
    const when = rules.length ? summary : '—';
    const link = links[0];

    return (
      <div className="tw:relative">
        {roles && links.length === 1 && canView ? (
          <Button
            className="tw:block tw:max-w-full tw:truncate tw:text-left tw:font-normal tw:text-tertiary"
            color="link-gray"
            size="sm"
            onPress={() =>
              onNavigate({
                type: 'policies-detail',
                name: getEntityName(link),
                fqn: link.fullyQualifiedName ?? link.name ?? '',
              })
            }>
            {getEntityName(link)}
          </Button>
        ) : (
          <Typography
            className="tw:text-tertiary"
            ellipsis={{ tooltip: true }}
            size="text-sm">
            {roles
              ? links.length +
                ' ' +
                t('label.policy-plural').toLocaleLowerCase()
              : when}
          </Typography>
        )}
        <div className="tw:absolute tw:right-0 tw:top-1/2 tw:-translate-y-1/2 tw:rounded-md tw:bg-primary tw:opacity-0 tw:group-hover/entry:opacity-100 tw:focus-within:opacity-100">
          <DeleteEntityPopover
            afterDeleteAction={() => {
              setPage(1, undefined, undefined, pageSize);
              reload((value) => value + 1);
            }}
            allowSoftDelete={false}
            data-testid={'delete-' + type + '-popover'}
            entityId={entity.id}
            entityName={getEntityName(entity)}
            entityType={type}>
            <ButtonUtility
              data-testid={'delete-action-' + getEntityName(entity)}
              icon={Trash01}
              isDisabled={!canDelete || entity.allowDelete === false}
              size="sm"
              tooltip={
                canDelete
                  ? t('label.delete-entity', { entity: t('label.' + type) })
                  : t(NO_PERMISSION_FOR_ACTION)
              }
            />
          </DeleteEntityPopover>
        </div>
      </div>
    );
  };
  const assignedTo = ({
    scope,
    teams,
    people,
    links,
  }: (typeof rows)[number]) => {
    if (scope === 'everyone') {
      return t('label.everyone');
    }
    const recipients = [...teams, ...people].map(getEntityName).join(', ');
    if (roles || recipients || !links.length) {
      return recipients || t('label.access-none');
    }
    if (links.every(isBotReference)) {
      return t(
        links.length === 1 ? 'label.access-bot-role' : 'label.access-bot-roles',
        { count: links.length }
      );
    }

    return links.map(getEntityName).join(', ');
  };

  const render = (row: (typeof rows)[number], id: string) => {
    const { entity, links, rules } = row;
    const openDetail = () => {
      const type = roles ? 'roles-detail' : 'policies-detail';
      setSequence?.({
        kind: type,
        entries: matches.map(({ entity: item }) => ({
          fqn: item.fullyQualifiedName ?? item.name,
          name: getEntityName(item),
        })),
      });
      onNavigate({
        type,
        fqn: entity.fullyQualifiedName ?? entity.name,
        name: getEntityName(entity),
      });
    };
    if (id === 'name') {
      return (
        <Button
          className="tw:block tw:max-w-full tw:truncate tw:text-left"
          color="link-color"
          data-testid={type + '-name'}
          size="sm"
          onPress={openDetail}>
          {getEntityName(entity)}
        </Button>
      );
    }
    if (id === 'assigned') {
      return (
        <Typography
          className="tw:text-secondary"
          ellipsis={{ tooltip: true }}
          size="text-sm">
          {assignedTo(row)}
        </Typography>
      );
    }
    if (id === 'detail') {
      return renderDetail({ entity, links, rules });
    }
    const { level, restrictions } = roles
      ? { level: summary(rules, id as Category), restrictions: [] }
      : policySummary(rules, id as Category);
    const label = level === 'none' ? '–' : t('label.access-' + level);
    const value = (
      <Typography
        className={
          {
            full: 'tw:text-success-primary',
            limited: 'tw:text-brand-secondary',
            blocks: 'tw:text-error-primary',
            none: 'tw:text-quaternary',
          }[level]
        }
        size="text-xs"
        weight="medium">
        {label}
        {restrictions.length ? '*' : ''}
      </Typography>
    );

    return restrictions.length ? (
      <Tooltip
        title={restrictions.map((rule) => describeRule(rule, t)).join(' · ')}
        triggerClassName="tw:focus-visible:outline-2 tw:outline-focus-ring"
        onTriggerPress={openDetail}>
        {value}
      </Tooltip>
    ) : (
      value
    );
  };

  return (
    <Box
      className="tw:px-8 tw:pb-8"
      data-testid={kind + '-list-container'}
      direction="col"
      gap={4}>
      <Box align="center" gap={3} wrap="wrap">
        <Input
          aria-label={t('label.search')}
          className="tw:min-w-44 tw:flex-1"
          icon={Search}
          inputDataTestId={kind + '-search'}
          placeholder={t('label.access-search')}
          size="sm"
          value={params.search ?? ''}
          onChange={(value) => filter('search', value)}
        />
        {select('permission', categories)}
        {select('effect', ['allow', 'deny'])}
        {select('domain', domains)}
      </Box>
      <Box className="tw:overflow-x-auto" direction="col">
        <Tabs
          selectedKey={scope}
          onSelectionChange={(key) => filter('scope', String(key))}>
          <Tabs.List
            aria-label={t('label.show')}
            className="tw:w-max"
            items={scopes.map((id) => ({
              id,
              label: scopeLabel(id),
              badge:
                id === 'all'
                  ? filtered.length
                  : filtered.filter((row) => row.scope === id).length,
            }))}
            size="sm"
            type="button-border"
          />
        </Tabs>
      </Box>
      <TableCard.Root size="compact" variant="muted">
        <Box className="tw:overflow-x-auto" direction="col">
          <Table
            aria-label={t('label.' + type + '-plural')}
            className="tw:table-fixed tw:min-w-200"
            data-testid={kind + '-list-table'}
            size="compact">
            <Table.Header columns={columns}>
              {(col) => (
                <Table.Head
                  className={col.className}
                  id={col.id}
                  isRowHeader={col.id === 'name'}
                  key={col.id}
                  label={col.label}
                />
              )}
            </Table.Header>
            <Table.Body
              dependencies={[canDelete, canView, loading, failed]}
              items={
                loading || failed
                  ? []
                  : matches.slice((current - 1) * pageSize, current * pageSize)
              }
              renderEmptyState={() => {
                if (loading) {
                  return <Skeleton className="tw:h-10 tw:w-full" />;
                }

                return failed ? (
                  <Button onPress={() => reload(version + 1)}>
                    {t('label.retry')}
                  </Button>
                ) : (
                  <Box align="center" direction="col" gap={1}>
                    <Typography size="text-sm">
                      {t('label.no-results-found')}
                    </Typography>
                    <Button
                      color="link-color"
                      size="sm"
                      onPress={() =>
                        updateParams({
                          permission: undefined,
                          effect: undefined,
                          scope: undefined,
                          domain: undefined,
                          search: undefined,
                          page: undefined,
                          cursor: undefined,
                          cursorType: undefined,
                        })
                      }>
                      {t('label.clear-filter-plural')}
                    </Button>
                  </Box>
                );
              }}>
              {(row) => (
                <Table.Row
                  className="tw:group/entry"
                  columns={columns}
                  data-testid={type + '-' + getEntityName(row.entity)}
                  id={row.id}
                  key={row.id}>
                  {(col) => (
                    <Table.Cell className={col.className} key={col.id}>
                      {render(row, col.id)}
                    </Table.Cell>
                  )}
                </Table.Row>
              )}
            </Table.Body>
          </Table>
        </Box>
      </TableCard.Root>
      <Box align="center" gap={3} justify="between" wrap="wrap">
        <Dropdown.Root>
          <Button
            aria-label={t('label.record-plural')}
            className="tw:font-normal tw:text-tertiary"
            color="link-gray"
            data-testid={kind + '-range'}
            size="sm">
            {t('label.access-range', {
              first: matches.length ? (current - 1) * pageSize + 1 : 0,
              last: Math.min(current * pageSize, matches.length),
              total: matches.length,
            })}
          </Button>
          <Dropdown.Popover placement="top start">
            <Dropdown.Menu
              aria-label={t('label.record-plural')}
              selectedKeys={[String(pageSize)]}
              selectionMode="single"
              onAction={(key) => {
                selectSize(Number(key));
              }}>
              {sizes.map((size) => (
                <Dropdown.Item
                  data-testid={'rows-per-page-option-' + size}
                  id={String(size)}
                  key={size}
                  textValue={String(size)}>
                  {size}
                </Dropdown.Item>
              ))}
            </Dropdown.Menu>
          </Dropdown.Popover>
        </Dropdown.Root>
        <Typography className="tw:text-tertiary" size="text-xs">
          {t(roles ? 'label.access-legend' : 'label.access-policy-legend')}
        </Typography>

        <Box gap={2}>
          <Button
            color="secondary"
            data-testid="previous"
            isDisabled={current === 1}
            size="sm"
            onPress={() =>
              setPage(current - 1, undefined, undefined, pageSize)
            }>
            {t('label.previous')}
          </Button>
          <Button
            color="secondary"
            data-testid="next"
            isDisabled={current === pages}
            size="sm"
            onPress={() =>
              setPage(current + 1, undefined, undefined, pageSize)
            }>
            {t('label.next')}
          </Button>
        </Box>
      </Box>
    </Box>
  );
}
