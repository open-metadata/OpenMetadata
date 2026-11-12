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
  Input,
  Table,
  Tabs,
  Typography,
} from '@openmetadata/ui-core-components';
import { Plus, Upload01 } from '@openmetadata/ui-core-components/icons';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useListSearchInput } from '../../../../components/common/atoms/navigation/useListSearchInput';
import { usePageHeader } from '../../../../components/common/atoms/navigation/usePageHeader';
import SomethingWentWrongPlaceholder from '../../../../components/common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import NextPrevious from '../../../../components/common/NextPrevious/NextPrevious';
import BusinessProcessImportDialog from '../../../../components/governance/businessProcess/BusinessProcessExchange/BusinessProcessImportDialog';
import PageLayoutV1 from '../../../../components/PageLayoutV1/PageLayoutV1';
import { usePermissionProvider } from '../../../../context/PermissionProvider/PermissionProvider';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { useSavedPageSize } from '../../../../hooks/paging/useSavedPageSize';
import { useBulkEntityPermissions } from '../../../../hooks/useEntityPermissions/useBulkEntityPermissions';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getDerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../../utils/PermissionsUtils';
import BusinessProcessDeleteDialog from './BusinessProcessDeleteDialog';
import BusinessProcessListEmpty from './BusinessProcessListEmpty';
import {
  BusinessProcessTab,
  BUSINESS_PROCESS_TABS,
} from './BusinessProcessListPage.utils';
import BusinessProcessListRow from './BusinessProcessListRow';
import { useBusinessProcessActions } from './useBusinessProcessActions';
import { useBusinessProcessList } from './useBusinessProcessList';

const TAB_LABEL_KEYS: Record<BusinessProcessTab, string> = {
  [BusinessProcessTab.ALL]: 'label.all',
  [BusinessProcessTab.PUBLISHED]: 'label.published',
  [BusinessProcessTab.DRAFTS]: 'label.draft-plural',
};

const COLUMNS = [
  { id: 'name', labelKey: 'label.name', className: 'tw:w-[36%]' },
  { id: 'domain', labelKey: 'label.domain', className: 'tw:w-[12%]' },
  { id: 'owner', labelKey: 'label.owner', className: 'tw:w-[12%]' },
  { id: 'steps', labelKey: 'label.steps', className: 'tw:w-[8%]' },
  { id: 'status', labelKey: 'label.status', className: 'tw:w-[14%]' },
  { id: 'updated', labelKey: 'label.last-updated', className: 'tw:w-[14%]' },
  { id: 'actions', labelKey: '', className: 'tw:w-[4%]' },
];

const BusinessProcessListPage = () => {
  const { t } = useTranslation();
  const { permissions } = usePermissionProvider();
  const { savedPageSize } = useSavedPageSize();
  const [tab, setTab] = useState(BusinessProcessTab.ALL);
  const [text, setText] = useState('');
  const [page, setPage] = useState(1);
  const [isImporting, setIsImporting] = useState(false);

  const canCreate = getDerivedPermissionFlags(
    permissions.businessProcess ?? DEFAULT_ENTITY_PERMISSION
  ).canCreate;

  const list = useBusinessProcessList({
    tab,
    text,
    page,
    pageSize: savedPageSize,
  });
  const actions = useBusinessProcessActions(list.refresh);
  const fqns = useMemo(
    () => list.rows.map((row) => row.fullyQualifiedName ?? row.name),
    [list.rows]
  );
  const { flagsByFqn } = useBulkEntityPermissions(
    ResourceEntity.BUSINESS_PROCESS,
    fqns
  );

  const onSearchChange = useCallback((value: string) => {
    setText(value);
    setPage(1);
  }, []);
  const clearFilters = useCallback(() => {
    setText('');
    setTab(BusinessProcessTab.ALL);
    setPage(1);
  }, []);
  const { searchInputProps } = useListSearchInput({
    searchQuery: text,
    onSearchChange,
  });

  const { pageHeader } = usePageHeader({
    titleKey: 'label.business-process-plural',
    descriptionMessageKey: 'message.business-process-list-subtitle',
    actions: canCreate ? (
      <Box gap={3}>
        <Button
          color="secondary"
          data-testid="import-business-process"
          iconLeading={Upload01}
          size="md"
          onPress={() => setIsImporting(true)}>
          {t('label.import-bpmn')}
        </Button>
        <Button
          color="primary"
          data-testid="add-business-process"
          iconLeading={Plus}
          isLoading={actions.isCreating}
          size="md"
          onPress={actions.create}>
          {t('label.new-business-process')}
        </Button>
      </Box>
    ) : undefined,
  });

  const isFirstRun =
    list.view === 'empty' && tab === BusinessProcessTab.ALL && !text;

  useEffect(() => {
    if (list.stepBackTo !== undefined) {
      setPage(list.stepBackTo);
    }
  }, [list.stepBackTo]);

  return (
    <PageLayoutV1 pageTitle={t('label.business-process-plural')}>
      {pageHeader}
      <Card
        className="tw:mb-5 tw:flex tw:min-h-0 tw:flex-1 tw:flex-col"
        data-testid="business-process-list"
        variant="elevated">
        <Box
          align="center"
          className="tw:border-b tw:border-secondary tw:px-6 tw:py-3"
          gap={5}
          justify="between">
          <Tabs
            selectedKey={tab}
            onSelectionChange={(key) => {
              setTab(key as BusinessProcessTab);
              setPage(1);
            }}>
            <Tabs.List size="sm" type="button-brand">
              {BUSINESS_PROCESS_TABS.map((each) => (
                <Tabs.Item
                  badge={list.counts?.[each]}
                  data-testid={`business-process-tab-${each}`}
                  id={each}
                  key={each}>
                  {t(TAB_LABEL_KEYS[each])}
                </Tabs.Item>
              ))}
            </Tabs.List>
          </Tabs>
          <Input
            className="tw:w-80"
            data-testid="business-process-search"
            {...searchInputProps}
            placeholder={t('message.business-process-search-placeholder')}
          />
        </Box>
        {list.view === 'error' && (
          <div
            className="tw:relative tw:min-h-70 tw:flex-1"
            data-testid="business-process-error">
            <SomethingWentWrongPlaceholder onReload={list.refresh} />
          </div>
        )}
        {list.view === 'empty' && (
          <BusinessProcessListEmpty
            canCreate={canCreate}
            isFirstRun={isFirstRun}
            onClearFilters={clearFilters}
            onCreate={actions.create}
            onImport={() => setIsImporting(true)}
          />
        )}
        {list.view === 'rows' && (
          <>
            <Table
              aria-label={t('label.business-process-plural')}
              className="tw:table-fixed"
              data-testid="business-process-table"
              size="sm">
              <Table.Header>
                {COLUMNS.map(({ id, labelKey, className }, i) => (
                  <Table.Head
                    className={className}
                    id={id}
                    isRowHeader={i === 0}
                    key={id}
                    label={labelKey && t(labelKey)}
                  />
                ))}
              </Table.Header>
              <Table.Body
                dependencies={[flagsByFqn, canCreate]}
                items={list.rows}>
                {(row) => (
                  <BusinessProcessListRow
                    canCreate={canCreate}
                    canDelete={
                      flagsByFqn[row.fullyQualifiedName ?? row.name]
                        ?.canDelete ?? false
                    }
                    row={row}
                    onAction={actions.onRowAction}
                    onOpen={actions.open}
                  />
                )}
              </Table.Body>
            </Table>
            <Box
              align="center"
              className="tw:border-t tw:border-secondary tw:px-6 tw:py-3"
              justify="between">
              <Typography
                color="secondary"
                data-testid="business-process-count"
                size="text-sm">
                {t('message.business-process-count', {
                  shown: list.rows.length,
                  count: list.total,
                })}
              </Typography>
              <NextPrevious
                isNumberBased
                currentPage={page}
                pageSize={savedPageSize}
                paging={{ total: list.pagedTotal }}
                pagingHandler={({ currentPage }) => setPage(currentPage)}
              />
            </Box>
          </>
        )}
      </Card>
      {isImporting && (
        <BusinessProcessImportDialog
          mode="new"
          onClose={() => setIsImporting(false)}
          onDone={() => {
            setIsImporting(false);
            actions.finishImport();
          }}
          onImport={actions.importFile}
        />
      )}
      {actions.toDelete && (
        <BusinessProcessDeleteDialog
          isDeleting={actions.isDeleting}
          name={getEntityName(actions.toDelete)}
          onClose={actions.cancelDelete}
          onConfirm={actions.confirmDelete}
        />
      )}
    </PageLayoutV1>
  );
};

export default BusinessProcessListPage;
