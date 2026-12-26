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

import { useQueryClient } from '@tanstack/react-query';
import { Card, PageLayout, Tabs } from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { FC, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import DeleteModal from '../../../components/common/DeleteModal/DeleteModal';
import DocumentTitle from '../../../components/common/DocumentTitle/DocumentTitle';
import ArchiveView from '../../../components/ContextCenter/ArchiveView/ArchiveView.component';
import {
  ArchiveItem,
  ArchiveItemType,
} from '../../../components/ContextCenter/ArchiveView/ArchiveView.interface';
import ContextCenterHeader from '../../../components/ContextCenter/ContextCenterHeader/ContextCenterHeader.component';
import { useContextCenterPageLayout } from '../../../components/ContextCenter/ContextCenterLayout/useContextCenterPageLayout';
import ArchivedArticles from '../../../components/discovery/context-center/ArticlesList/ArchivedArticles';
import { useReadOnReturn } from '../../../components/discovery/context-center/useReadOnReturn';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { Include } from '../../../generated/type/include';
import { usePaging } from '../../../hooks/paging/usePaging';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useIsAiMode } from '../../../hooks/useAppMode';
import {
  deleteDriveFile,
  getContextFileById,
  listArchivedContextFiles,
  restoreDriveFile,
} from '../../../rest/assetAPI';
import contextCenterClassBase from '../../../utils/ContextCenterClassBase';
import { getFilterTabClassName } from '../../../utils/ContextCenterPureUtils';
import {
  CONTEXT_CENTER_ARCHIVE_COUNT_QUERY_KEY,
  CONTEXT_CENTER_DOCUMENTS_COUNT_QUERY_KEY,
  CONTEXT_CENTER_MENU_DOCUMENTS_QUERY_KEY,
  reconcileCountAfterAsyncDelete,
} from '../../../utils/ContextCenterQueryKeys';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';

type FilterKey = 'all' | 'mine' | 'article' | 'document';

const ContextCenterArchivePage: FC = () => {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const isAiMode = useIsAiMode();
  const pageLayoutClassNames = useContextCenterPageLayout();
  const { currentUser } = useApplicationStore();
  const { getResourcePermission } = usePermissionProvider();
  const { paging, pageSize, handlePagingChange } = usePaging();
  const [items, setItems] = useState<ArchiveItem[]>([]);
  const [isLoading, setIsLoading] = useState(true);
  const [isLoadingMore, setIsLoadingMore] = useState(false);
  const [activeFilter, setActiveFilter] = useState<FilterKey>('all');
  const [itemToDelete, setItemToDelete] = useState<ArchiveItem>();
  const [isDeleting, setIsDeleting] = useState(false);
  const [permissions, setPermissions] = useState<OperationPermission>(
    DEFAULT_ENTITY_PERMISSION
  );
  const [kind, setKind] = useState<ArchiveItemType>('article');
  const [hasEverHadItems, setHasEverHadItems] = useState(false);
  const fetchGenerationRef = useRef(0);
  const isLoadingMoreRef = useRef(false);

  const filterTabItems = useMemo(
    () => [
      { id: 'all', label: t('label.all') },
      { id: 'mine', label: t('label.created-by-me') },
    ],
    [t]
  );

  // Resource-level permission (usePermissionProvider().getResourcePermission(
  // KNOWLEDGE_PAGE), itself OperationPermission-shaped) run through
  // getDerivedPermissionFlags per the Batch 3 DatabaseSchemaTable.tsx / Batch 6
  // MetricListPage.tsx precedent. `Create`/`Delete` (hasPermission/canDelete
  // below) are untouched raw reads (not flagged by the rule). Pure rename: no
  // field-specific EditX key exists on this resource-level permission object, so
  // canEditAll matches the old raw `permissions?.EditAll` exactly.
  const canEditAll = useMemo(
    () => getDerivedPermissionFlags(permissions).canEditAll,
    [permissions]
  );

  const fetchPermission = useCallback(async () => {
    try {
      const response = await getResourcePermission(
        ResourceEntity.KNOWLEDGE_PAGE
      );
      setPermissions(response);
    } catch (err) {
      showErrorToast(err as AxiosError);
    }
  }, [getResourcePermission]);

  const fetchArchivedItems = useCallback(
    async (after?: string) => {
      if (!after) {
        fetchGenerationRef.current += 1;
        isLoadingMoreRef.current = false;
        setIsLoadingMore(false);
      }
      const generation = fetchGenerationRef.current;

      if (after) {
        setIsLoadingMore(true);
      } else {
        setIsLoading(true);
      }
      try {
        const updatedBy =
          activeFilter === 'mine' ? currentUser?.name : undefined;

        const response = await listArchivedContextFiles({
          after,
          limit: pageSize,
          updatedBy,
        });
        if (generation !== fetchGenerationRef.current) {
          return;
        }

        const documentItems: ArchiveItem[] = response.data.map((file) => ({
          id: file.id,
          name: getEntityName(file),
          type: 'document' as const,
          fileExtension: file.fileExtension,
          updatedBy: file.updatedBy,
          updatedAt: file.updatedAt,
        }));

        setItems((prev) =>
          after ? [...prev, ...documentItems] : documentItems
        );
        if (documentItems.length > 0) {
          setHasEverHadItems(true);
        }
        handlePagingChange(response.paging);
      } catch (err) {
        showErrorToast(err as AxiosError);
      } finally {
        if (generation === fetchGenerationRef.current) {
          if (after) {
            isLoadingMoreRef.current = false;
            setIsLoadingMore(false);
          } else {
            setIsLoading(false);
          }
        }
      }
    },
    [pageSize, activeFilter, currentUser?.name, handlePagingChange]
  );

  const handleScrollEnd = useCallback(() => {
    if (paging.after && !isLoading && !isLoadingMoreRef.current) {
      isLoadingMoreRef.current = true;
      fetchArchivedItems(paging.after);
    }
  }, [paging.after, isLoading, fetchArchivedItems]);

  useEffect(() => {
    fetchPermission();
  }, [fetchPermission]);

  useEffect(() => {
    fetchArchivedItems();
  }, [fetchArchivedItems]);

  useReadOnReturn(fetchArchivedItems);

  const handleFilterChange = useCallback((key: FilterKey) => {
    setActiveFilter(key);
  }, []);

  const handleRestore = useCallback(
    async (item: ArchiveItem) => {
      try {
        await restoreDriveFile(item.id);
        queryClient.invalidateQueries({
          queryKey: CONTEXT_CENTER_ARCHIVE_COUNT_QUERY_KEY,
        });
        queryClient.invalidateQueries({
          queryKey: CONTEXT_CENTER_DOCUMENTS_COUNT_QUERY_KEY,
        });
        queryClient.invalidateQueries({
          queryKey: CONTEXT_CENTER_MENU_DOCUMENTS_QUERY_KEY,
        });
        showSuccessToast(
          t('message.entity-restored-success', { entity: item.name })
        );
        await fetchArchivedItems();
      } catch (err) {
        showErrorToast(err as AxiosError);
      }
    },
    [t, fetchArchivedItems, queryClient]
  );

  const handleDeleteClick = useCallback((item: ArchiveItem) => {
    setItemToDelete(item);
  }, []);

  const handleCancelDelete = useCallback(() => {
    setItemToDelete(undefined);
  }, []);

  const handleConfirmDelete = useCallback(async () => {
    if (!itemToDelete) {
      return;
    }

    try {
      setIsDeleting(true);
      await deleteDriveFile(itemToDelete.id, true);
      showSuccessToast(
        t('server.entity-deleted-successfully', { entity: itemToDelete.name })
      );
      setItems((prev) => prev.filter((item) => item.id !== itemToDelete.id));
      handlePagingChange((prev) => ({
        ...prev,
        total: Math.max(0, prev.total - 1),
      }));
      const deletedId = itemToDelete.id;
      setItemToDelete(undefined);
      // A 202 finishes on a background thread, so the count is converged once
      // the row is actually gone, not invalidated on the response. Not awaited
      // — holding `isDeleting` through the poll would spin the modal button, so
      // `void` marks the float as deliberate.
      void reconcileCountAfterAsyncDelete(
        queryClient,
        CONTEXT_CENTER_ARCHIVE_COUNT_QUERY_KEY,
        () =>
          // `Include.All` because every archive row is already soft-deleted —
          // the endpoint's `non-deleted` default would 404 at once and make an
          // un-purged file look gone. Only a 404 counts as landed; a transient
          // error leaves it to the next attempt.
          getContextFileById(deletedId, Include.All).then(
            () => false,
            (err) => (err as AxiosError).response?.status === 404
          )
      );
    } catch (err) {
      showErrorToast(err as AxiosError);
    } finally {
      setIsDeleting(false);
    }
  }, [itemToDelete, t, handlePagingChange, queryClient]);

  const renderDocuments = () => (
    <>
      {(hasEverHadItems || items.length > 0) && (
        <div className="tw:pb-5">
          <Tabs
            className="tw:w-max"
            selectedKey={activeFilter}
            onSelectionChange={(key) => handleFilterChange(key as FilterKey)}>
            <Tabs.List
              className="tw:gap-2"
              items={filterTabItems}
              type="button-brand">
              {(tab) => (
                <Tabs.Item {...tab} className={getFilterTabClassName} />
              )}
            </Tabs.List>
          </Tabs>
        </div>
      )}
      <Card className="tw:flex tw:flex-col tw:flex-1 tw:min-h-0 tw:overflow-hidden">
        <ArchiveView
          canDelete={permissions?.Delete}
          canRestore={canEditAll}
          data={items}
          isLoading={isLoading}
          isLoadingMore={isLoadingMore}
          onDelete={handleDeleteClick}
          onRestore={handleRestore}
          onScrollEnd={handleScrollEnd}
        />
      </Card>
    </>
  );

  return (
    <div
      className={`tw:flex tw:flex-col tw:w-full tw:h-full tw:overflow-hidden ${contextCenterClassBase.getPageContainerClassName(
        isAiMode
      )}`}
      data-testid="context-center-archive-page">
      <DocumentTitle title={t('label.archive')} />
      <PageLayout
        className={pageLayoutClassNames.root}
        data-testid="context-center-page-layout">
        <PageLayout.Header className={pageLayoutClassNames.header}>
          <ContextCenterHeader
            breadcrumbs={[
              {
                label: t('label.archive'),
              },
            ]}
            hasPermission={permissions?.Create}
            subtitle={t(
              isAiMode
                ? 'message.archive-description'
                : 'label.view-archived-document-plural'
            )}
            title={t(isAiMode ? 'label.archive' : 'label.archive-plural')}
          />
        </PageLayout.Header>
        <PageLayout.Content
          className={classNames(
            'tw:flex tw:flex-col tw:min-h-0',
            pageLayoutClassNames.content
          )}>
          {isAiMode ? (
            <Tabs
              className="tw:mb-3 tw:w-max"
              data-testid="archive-kinds"
              selectedKey={kind}
              onSelectionChange={(key) => setKind(key as ArchiveItemType)}>
              <Tabs.List
                className="tw:gap-2"
                items={[
                  { id: 'article', label: t('label.article-plural') },
                  { id: 'document', label: t('label.document-plural') },
                ]}
                type="button-brand">
                {(tab) => (
                  <Tabs.Item {...tab} className={getFilterTabClassName} />
                )}
              </Tabs.List>
            </Tabs>
          ) : null}
          {isAiMode && kind === 'article' ? (
            <ArchivedArticles
              canDelete={Boolean(permissions?.Delete)}
              canRestore={canEditAll}
            />
          ) : (
            renderDocuments()
          )}
        </PageLayout.Content>
      </PageLayout>

      {itemToDelete && (
        <DeleteModal
          entityTitle={itemToDelete.name}
          isDeleting={isDeleting}
          message={t('message.are-you-sure-you-want-to-delete-this-entity', {
            entity: t('label.document-lowercase'),
          })}
          open={Boolean(itemToDelete)}
          onCancel={handleCancelDelete}
          onDelete={handleConfirmDelete}
        />
      )}
    </div>
  );
};

export default ContextCenterArchivePage;
