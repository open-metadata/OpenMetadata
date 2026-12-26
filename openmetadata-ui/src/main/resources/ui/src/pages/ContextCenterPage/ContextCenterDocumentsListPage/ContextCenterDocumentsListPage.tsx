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
  PageLayout,
  PaginationCardWithControls,
} from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import {
  FC,
  ReactNode,
  useCallback,
  useEffect,
  useMemo,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { Navigate, useNavigate, useSearchParams } from 'react-router-dom';
import DocumentTitle from '../../../components/common/DocumentTitle/DocumentTitle';
import SomethingWentWrongPlaceholder from '../../../components/common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import ArticlesListToolbar from '../../../components/ContextCenter/ArticlesListToolbar/ArticlesListToolbar';
import { useContextCenterPageLayout } from '../../../components/ContextCenter/ContextCenterLayout/useContextCenterPageLayout';
import DocumentsView from '../../../components/ContextCenter/DocumentsView/DocumentsView.component';
import UploadDocumentModal from '../../../components/ContextCenter/UploadDocumentModal/UploadDocumentModal.component';
import DocumentDeleteModals from '../../../components/discovery/context-center/DocumentsList/DocumentDeleteModals';
import DocumentQuickPreview from '../../../components/discovery/context-center/DocumentsList/DocumentQuickPreview';
import DocumentsListHeader from '../../../components/discovery/context-center/DocumentsList/DocumentsListHeader';
import { useDocumentActions } from '../../../components/discovery/context-center/DocumentsList/useDocumentActions';
import {
  useMoveTargets,
  useSelectedFolder,
} from '../../../components/discovery/context-center/DocumentsList/useDocumentFolders';
import {
  getFolderQueryFilter,
  useDocumentsList,
} from '../../../components/discovery/context-center/DocumentsList/useDocumentsList';
import { useDocumentsWaysOut } from '../../../components/discovery/context-center/DocumentsList/useDocumentsWaysOut';
import EmptyList from '../../../components/discovery/context-center/EmptyList/EmptyList';
import MissingFolder from '../../../components/discovery/context-center/EmptyList/MissingFolder';
import ExploreQuickFilters from '../../../components/Explore/ExploreQuickFilters';
import { KnowledgePageListErrorState } from '../../../components/KnowledgeCenter/KnowledgePageListComponent/KnowledgePageListStates';
import { useGlobalSearchStore } from '../../../components/platform/ai-shell/GlobalSearch/useGlobalSearchStore';
import { LIST_PAGE_SIZE_OPTIONS } from '../../../constants/constants';
import { DOCUMENTS_LIST_QUICK_FILTER_FIELDS } from '../../../constants/ContextCenter.constants';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { SearchIndex } from '../../../enums/search.enum';
import { ContextFile } from '../../../generated/entity/data/contextFile';
import { useDebouncedValue } from '../../../hooks/common/useDebouncedValue';
import { ExploreQuickFilterField } from '../../../interface/quickFilter.interface';
import contextCenterClassBase from '../../../utils/ContextCenterClassBase';
import { MENU_LIST_PARAMS } from '../../../utils/ContextCenterMenuUtils';
import { handleAssetDownload } from '../../../utils/ContextCenterPureUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';

const SEARCH_DEBOUNCE_MS = 300;

const getDefaultQuickFilters = (): ExploreQuickFilterField[] =>
  DOCUMENTS_LIST_QUICK_FILTER_FIELDS.map((field) => ({
    ...field,
    singleSelect: false,
  }));

const useDocumentPermissions = () => {
  const { permissions } = usePermissionProvider();
  const knowledge =
    permissions?.[ResourceEntity.KNOWLEDGE_PAGE] ?? DEFAULT_ENTITY_PERMISSION;

  const { canCreate, canDelete, canEditAll } =
    getDerivedPermissionFlags(knowledge);

  return { canCreate, canDelete, canEdit: canEditAll };
};

const DocumentsList: FC = () => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const pageLayoutClassNames = useContextCenterPageLayout();
  const { canCreate, canDelete, canEdit } = useDocumentPermissions();
  const folderId = searchParams.get(MENU_LIST_PARAMS.FOLDER) ?? undefined;
  const { folder, isMissing, retry } = useSelectedFolder(folderId);
  const moveTargets = useMoveTargets();
  const [searchText, setSearchText] = useState('');
  const debouncedSearchText = useDebouncedValue(
    searchText.trim(),
    SEARCH_DEBOUNCE_MS
  );
  const [quickFilters, setQuickFilters] = useState(getDefaultQuickFilters);
  const [selectedIds, setSelectedIds] = useState<Set<string>>(new Set());
  const [previewId, setPreviewId] = useState<string>();
  const [isUploadOpen, setIsUploadOpen] = useState(false);

  const list = useDocumentsList({
    folderId,
    quickFilters,
    searchText: debouncedSearchText,
  });
  const { documents, isLoading, page, pageSize, total } = list;
  const previewFile = documents.find(({ id }) => id === previewId);

  // A selection covers the rows in view, so another page or filter starts a new one.
  useEffect(
    () => setSelectedIds(new Set()),
    [debouncedSearchText, folderId, page, pageSize, quickFilters]
  );

  const clearSelection = useCallback(() => setSelectedIds(new Set()), []);
  const actions = useDocumentActions({
    folderId,
    selectedIds,
    onChanged: list.reload,
    onClearSelection: clearSelection,
  });

  const toggleSelected = useCallback(
    (id: string) =>
      setSelectedIds((current) => {
        const next = new Set(current);
        if (!next.delete(id)) {
          next.add(id);
        }

        return next;
      }),
    []
  );

  const folderQueryFilter = useMemo(
    () => getFolderQueryFilter(folderId),
    [folderId]
  );
  const title = folder ? getEntityName(folder) : t('label.document-plural');
  const openFile = (file?: ContextFile) =>
    file && navigate(contextCenterClassBase.getDocumentPagePath(file.id));
  const openUpload = () => setIsUploadOpen(true);
  const openSearch = useGlobalSearchStore((state) => state.openSearch);
  const { candidates, folderRequest } = useDocumentsWaysOut({
    folder: folder && title,
    folderId,
    quickFilters,
    searchText: debouncedSearchText,
    onLeaveFolder: () =>
      navigate(contextCenterClassBase.getDocumentsListPath()),
    onQuickFiltersChange: setQuickFilters,
    onSearchChange: setSearchText,
  });

  const renderNoneFound = () => (
    <EmptyList
      actions={{
        clearFilters: () => setQuickFilters(getDefaultQuickFilters()),
        clearSearch: () => setSearchText(''),
        create: canCreate ? openUpload : undefined,
        searchEverything: () => openSearch('all', debouncedSearchText),
      }}
      candidates={candidates}
      folder={folder && title}
      folderRequest={folderRequest}
      hasFilters={list.hasActiveFilters}
      kind="documents"
      searchText={debouncedSearchText}
    />
  );

  const renderDocuments = () => {
    if (list.hasFailed) {
      return (
        <div className="tw:relative tw:min-h-0 tw:flex-1">
          <KnowledgePageListErrorState
            onReload={() => void list.onPageChange(page)}
          />
        </div>
      );
    }

    return !isLoading && documents.length === 0 ? (
      renderNoneFound()
    ) : (
      <Box className="tw:min-h-0 tw:flex-1" gap={4}>
        <DocumentsView
          canDelete={canDelete}
          canEdit={canEdit}
          data={documents}
          folders={moveTargets.folders}
          hasMoreFolders={moveTargets.hasMoreFolders}
          isLoading={isLoading}
          isLoadingMoreFolders={moveTargets.isLoadingMoreFolders}
          selectedIds={selectedIds}
          totalFileCount={total}
          onBulkDelete={() => actions.setIsBulkDeleteOpen(true)}
          onBulkDownload={actions.bulkDownload}
          onBulkMove={actions.bulkMove}
          onClearSelection={clearSelection}
          onDeleteFile={actions.setFileToDelete}
          onDownload={handleAssetDownload}
          onFileMoved={actions.handleMoved}
          onFileRefreshed={() => list.reload()}
          onFileUpdated={() => list.reload()}
          onLoadMoreFolders={moveTargets.loadMoreFolders}
          onOpenPreview={({ id }) => setPreviewId(id)}
          onPreview={openFile}
          onSelectFile={toggleSelected}
          onUploadFile={canCreate ? openUpload : undefined}
        />
        {previewFile ? (
          <DocumentQuickPreview
            documents={documents}
            file={previewFile}
            onClose={() => setPreviewId(undefined)}
            onOpen={openFile}
            onShow={({ id }) => setPreviewId(id)}
          />
        ) : null}
      </Box>
    );
  };

  /** Stands in for the list when the folder it is filtered to cannot be shown. */
  const renderFolderProblem = () => {
    let problem: ReactNode;
    if (isMissing) {
      problem = (
        <MissingFolder
          listLabel={t('label.view-all-document-plural')}
          listPath={contextCenterClassBase.getDocumentsListPath()}
        />
      );
    } else if (retry) {
      problem = (
        <div className="tw:relative tw:min-h-80 tw:flex-1">
          <SomethingWentWrongPlaceholder onReload={retry} />
        </div>
      );
    }

    return problem;
  };
  const folderProblem = renderFolderProblem();

  return (
    <Box
      className="tw:h-full tw:w-full"
      data-testid="context-center-documents-page"
      direction="col">
      <DocumentTitle title={title} />
      <PageLayout
        className={pageLayoutClassNames.root}
        data-testid="context-center-page-layout">
        <PageLayout.Header className={pageLayoutClassNames.header}>
          <DocumentsListHeader
            canCreate={canCreate}
            canDelete={canDelete}
            folder={folder}
            searchText={searchText}
            onSearch={setSearchText}
            onUpload={openUpload}
          />
        </PageLayout.Header>
        <PageLayout.Content
          className={classNames(
            'tw:flex tw:flex-col tw:min-h-0',
            pageLayoutClassNames.content
          )}>
          {folderProblem}
          {!folderProblem && list.isEmpty && renderNoneFound()}
          {!folderProblem && !list.isEmpty && (
            <>
              <ArticlesListToolbar
                hasActiveFilters={list.hasActiveFilters}
                quickFilters={
                  <ExploreQuickFilters
                    bordered
                    showSelectedCounts
                    aggregations={{}}
                    defaultQueryFilter={folderQueryFilter}
                    fields={quickFilters}
                    index={SearchIndex.DRIVE_FILE}
                    showDeleted={false}
                    onFieldValueSelect={(field: ExploreQuickFilterField) =>
                      setQuickFilters((current) =>
                        current.map((existing) =>
                          existing.key === field.key ? field : existing
                        )
                      )
                    }
                  />
                }
                onClearFilters={() => setQuickFilters(getDefaultQuickFilters())}
              />
              {renderDocuments()}
              {total > 0 ? (
                <div className="tw:shrink-0 tw:pt-3">
                  <PaginationCardWithControls
                    minimal={!list.hasPageNumbers}
                    page={page}
                    pageSize={pageSize}
                    pageSizeOptions={LIST_PAGE_SIZE_OPTIONS}
                    total={Math.max(1, list.totalPages)}
                    onPageChange={(next) => void list.onPageChange(next)}
                    onPageSizeChange={list.onPageSizeChange}
                  />
                </div>
              ) : null}
            </>
          )}
        </PageLayout.Content>
      </PageLayout>
      <UploadDocumentModal
        folderFqn={folder?.fullyQualifiedName}
        isOpen={isUploadOpen}
        onClose={() => setIsUploadOpen(false)}
        onUploaded={() => actions.refresh()}
      />
      <DocumentDeleteModals
        actions={actions}
        selectedCount={selectedIds.size}
      />
    </Box>
  );
};

/** The Documents list in AI mode; its folders are in the menu, and each file has its own page. */
const ContextCenterDocumentsListPage: FC = () => {
  const [searchParams] = useSearchParams();
  // Links shared before files had their own page name the file in the list's URL.
  const documentId = searchParams.get('document');

  return documentId ? (
    <Navigate
      replace
      to={contextCenterClassBase.getDocumentPagePath(documentId)}
    />
  ) : (
    <DocumentsList />
  );
};

export default ContextCenterDocumentsListPage;
