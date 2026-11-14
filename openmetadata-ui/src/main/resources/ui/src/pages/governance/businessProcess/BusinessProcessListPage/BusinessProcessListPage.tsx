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
import { Box, Button, Input } from '@openmetadata/ui-core-components';
import { Plus, Upload01 } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { Tab, TabList, Tabs } from 'react-aria-components';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useListSearchInput } from '../../../../components/common/atoms/navigation/useListSearchInput';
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
  LIST_GRID_CLASS,
  LIST_MIN_WIDTH_CLASS,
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
  { id: 'name', labelKey: 'label.name' },
  { id: 'domain', labelKey: 'label.domain' },
  { id: 'owner', labelKey: 'label.owner' },
  { id: 'steps', labelKey: 'label.steps' },
  { id: 'status', labelKey: 'label.status' },
  { id: 'updated', labelKey: 'label.last-updated-sentence' },
  { id: 'actions', labelKey: '' },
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

  const isFirstRun = tab === BusinessProcessTab.ALL && !text;

  useEffect(() => {
    if (list.stepBackTo !== undefined) {
      setPage(list.stepBackTo);
    }
  }, [list.stepBackTo]);

  return (
    <PageLayoutV1 pageTitle={t('label.business-process-plural')}>
      <div className="tw:min-h-full tw:bg-secondary">
        <div className="tw:mx-auto tw:flex tw:w-full tw:max-w-[1280px] tw:flex-col tw:gap-6 tw:px-8 tw:pt-7 tw:pb-12">
          <div className="tw:flex tw:flex-wrap tw:items-end tw:gap-4">
            <div className="tw:flex tw:min-w-65 tw:flex-1 tw:flex-col tw:gap-1">
              <h1 className="tw:m-0 tw:text-display-xs tw:font-semibold tw:text-primary">
                {t('label.business-process-plural')}
              </h1>
              <p className="tw:m-0 tw:max-w-[640px] tw:text-sm tw:text-pretty tw:text-tertiary">
                {t('message.business-process-list-description')}
              </p>
            </div>
            {canCreate && (
              <Box gap={2} wrap="wrap">
                <Button
                  color="secondary"
                  data-testid="import-business-process"
                  iconLeading={Upload01}
                  size="lg"
                  onPress={() => setIsImporting(true)}>
                  {t('label.import-bpmn')}
                </Button>
                <Button
                  color="primary"
                  data-testid="add-business-process"
                  iconLeading={Plus}
                  isLoading={actions.isCreating}
                  size="lg"
                  onPress={actions.create}>
                  {t('label.new-business-process')}
                </Button>
              </Box>
            )}
          </div>
          <div
            className="tw:rounded-xl tw:border tw:border-secondary tw:bg-primary tw:shadow-xs"
            data-testid="business-process-list">
            <div className="tw:flex tw:flex-wrap tw:items-center tw:gap-3 tw:border-b tw:border-secondary tw:px-4 tw:py-3">
              <Tabs
                selectedKey={tab}
                onSelectionChange={(key) => {
                  setTab(key as BusinessProcessTab);
                  setPage(1);
                }}>
                <TabList
                  aria-label={t('label.filter-plural')}
                  className="tw:flex tw:overflow-hidden tw:rounded-lg tw:border tw:border-primary tw:shadow-xs">
                  {BUSINESS_PROCESS_TABS.map((each) => (
                    <Tab
                      className={({ isSelected, isFocusVisible }) =>
                        classNames(
                          'tw:flex tw:cursor-pointer tw:items-center tw:gap-1.5 tw:border-r tw:border-primary tw:px-3.5 tw:py-2 tw:text-sm tw:font-semibold tw:outline-focus-ring tw:last:border-r-0',
                          isSelected
                            ? 'tw:bg-secondary tw:text-primary'
                            : 'tw:bg-primary tw:text-secondary',
                          isFocusVisible && 'tw:outline-2 tw:-outline-offset-2'
                        )
                      }
                      data-testid={`business-process-tab-${each}`}
                      id={each}
                      key={each}>
                      {t(TAB_LABEL_KEYS[each])}
                      {list.counts?.[each] !== undefined && (
                        <span className="tw:rounded-full tw:bg-tertiary tw:px-1.5 tw:text-xs tw:font-medium tw:text-secondary">
                          {list.counts[each]}
                        </span>
                      )}
                    </Tab>
                  ))}
                </TabList>
              </Tabs>
              <div className="tw:flex-1" />
              <Input
                className="tw:w-75 tw:max-w-full"
                data-testid="business-process-search"
                {...searchInputProps}
                placeholder={t('message.business-process-search-short')}
              />
            </div>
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
                <div className="tw:overflow-x-auto">
                  <div
                    aria-label={t('label.business-process-plural')}
                    className={LIST_MIN_WIDTH_CLASS}
                    data-testid="business-process-table"
                    role="table">
                    <div
                      className={`${LIST_GRID_CLASS} tw:border-b tw:border-secondary tw:bg-secondary tw:py-2.5 tw:text-xs tw:font-medium tw:text-tertiary`}
                      role="row">
                      {COLUMNS.map(({ id, labelKey }) => (
                        <span key={id} role="columnheader">
                          {labelKey ? (
                            t(labelKey)
                          ) : (
                            <span className="tw:sr-only">
                              {t('label.actions')}
                            </span>
                          )}
                        </span>
                      ))}
                    </div>
                    {list.rows.map((row) => (
                      <BusinessProcessListRow
                        canCreate={canCreate}
                        canDelete={
                          flagsByFqn[row.fullyQualifiedName ?? row.name]
                            ?.canDelete ?? false
                        }
                        key={row.id}
                        row={row}
                        onAction={actions.onRowAction}
                        onOpen={actions.open}
                      />
                    ))}
                  </div>
                </div>
                <Box
                  align="center"
                  className="tw:px-5 tw:py-3"
                  justify="between">
                  <span
                    className="tw:text-[13px] tw:text-tertiary"
                    data-testid="business-process-count">
                    {t('message.business-process-count', {
                      shown: list.total,
                      count: list.libraryTotal,
                    })}
                  </span>
                  {list.pagedTotal > savedPageSize && (
                    <NextPrevious
                      isNumberBased
                      currentPage={page}
                      pageSize={savedPageSize}
                      paging={{ total: list.pagedTotal }}
                      pagingHandler={({ currentPage }) => setPage(currentPage)}
                    />
                  )}
                </Box>
              </>
            )}
          </div>
        </div>
      </div>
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
