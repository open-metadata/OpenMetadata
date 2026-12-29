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
  Input,
  NativeSelect,
  PaginationCardWithControls,
  Skeleton,
  Table,
  TableCard,
  Tabs,
  Typography,
} from '@openmetadata/ui-core-components';
import { Trash01 } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { LIST_PAGE_SIZE_OPTIONS } from '../../../../../../constants/constants';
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
  loadPolicies,
  loadRoles,
  matchesFilters,
} from './AccessList.utils';
import { categories, Category, summary } from './PermissionMatrix.utils';

interface AccessListProps {
  kind: 'roles' | 'policies';
  onNavigate: (view: AccessControlView) => void;
}

export function AccessList({ kind, onNavigate }: AccessListProps) {
  const { t } = useTranslation();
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
  const {
    page,
    resolvedPageSize: pageSize,
    setPage,
    savePageSize,
  } = useHashPagingParams(LIST_PAGE_SIZE_OPTIONS);
  const [rows, setRows] = useState<ReturnType<typeof accessRows>>([]);
  const [loading, setLoading] = useState(true);
  const [failed, setFailed] = useState(false);
  const [version, reload] = useState(0);
  const scopes = [
    'all',
    'everyone',
    'team-plural',
    ...(roles ? ['people'] : []),
    'bot-plural',
    'not-used',
  ];
  const scope = scopes.includes(params.scope) ? params.scope : 'all';
  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    setLoading(true);
    setFailed(false);
    const fetchRows = async () => {
      if (!roles) {
        return accessRows(await loadPolicies(signal), [], false);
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
          setRows(data);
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
  const columns = ['name', ...categories, 'actions'].map((id) => ({
    id,
    label: t(id === 'actions' ? 'label.action-plural' : 'label.' + id),
  }));
  const select = (key: string, values: readonly string[]) => {
    const optionLabel = (value: string) =>
      t('label.' + (value === 'allow' ? 'allowed' : value));
    const label = t(
      key === 'permission' ? 'label.permission-plural' : 'label.' + key
    );

    return (
      <NativeSelect
        aria-label={label}
        options={[
          { value: '', label: t('label.any-entity', { entity: label }) },
          ...values.map((value) => ({
            value,
            label: key === 'domain' ? value : optionLabel(value),
          })),
        ]}
        value={params[key] ?? ''}
        onChange={(event) => filter(key, event.target.value)}
      />
    );
  };
  const render = (
    { entity, links, rules }: (typeof rows)[number],
    id: string
  ) => {
    if (id === 'name') {
      return (
        <Box align="start" direction="col" gap={1}>
          <Button
            color="link-color"
            data-testid={type + '-name'}
            size="sm"
            onPress={() =>
              onNavigate({
                type: roles ? 'roles-detail' : 'policies-detail',
                fqn: entity.fullyQualifiedName ?? entity.name,
                name: getEntityName(entity),
              })
            }>
            {getEntityName(entity)}
          </Button>
          {entity.description && (
            <Typography
              className="tw:text-tertiary tw:line-clamp-2"
              size="text-xs">
              {entity.description}
            </Typography>
          )}
          {canView && (
            <Box gap={1} wrap="wrap">
              {links.map((link) => (
                <Button
                  color="link-gray"
                  key={link.id}
                  size="xs"
                  onPress={() =>
                    onNavigate({
                      type: roles ? 'policies-detail' : 'roles-detail',
                      fqn: link.fullyQualifiedName ?? link.name ?? '',
                      name: getEntityName(link),
                    })
                  }>
                  {getEntityName(link)}
                </Button>
              ))}
            </Box>
          )}
        </Box>
      );
    }
    if (id === 'actions') {
      return (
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
            size="lg"
            tooltip={
              canDelete
                ? t('label.delete-entity', { entity: t('label.' + type) })
                : t(NO_PERMISSION_FOR_ACTION)
            }
          />
        </DeleteEntityPopover>
      );
    }
    const level = summary(rules, id as Category);

    return (
      <Typography
        className={
          {
            full: 'tw:text-success-primary',
            limited: 'tw:text-secondary',
            blocks: 'tw:text-error-primary',
            none: 'tw:text-tertiary',
          }[level]
        }
        size="text-xs"
        weight="medium">
        {level === 'none' ? '—' : t('label.access-' + level)}
      </Typography>
    );
  };

  return (
    <Box
      className="tw:px-8 tw:pb-8"
      data-testid={kind + '-list-container'}
      direction="col"
      gap={4}>
      <Input
        aria-label={t('label.search')}
        inputDataTestId={kind + '-search'}
        placeholder={t('label.access-search')}
        value={params.search ?? ''}
        onChange={(value) => filter('search', value)}
      />
      <Box gap={2}>
        {select('permission', categories)}
        {select('effect', ['allow', 'deny'])}
        {select('domain', domains)}
      </Box>
      <Tabs
        selectedKey={scope}
        onSelectionChange={(key) => filter('scope', String(key))}>
        <Tabs.List size="sm" type="underline">
          {scopes.map((key) => (
            <Tabs.Item id={key} key={key}>
              {t('label.' + key)} (
              {key === 'all'
                ? filtered.length
                : filtered.filter((row) => row.scope === key).length}
              )
            </Tabs.Item>
          ))}
        </Tabs.List>
      </Tabs>
      <TableCard.Root size="compact" variant="muted">
        <Box className="tw:overflow-x-auto" direction="col">
          <Table
            aria-label={t('label.' + type + '-plural')}
            data-testid={kind + '-list-table'}
            size="compact">
            <Table.Header columns={columns}>
              {(col) => (
                <Table.Head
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
                  t('label.no-results-found')
                );
              }}>
              {(row) => (
                <Table.Row
                  columns={columns}
                  data-testid={type + '-' + getEntityName(row.entity)}
                  id={row.id}
                  key={row.id}>
                  {(col) => (
                    <Table.Cell key={col.id}>{render(row, col.id)}</Table.Cell>
                  )}
                </Table.Row>
              )}
            </Table.Body>
          </Table>
        </Box>
        {matches.length > 0 && (
          <PaginationCardWithControls
            minimal
            page={current}
            pageSize={pageSize}
            pageSizeOptions={LIST_PAGE_SIZE_OPTIONS}
            total={pages}
            onPageChange={(next) =>
              setPage(next, undefined, undefined, pageSize)
            }
            onPageSizeChange={(size) => {
              savePageSize(size);
              setPage(1, undefined, undefined, size);
            }}
          />
        )}
      </TableCard.Root>
      <Typography className="tw:text-tertiary" size="text-xs">
        {t('label.access-legend')}
      </Typography>
    </Box>
  );
}
