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

import { Box, PageLayout } from '@openmetadata/ui-core-components';
import {
  Documents,
  Stars01,
  UploadCloud01,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { TFunction } from 'i18next';
import { uniqBy } from 'lodash';
import {
  FC,
  lazy,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { ReflexContainer, ReflexElement, ReflexSplitter } from 'react-reflex';
import { useSearchParams } from 'react-router-dom';
import withSuspenseFallback from '../../../components/AppRouter/withSuspenseFallback';
import DeleteModal from '../../../components/common/DeleteModal/DeleteModal';
import DocumentTitle from '../../../components/common/DocumentTitle/DocumentTitle';
import FeaturesPlaceholder from '../../../components/common/EmptyPlaceholder/FeaturesPlaceholder';
import '../../../components/common/ResizablePanels/resizable-panels.less';
import ArticlesListToolbar from '../../../components/ContextCenter/ArticlesListToolbar/ArticlesListToolbar';
import ContextCenterHeader from '../../../components/ContextCenter/ContextCenterHeader/ContextCenterHeader.component';
import { useContextCenterPageLayout } from '../../../components/ContextCenter/ContextCenterLayout/useContextCenterPageLayout';
import DocumentFolderView from '../../../components/ContextCenter/DocumentsView/DocumentFolderView.component';
import DocumentPreviewPanel from '../../../components/ContextCenter/DocumentsView/DocumentPreviewPanel.component';
import DocumentsView from '../../../components/ContextCenter/DocumentsView/DocumentsView.component';
import {
  DocumentFolderViewHandle,
  FolderOption,
} from '../../../components/ContextCenter/DocumentsView/DocumentsView.interface';
import UploadDocumentModal from '../../../components/ContextCenter/UploadDocumentModal/UploadDocumentModal.component';
import ExploreQuickFilters from '../../../components/Explore/ExploreQuickFilters';
import { DOCUMENT_QUICK_FILTER_FIELDS } from '../../../constants/ContextCenter.constants';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { SearchIndex } from '../../../enums/search.enum';
import { ContextFile } from '../../../generated/entity/data/contextFile';
import { Folder } from '../../../generated/entity/data/folder';
import { BulkOperationResult } from '../../../generated/type/bulkOperationResult';
import { usePaging } from '../../../hooks/paging/usePaging';
import { useIsAiMode } from '../../../hooks/useAppMode';
import { ExploreQuickFilterField } from '../../../interface/quickFilter.interface';
import { queryClient } from '../../../queryClient';
import {
  bulkDeleteDriveFiles,
  bulkMoveFilesToFolder,
  deleteDriveFile,
  DocumentFileFilter,
  downloadDriveFiles,
  getContextFileById,
  listContextFiles,
  listFolders,
} from '../../../rest/assetAPI';
import { searchQuery as fetchSearchResults } from '../../../rest/searchAPI';
import contextCenterClassBase from '../../../utils/ContextCenterClassBase';
import {
  downloadBlob,
  handleAssetDownload,
} from '../../../utils/ContextCenterPureUtils';
import {
  CONTEXT_CENTER_ARCHIVE_COUNT_QUERY_KEY,
  CONTEXT_CENTER_DOCUMENTS_COUNT_QUERY_KEY,
} from '../../../utils/ContextCenterQueryKeys';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getCombinedQueryFilterObject } from '../../../utils/ExplorePage/ExplorePageUtils';
import { getQuickFilterQuery } from '../../../utils/ExplorePureUtils';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';

const FilePreviewModal = withSuspenseFallback(
  lazy(
    () =>
      import(
        '../../../components/ContextCenter/DocumentsView/FilePreviewModal/FilePreviewModal'
      )
  )
);

const getSuccessfulIds = (result: BulkOperationResult): Set<string> =>
  new Set(
    (result.successRequest ?? [])
      .map((response) => response.request)
      .filter((request): request is string => typeof request === 'string')
  );

const computeShowDocumentsEmptyState = (
  isDocumentsLoading: boolean,
  isFoldersLoading: boolean,
  documentSearchQuery: string,
  hasActiveFilters: boolean,
  selectedFolderId: string | undefined,
  allDocuments: ContextFile[],
  folders: Folder[]
): boolean => {
  const isLoading = isDocumentsLoading || isFoldersLoading;
  const isNarrowed =
    Boolean(documentSearchQuery) ||
    hasActiveFilters ||
    Boolean(selectedFolderId);
  const isDocumentsViewIdle = !isLoading && !isNarrowed;
  const hasNoDocumentsOrFolders =
    allDocuments.length === 0 && folders.length === 0;

  return isDocumentsViewIdle && hasNoDocumentsOrFolders;
};

const getDefaultQuickFilters = (): ExploreQuickFilterField[] =>
  DOCUMENT_QUICK_FILTER_FIELDS.map((field) => ({
    ...field,
    singleSelect: false,
  }));

const getBulkDeleteLabels = (count: number, t: TFunction) => {
  const entityLabel = (
    count === 1 ? t('label.document') : t('label.document-plural')
  ).toLowerCase();

  return {
    entityTitle: `${count} ${entityLabel}`,
    message: t('message.soft-delete-message-for-n-entities', {
      count,
      entity: entityLabel,
    }),
  };
};

const getFolderUploadHandler = (
  hasCreatePermission: boolean,
  handleUploadToFolder: (folderId: string) => void
) => (hasCreatePermission ? handleUploadToFolder : undefined);

const getDocumentsViewUploadHandler = (
  hasCreatePermission: boolean,
  selectedFolderId: string | undefined,
  handleUploadToFolder: (folderId: string) => void
) =>
  hasCreatePermission
    ? () => selectedFolderId && handleUploadToFolder(selectedFolderId)
    : undefined;

interface ContextCenterDocumentsEmptyStateProps {
  hasCreatePermission: boolean;
  onUploadFile: () => void;
}

const ContextCenterDocumentsEmptyState: FC<
  ContextCenterDocumentsEmptyStateProps
> = ({ hasCreatePermission, onUploadFile }) => {
  const { t } = useTranslation();

  return (
    <div className="tw:relative tw:flex-1 tw:min-h-0 tw:overflow-hidden tw:rounded-xl">
      <FeaturesPlaceholder
        actions={
          hasCreatePermission
            ? [
                {
                  color: 'primary',
                  key: 'upload-file',
                  label: t('label.upload-file'),
                  onClick: onUploadFile,
                },
              ]
            : []
        }
        description={t('message.context-center-documents-empty-subtitle')}
        features={[
          {
            key: 'upload',
            icon: <UploadCloud01 className="tw:text-fg-brand-primary" />,
            title: t('label.upload-files'),
            description: t(
              'message.context-center-documents-empty-feature-upload'
            ),
          },
          {
            key: 'organize',
            icon: <Documents className="tw:text-fg-warning-primary" />,
            title: t('label.organize-with-folders'),
            description: t(
              'message.context-center-documents-empty-feature-organize'
            ),
          },
          {
            key: 'retrieve',
            icon: <Stars01 className="tw:text-fg-success-primary" />,
            title: t('label.ai-retrieves-the-rest'),
            description: t(
              'message.context-center-documents-empty-feature-retrieve'
            ),
          },
        ]}
        title={t('label.your-files-ready-for-ai-retrieval')}
      />
    </div>
  );
};

interface ContextCenterDocumentPreviewProps {
  previewFile?: ContextFile;
  isDetailLoaded: boolean;
  url: string;
  onClose: () => void;
  onFileRefreshed: (file: ContextFile) => void;
  onFileUpdated: (file: ContextFile) => void;
}

const ContextCenterDocumentPreview: FC<ContextCenterDocumentPreviewProps> = ({
  previewFile,
  isDetailLoaded,
  url,
  onClose,
  onFileRefreshed,
  onFileUpdated,
}) =>
  previewFile ? (
    <DocumentPreviewPanel
      file={previewFile}
      isDetailLoaded={isDetailLoaded}
      url={url}
      onClose={onClose}
      onFileRefreshed={onFileRefreshed}
      onFileUpdated={onFileUpdated}
    />
  ) : null;

interface ContextCenterDeleteFileModalProps {
  fileToDelete?: ContextFile;
  isDeleting: boolean;
  onCancel: () => void;
  onDelete: () => void;
}

const ContextCenterDeleteFileModal: FC<ContextCenterDeleteFileModalProps> = ({
  fileToDelete,
  isDeleting,
  onCancel,
  onDelete,
}) => {
  const { t } = useTranslation();

  return fileToDelete ? (
    <DeleteModal
      entityTitle={getEntityName(fileToDelete)}
      isDeleting={isDeleting}
      message={t('message.soft-delete-archive-message', {
        entity: t('label.document').toLowerCase(),
      })}
      open={Boolean(fileToDelete)}
      onCancel={onCancel}
      onDelete={onDelete}
    />
  ) : null;
};

const ContextCenterDocumentsPage: FC = () => {
  const { t } = useTranslation();
  const isAiMode = useIsAiMode();
  const pageLayoutClassNames = useContextCenterPageLayout();
  const { getResourcePermission } = usePermissionProvider();
  const [searchParams, setSearchParams] = useSearchParams();
  const { paging, pageSize, handlePagingChange } = usePaging();
  const [allDocuments, setAllDocuments] = useState<ContextFile[]>([]);
  const [isDocumentsLoading, setIsDocumentsLoading] = useState(true);
  const [isLoadingMore, setIsLoadingMore] = useState(false);
  const [documentSearchQuery, setDocumentSearchQuery] = useState('');
  const [debouncedSearchQuery, setDebouncedSearchQuery] = useState('');
  const [isDeletingFile, setIsDeletingFile] = useState(false);
  const [fileToDelete, setFileToDelete] = useState<ContextFile>();
  const [isBulkDeleting, setIsBulkDeleting] = useState(false);
  const [isBulkDeleteModalOpen, setIsBulkDeleteModalOpen] = useState(false);
  const [isUploadModalOpen, setIsUploadModalOpen] = useState(false);
  const [permissions, setPermissions] = useState<OperationPermission>(
    DEFAULT_ENTITY_PERMISSION
  );
  const [selectedFolderId, setSelectedFolderId] = useState<string>();
  const [folders, setFolders] = useState<Folder[]>([]);
  const [isFoldersLoading, setIsFoldersLoading] = useState(true);
  const [isLoadingMoreFolders, setIsLoadingMoreFolders] = useState(false);
  const [foldersAfter, setFoldersAfter] = useState<string>();
  const [totalFolderCount, setTotalFolderCount] = useState(0);
  const [totalFileCount, setTotalFileCount] = useState(0);
  const [globalFileCount, setGlobalFileCount] = useState(0);
  const [previewFile, setPreviewFile] = useState<ContextFile | undefined>();
  // The id whose preview holds a REST read. A list row from search carries the indexed copy, which
  // lacks relatedEntities and must not be edited from (saving would replace links it never saw).
  const [loadedPreviewId, setLoadedPreviewId] = useState<string>();
  const [filePreviewModalFile, setFilePreviewModalFile] =
    useState<ContextFile>();
  const [selectedIds, setSelectedIds] = useState<Set<string>>(new Set());
  const [selectedFilters, setSelectedFilters] = useState<
    ExploreQuickFilterField[]
  >(getDefaultQuickFilters);
  const fetchGenerationRef = useRef(0);
  const searchOffsetRef = useRef(0);
  // Loaded rows that may have left the search results since (deleted, moved out of the folder, or
  // edited so they no longer match): each moves the rows after it up one place.
  const rowsLeftResultsRef = useRef(0);
  const loadedIdsRef = useRef<Set<string>>(new Set());
  const folderFetchGenerationRef = useRef(0);
  const isLoadingMoreRef = useRef(false);
  const isLoadingMoreFoldersRef = useRef(false);
  const folderViewRef = useRef<DocumentFolderViewHandle>(null);

  useEffect(() => {
    loadedIdsRef.current = new Set(allDocuments.map((file) => file.id));
  }, [allDocuments]);

  const fetchGlobalFileCount = useCallback(async () => {
    try {
      const response = await listContextFiles({ limit: 0 });
      setGlobalFileCount(response.paging.total ?? 0);
    } catch (err) {
      showErrorToast(err as AxiosError);
    }
  }, []);

  const fetchFolders = useCallback(async () => {
    folderFetchGenerationRef.current += 1;
    const generation = folderFetchGenerationRef.current;
    try {
      const response = await listFolders();
      if (generation !== folderFetchGenerationRef.current) {
        return;
      }
      setFolders(response.data);
      setFoldersAfter(response.paging.after);
      setTotalFolderCount(response.paging.total ?? response.data.length);
      fetchGlobalFileCount();
    } catch (err) {
      showErrorToast(err as AxiosError);
    }
  }, [fetchGlobalFileCount]);

  const fetchMoreFolders = useCallback(async () => {
    if (!foldersAfter || isLoadingMoreFoldersRef.current) {
      return;
    }
    isLoadingMoreFoldersRef.current = true;
    setIsLoadingMoreFolders(true);
    const generation = folderFetchGenerationRef.current;
    try {
      const response = await listFolders({ after: foldersAfter });
      if (generation !== folderFetchGenerationRef.current) {
        return;
      }
      setFolders((prev) => [...prev, ...response.data]);
      setFoldersAfter(response.paging.after);
    } catch (err) {
      showErrorToast(err as AxiosError);
    } finally {
      isLoadingMoreFoldersRef.current = false;
      setIsLoadingMoreFolders(false);
    }
  }, [foldersAfter]);

  useEffect(() => {
    setIsFoldersLoading(true);
    fetchFolders().finally(() => setIsFoldersLoading(false));
  }, [fetchFolders]);

  const previewFileUrl = useMemo(() => {
    if (!previewFile) {
      return '';
    }
    const params = new URLSearchParams(searchParams.toString());
    params.set('document', previewFile.id);

    return `${window.location.origin}${
      window.location.pathname
    }?${params.toString()}`;
  }, [previewFile, searchParams]);

  // Resource-level permission (usePermissionProvider().getResourcePermission(
  // KNOWLEDGE_PAGE), itself OperationPermission-shaped) run through
  // getDerivedPermissionFlags per the Batch 3 DatabaseSchemaTable.tsx / Batch 6
  // MetricListPage.tsx precedent. `Create`/`Delete` are untouched raw reads (not
  // flagged by the rule — only EditAll/ViewAll/ViewBasic are). Pure rename: no
  // field-specific EditX key exists on this resource-level permission object, so
  // canEditAll matches the old raw `permissions.EditAll` exactly.
  const canEditAll = useMemo(
    () => getDerivedPermissionFlags(permissions).canEditAll,
    [permissions]
  );

  const { hasCreatePermission, hasDeletePermission, hasEditPermission } =
    useMemo(
      () => ({
        hasCreatePermission: permissions.Create,
        hasDeletePermission: permissions.Delete,
        hasEditPermission: canEditAll,
      }),
      [permissions.Create, permissions.Delete, canEditAll]
    );

  const selectedFolder = useMemo(
    () => folders.find((f) => f.id === selectedFolderId),
    [selectedFolderId, folders]
  );

  const selectedFolderFqn = selectedFolder?.fullyQualifiedName;

  const handleQuickFilterSelect = useCallback(
    (field: ExploreQuickFilterField) => {
      setSelectedFilters((prev) =>
        prev.map((prevField) =>
          prevField.key === field.key ? field : prevField
        )
      );
    },
    []
  );

  const handleClearFilters = useCallback(() => {
    setSelectedFilters(getDefaultQuickFilters());
  }, []);

  const hasActiveFilters = useMemo(
    () => selectedFilters.some((field) => (field.value?.length ?? 0) > 0),
    [selectedFilters]
  );

  // `must`, not `filter`: getCombinedQueryFilterObject merges only must/must_not/should, so the
  // facet options (defaultQueryFilter) would silently drop a `filter` clause.
  const folderQueryFilter = useMemo(
    () =>
      selectedFolderId
        ? {
            query: {
              bool: { must: [{ term: { 'folder.id': selectedFolderId } }] },
            },
          }
        : undefined,
    [selectedFolderId]
  );

  const documentsQueryFilter = useMemo(
    () =>
      getCombinedQueryFilterObject(
        getQuickFilterQuery(selectedFilters),
        folderQueryFilter
      ),
    [selectedFilters, folderQueryFilter]
  );

  const isSearchPath = Boolean(debouncedSearchQuery) || hasActiveFilters;

  // The folder tree follows the same filters and search, without the selected folder.
  const folderTreeFilter = useMemo<DocumentFileFilter | undefined>(
    () =>
      isSearchPath
        ? {
            queryFilter: getQuickFilterQuery(selectedFilters),
            searchText: debouncedSearchQuery,
          }
        : undefined,
    [isSearchPath, selectedFilters, debouncedSearchQuery]
  );

  const selectedFolderName =
    !documentSearchQuery && !hasActiveFilters && selectedFolder
      ? getEntityName(selectedFolder)
      : undefined;

  const folderOptions = useMemo<FolderOption[]>(
    () =>
      folders.map((f) => ({
        id: f.id,
        name: f.displayName ?? f.name,
      })),
    [folders]
  );

  useEffect(() => {
    const id = setTimeout(
      () => setDebouncedSearchQuery(documentSearchQuery),
      300
    );

    return () => clearTimeout(id);
  }, [documentSearchQuery]);

  useEffect(() => {
    setSelectedIds(new Set());
  }, [selectedFolderId, debouncedSearchQuery, selectedFilters]);

  // REST pages by `after` cursor, the search path by `searchOffset`; either one set means "load more".
  const fetchDocuments = useCallback(
    async (
      after?: string,
      searchOffset = 0,
      isLoadMore = Boolean(after) || searchOffset > 0
    ) => {
      if (!isLoadMore) {
        fetchGenerationRef.current += 1;
        searchOffsetRef.current = 0;
        rowsLeftResultsRef.current = 0;
        isLoadingMoreRef.current = false;
        setIsLoadingMore(false);
      }
      const generation = fetchGenerationRef.current;

      if (isLoadMore) {
        setIsLoadingMore(true);
      } else {
        setIsDocumentsLoading(true);
      }

      const isCurrentGeneration = () =>
        generation === fetchGenerationRef.current;

      const readSearchPage = async (offset: number) => {
        const results = await fetchSearchResults({
          query: debouncedSearchQuery,
          pageNumber: offset / pageSize + 1,
          pageSize,
          searchIndex: SearchIndex.DRIVE_FILE,
          sortField: 'updatedAt',
          sortOrder: 'desc',
          queryFilter: documentsQueryFilter,
        });

        return {
          hits: results.hits.hits.map(
            (hit) => hit._source as unknown as ContextFile
          ),
          total: results.hits.total?.value ?? results.hits.hits.length,
        };
      };

      const holdsOnlyShownRows = (hits: ContextFile[]) =>
        hits.length > 0 &&
        hits.every((file) => loadedIdsRef.current.has(file.id));

      const runSearchFetch = async () => {
        let offset = searchOffset;
        let page = await readSearchPage(offset);
        // A stepped-back page can hold only rows already shown, which adds nothing to scroll to: read on.
        while (
          isLoadMore &&
          isCurrentGeneration() &&
          holdsOnlyShownRows(page.hits) &&
          offset + pageSize < page.total
        ) {
          offset += pageSize;
          searchOffsetRef.current = offset;
          page = await readSearchPage(offset);
        }
        if (!isCurrentGeneration()) {
          return;
        }
        const { hits } = page;
        setAllDocuments((prev) =>
          isLoadMore ? uniqBy([...prev, ...hits], 'id') : hits
        );
        // The header count has to track the result set it sits above. Without
        // this it keeps whatever runPagedFetch last wrote, so a search that
        // matches one file still reads "77 files".
        setTotalFileCount(page.total);
      };

      const runPagedFetch = async () => {
        const response = await listContextFiles({
          after,
          limit: pageSize,
          folderId: selectedFolderId,
        });
        if (!isCurrentGeneration()) {
          return;
        }
        if (after) {
          setAllDocuments((prev) => [...prev, ...response.data]);
        } else {
          setAllDocuments(response.data);
        }
        handlePagingChange(response.paging);
        setTotalFileCount(response.paging.total);
        if (!after && !selectedFolderId) {
          setGlobalFileCount(response.paging.total);
        }
      };

      try {
        if (isSearchPath) {
          await runSearchFetch();
        } else {
          await runPagedFetch();
        }
      } catch (err) {
        showErrorToast(err as AxiosError);
        // Step back so the next scroll asks for the page that failed instead of skipping it.
        if (isSearchPath && isLoadMore && isCurrentGeneration()) {
          searchOffsetRef.current -= pageSize;
        }
      } finally {
        if (isCurrentGeneration()) {
          if (isLoadMore) {
            isLoadingMoreRef.current = false;
            setIsLoadingMore(false);
          } else {
            setIsDocumentsLoading(false);
          }
        }
      }
    },
    [
      debouncedSearchQuery,
      isSearchPath,
      documentsQueryFilter,
      pageSize,
      handlePagingChange,
      selectedFolderId,
    ]
  );

  const handleLoadMore = useCallback(() => {
    if (isDocumentsLoading || isLoadingMoreRef.current) {
      return;
    }
    // Start at the page holding the first row not loaded yet; uniqBy drops the rows read twice.
    const nextSearchOffset = Math.max(
      0,
      Math.floor(
        (searchOffsetRef.current + pageSize - rowsLeftResultsRef.current) /
          pageSize
      ) * pageSize
    );
    if (isSearchPath && nextSearchOffset < totalFileCount) {
      isLoadingMoreRef.current = true;
      searchOffsetRef.current = nextSearchOffset;
      rowsLeftResultsRef.current = 0;
      fetchDocuments(undefined, nextSearchOffset, true);
    } else if (!isSearchPath && paging.after) {
      isLoadingMoreRef.current = true;
      fetchDocuments(paging.after);
    }
  }, [
    paging.after,
    isDocumentsLoading,
    isSearchPath,
    pageSize,
    totalFileCount,
    fetchDocuments,
  ]);

  useEffect(() => {
    fetchDocuments();
  }, [fetchDocuments]);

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

  useEffect(() => {
    fetchPermission();
  }, [fetchPermission]);

  const previewFileId = previewFile?.id;
  // handlePreview is declared below; the read effect closes the preview through it on failure.
  const handlePreviewRef = useRef<(file: ContextFile | undefined) => void>();

  useEffect(() => {
    if (!previewFileId || previewFileId === loadedPreviewId) {
      return;
    }
    let isCancelled = false;
    getContextFileById(previewFileId)
      .then((file) => {
        if (!isCancelled) {
          setPreviewFile((prev) => (prev?.id === file.id ? file : prev));
          setLoadedPreviewId(previewFileId);
        }
      })
      .catch((err) => {
        // Close rather than leave a preview that can never become editable.
        if (!isCancelled) {
          showErrorToast(err as AxiosError);
          handlePreviewRef.current?.(undefined);
        }
      });

    return () => {
      isCancelled = true;
    };
  }, [previewFileId, loadedPreviewId]);

  // A link to another document (a memory's linked assets, Back) changes the URL without remounting.
  useEffect(() => {
    const documentId = searchParams.get('document');
    if (!documentId) {
      setPreviewFile(undefined);

      return;
    }
    if (isDocumentsLoading || documentId === previewFile?.id) {
      return;
    }
    const match = allDocuments.find((d) => d.id === documentId);
    if (match) {
      setLoadedPreviewId(undefined);
      setPreviewFile(match);

      return;
    }

    let isCancelled = false;
    getContextFileById(documentId)
      .then((file) => {
        if (!isCancelled) {
          setPreviewFile(file);
          setLoadedPreviewId(file.id);
        }
      })
      .catch(() => {
        if (isCancelled) {
          return;
        }
        showErrorToast(
          `${t('message.no-entity-available-with-name', {
            entity: t('label.document'),
          })} "${documentId}"`
        );
        setSearchParams((prev) => {
          prev.delete('document');

          return prev;
        });
      });

    return () => {
      isCancelled = true;
    };
  }, [
    allDocuments,
    isDocumentsLoading,
    previewFile?.id,
    searchParams,
    t,
    setSearchParams,
  ]);

  useEffect(() => {
    const folderId = searchParams.get('folder');
    if (!folderId || isFoldersLoading || selectedFolderId) {
      return;
    }
    setSelectedFolderId(folderId);
    setSearchParams((prev) => {
      prev.delete('folder');

      return prev;
    });
  }, [isFoldersLoading, selectedFolderId, searchParams, setSearchParams]);

  const handleDeleteFile = useCallback((file: ContextFile) => {
    setFileToDelete(file);
  }, []);

  const handleCancelDelete = useCallback(() => {
    setFileToDelete(undefined);
  }, []);

  const handleConfirmDelete = useCallback(async () => {
    if (!fileToDelete) {
      return;
    }

    try {
      setIsDeletingFile(true);
      await deleteDriveFile(fileToDelete.id, false);
      queryClient.invalidateQueries({
        queryKey: CONTEXT_CENTER_DOCUMENTS_COUNT_QUERY_KEY,
      });
      queryClient.invalidateQueries({
        queryKey: CONTEXT_CENTER_ARCHIVE_COUNT_QUERY_KEY,
      });
      setAllDocuments((prev) =>
        prev.filter((document) => document.id !== fileToDelete.id)
      );
      rowsLeftResultsRef.current += 1;
      setSelectedIds((prev) => {
        const next = new Set(prev);
        next.delete(fileToDelete.id);

        return next;
      });
      setTotalFileCount((prev) => prev - 1);
      setGlobalFileCount((prev) => prev - 1);
      fetchFolders();
      const affectedFolderId = fileToDelete.folder?.id;
      if (affectedFolderId) {
        folderViewRef.current?.refetchFolderFiles([affectedFolderId]);
      }
      showSuccessToast(
        t('server.entity-deleted-success', {
          entity: t('label.document'),
        })
      );
      setFileToDelete(undefined);
    } catch (err) {
      showErrorToast(err as AxiosError);
    } finally {
      setIsDeletingFile(false);
    }
  }, [fileToDelete, t, fetchFolders]);

  // A write returns stored fields only; a metadata write leaves what the list read computed as is.
  const handleFileUpdated = useCallback((file: ContextFile) => {
    rowsLeftResultsRef.current += 1;
    setAllDocuments((prev) =>
      prev.map((d) =>
        d.id === file.id
          ? {
              ...file,
              folder: d.folder,
              memoryCount: d.memoryCount,
              neverExtracted: d.neverExtracted,
            }
          : d
      )
    );
  }, []);

  const handlePreviewFileUpdated = useCallback(
    (file: ContextFile) => {
      handleFileUpdated(file);
      setPreviewFile((prev) =>
        prev?.id === file.id
          ? {
              ...file,
              folder: prev.folder,
              memoryCount: prev.memoryCount,
              neverExtracted: prev.neverExtracted,
            }
          : prev
      );
    },
    [handleFileUpdated]
  );

  // An Extract response, or a read after one is refused, carries every field the list reads.
  const handleFileRefreshed = useCallback((file: ContextFile) => {
    setAllDocuments((prev) => prev.map((d) => (d.id === file.id ? file : d)));
    setPreviewFile((prev) => (prev?.id === file.id ? file : prev));
  }, []);

  const handleFileMoved = useCallback(
    (file: ContextFile, targetFolderId: string | null) => {
      rowsLeftResultsRef.current += 1;
      if (targetFolderId === null) {
        setAllDocuments((prev) =>
          prev.map((d) => (d.id === file.id ? { ...d, folder: undefined } : d))
        );
      } else {
        const targetFolder = folders.find((f) => f.id === targetFolderId);
        setAllDocuments((prev) =>
          prev.map((d) =>
            d.id === file.id
              ? {
                  ...d,
                  folder: {
                    ...d.folder,
                    id: targetFolderId,
                    name: targetFolder?.name ?? targetFolderId,
                    displayName: targetFolder?.displayName,
                    type: d.folder?.type ?? 'folder',
                  },
                }
              : d
          )
        );
      }
      fetchFolders();
      const affectedFolderIds = [file.folder?.id, targetFolderId].filter(
        (id): id is string => Boolean(id)
      );
      if (affectedFolderIds.length > 0) {
        folderViewRef.current?.refetchFolderFiles(affectedFolderIds);
      }
    },
    [folders, fetchFolders]
  );

  // A list row can be a search hit even for the open document, so every pick is read again.
  const handlePreview = useCallback(
    (file: ContextFile | undefined) => {
      setLoadedPreviewId(undefined);
      setPreviewFile(file);
      setSearchParams((prev) => {
        if (file?.id) {
          prev.set('document', file.id);
        } else {
          prev.delete('document');
        }

        return prev;
      });
    },
    [setSearchParams]
  );
  handlePreviewRef.current = handlePreview;

  const handleSelectFile = useCallback((fileId: string) => {
    setSelectedIds((prev) => {
      const next = new Set(prev);
      if (next.has(fileId)) {
        next.delete(fileId);
      } else {
        next.add(fileId);
      }

      return next;
    });
  }, []);

  const handleBulkDelete = useCallback(() => {
    setIsBulkDeleteModalOpen(true);
  }, []);

  const handleConfirmBulkDelete = useCallback(async () => {
    setIsBulkDeleting(true);
    try {
      const result = await bulkDeleteDriveFiles(Array.from(selectedIds), false);
      const deletedIds = getSuccessfulIds(result);
      const failedCount = result.numberOfRowsFailed ?? 0;
      const deletedDocuments = allDocuments.filter((d) => deletedIds.has(d.id));

      if (deletedIds.size > 0) {
        queryClient.invalidateQueries({
          queryKey: CONTEXT_CENTER_DOCUMENTS_COUNT_QUERY_KEY,
        });
        queryClient.invalidateQueries({
          queryKey: CONTEXT_CENTER_ARCHIVE_COUNT_QUERY_KEY,
        });
      }
      setAllDocuments((prev) => prev.filter((d) => !deletedIds.has(d.id)));
      rowsLeftResultsRef.current += deletedIds.size;
      setTotalFileCount((prev) => prev - deletedIds.size);
      setGlobalFileCount((prev) => prev - deletedIds.size);
      if (deletedDocuments.length > 0) {
        fetchFolders();
        const affectedFolderIds = Array.from(
          new Set(
            deletedDocuments
              .map((d) => d.folder?.id)
              .filter((id): id is string => Boolean(id))
          )
        );
        if (affectedFolderIds.length > 0) {
          folderViewRef.current?.refetchFolderFiles(affectedFolderIds);
        }
      }
      setSelectedIds((prev) => {
        const next = new Set(prev);
        deletedIds.forEach((id) => next.delete(id));

        return next;
      });

      if (deletedIds.size > 0) {
        showSuccessToast(
          t('server.entity-deleted-success', {
            entity: t('label.document-plural'),
          })
        );
      }
      if (failedCount > 0) {
        showErrorToast(
          t('server.delete-entity-error', {
            entity: t('label.document-plural'),
          })
        );
      }
      if (failedCount === 0) {
        setIsBulkDeleteModalOpen(false);
      }
    } catch (err) {
      showErrorToast(err as AxiosError);
    }

    setIsBulkDeleting(false);
  }, [allDocuments, selectedIds, t, fetchFolders]);

  const handleBulkDownload = useCallback(async () => {
    try {
      const blob = await downloadDriveFiles(Array.from(selectedIds));
      downloadBlob(blob, 'context-center-documents.zip');
      setSelectedIds(new Set());
    } catch (err) {
      showErrorToast(err as AxiosError);
    }
  }, [selectedIds]);

  const handleBulkMove = useCallback(
    async (targetFolderId: string) => {
      try {
        const result = await bulkMoveFilesToFolder(
          Array.from(selectedIds),
          targetFolderId
        );
        const movedIds = getSuccessfulIds(result);
        const failedCount = result.numberOfRowsFailed ?? 0;
        const targetFolder = folders.find((f) => f.id === targetFolderId);
        const movedDocuments = allDocuments.filter((d) => movedIds.has(d.id));
        rowsLeftResultsRef.current += movedIds.size;

        setAllDocuments((prev) =>
          prev.map((d) => {
            if (!movedIds.has(d.id)) {
              return d;
            }

            return {
              ...d,
              folder: {
                ...d.folder,
                id: targetFolderId,
                name: targetFolder?.name ?? targetFolderId,
                displayName: targetFolder?.displayName,
                type: d.folder?.type ?? 'folder',
              },
            };
          })
        );
        if (movedDocuments.length > 0) {
          fetchFolders();
          const sourceFolderIds = movedDocuments
            .map((d) => d.folder?.id)
            .filter((id): id is string => Boolean(id));
          const affectedFolderIds = Array.from(
            new Set([targetFolderId, ...sourceFolderIds])
          );
          folderViewRef.current?.refetchFolderFiles(affectedFolderIds);
        }
        setSelectedIds((prev) => {
          const next = new Set(prev);
          movedIds.forEach((id) => next.delete(id));

          return next;
        });

        if (movedIds.size > 0) {
          showSuccessToast(
            t('message.entity-moved-successfully', {
              entity: t('label.document-plural'),
            })
          );
        }
        if (failedCount > 0) {
          showErrorToast(
            t('server.move-entity-error', {
              entity: t('label.document-plural'),
            })
          );
        }
      } catch (err) {
        showErrorToast(err as AxiosError);
      }
    },
    [folders, selectedIds, allDocuments, t, fetchFolders]
  );

  const handleCloseFilePreviewModal = useCallback(() => {
    setFilePreviewModalFile(undefined);
  }, []);

  const handleUploadToFolder = useCallback((folderId: string) => {
    setSelectedFolderId(folderId);
    setIsUploadModalOpen(true);
  }, []);

  const handleUploaded = useCallback(
    (newFiles: ContextFile[]) => {
      queryClient.invalidateQueries({
        queryKey: CONTEXT_CENTER_DOCUMENTS_COUNT_QUERY_KEY,
      });
      setAllDocuments((prev) => [...newFiles, ...prev]);
      setTotalFileCount((prev) => prev + newFiles.length);
      setGlobalFileCount((prev) => prev + newFiles.length);
      fetchFolders();
      const affectedFolderIds = Array.from(
        new Set(
          newFiles
            .map((f) => f.folder?.id)
            .filter((id): id is string => Boolean(id))
        )
      );
      if (affectedFolderIds.length > 0) {
        folderViewRef.current?.refetchFolderFiles(affectedFolderIds);
      }
    },
    [fetchFolders]
  );

  const showDocumentsEmptyState = computeShowDocumentsEmptyState(
    isDocumentsLoading,
    isFoldersLoading,
    documentSearchQuery,
    hasActiveFilters,
    selectedFolderId,
    allDocuments,
    folders
  );

  const bulkDeleteLabels = getBulkDeleteLabels(selectedIds.size, t);

  return (
    <Box
      className={`tw:w-full tw:h-full ${contextCenterClassBase.getPageContainerClassName(
        isAiMode
      )}`}
      data-testid="context-center-documents-page"
      direction="col">
      <DocumentTitle title={t('label.document-plural')} />
      <PageLayout
        className={pageLayoutClassNames.root}
        data-testid="context-center-page-layout">
        <PageLayout.Header className={pageLayoutClassNames.header}>
          <ContextCenterHeader
            breadcrumbs={[
              {
                label: t('label.document-plural'),
              },
            ]}
            hasPermission={hasCreatePermission}
            searchPlaceholder={t('label.search-entity', {
              entity: t('label.document-plural'),
            })}
            searchQuery={documentSearchQuery}
            subtitle={t('message.context-center-documents-subtitle')}
            title={t('label.document-plural')}
            onSearch={setDocumentSearchQuery}
            onUploadFile={() => setIsUploadModalOpen(true)}
          />
        </PageLayout.Header>
        <PageLayout.Content
          className={classNames(
            'tw:flex tw:flex-col tw:min-h-0',
            pageLayoutClassNames.content
          )}>
          {showDocumentsEmptyState ? (
            <ContextCenterDocumentsEmptyState
              hasCreatePermission={hasCreatePermission}
              onUploadFile={() => setIsUploadModalOpen(true)}
            />
          ) : (
            <ReflexContainer
              className="tw:flex-1 tw:overflow-hidden"
              orientation="vertical">
              <ReflexElement className="tw:min-w-70" flex={0.25} minSize={280}>
                <DocumentFolderView
                  canCreate={hasCreatePermission}
                  canDelete={hasDeletePermission}
                  fileFilter={folderTreeFilter}
                  folders={folders}
                  hasMoreFolders={Boolean(foldersAfter)}
                  isLoading={isFoldersLoading}
                  isLoadingMoreFolders={isLoadingMoreFolders}
                  ref={folderViewRef}
                  selectedFolderId={selectedFolderId}
                  totalFileCount={globalFileCount}
                  totalFolderCount={totalFolderCount}
                  onFoldersChanged={fetchFolders}
                  onLoadMoreFolders={fetchMoreFolders}
                  onSelectFolder={setSelectedFolderId}
                  onUploadToFolder={getFolderUploadHandler(
                    hasCreatePermission,
                    handleUploadToFolder
                  )}
                />
              </ReflexElement>

              <ReflexSplitter
                className="splitter left-panel-splitter"
                style={{ zIndex: 0 }}>
                <div className="panel-grabber-vertical">
                  <div className="handle-icon handle-icon-vertical" />
                </div>
              </ReflexSplitter>

              <ReflexElement flex={0.75} minSize={400}>
                {/* Filters span the list and the preview, so they stay put while a document is open. */}
                <Box className="tw:h-full tw:overflow-hidden" direction="col">
                  <ArticlesListToolbar
                    hasActiveFilters={hasActiveFilters}
                    quickFilters={
                      <ExploreQuickFilters
                        bordered
                        showSelectedCounts
                        aggregations={{}}
                        defaultQueryFilter={folderQueryFilter}
                        fields={selectedFilters}
                        index={SearchIndex.DRIVE_FILE}
                        showDeleted={false}
                        onFieldValueSelect={handleQuickFilterSelect}
                      />
                    }
                    onClearFilters={handleClearFilters}
                  />
                  <Box className="tw:flex-1 tw:min-h-0 tw:overflow-hidden">
                    <DocumentsView
                      canDelete={hasDeletePermission}
                      canEdit={hasEditPermission}
                      data={allDocuments}
                      folders={folderOptions}
                      hasMoreFolders={Boolean(foldersAfter)}
                      isLoading={isDocumentsLoading}
                      isLoadingMore={isLoadingMore}
                      isLoadingMoreFolders={isLoadingMoreFolders}
                      previewFileId={previewFile?.id}
                      selectedFolderName={selectedFolderName}
                      selectedIds={selectedIds}
                      totalFileCount={totalFileCount}
                      onBulkDelete={handleBulkDelete}
                      onBulkDownload={handleBulkDownload}
                      onBulkMove={handleBulkMove}
                      onClearSelection={() => setSelectedIds(new Set())}
                      onDeleteFile={handleDeleteFile}
                      onDownload={handleAssetDownload}
                      onFileMoved={handleFileMoved}
                      onFileRefreshed={handleFileRefreshed}
                      onFileUpdated={handleFileUpdated}
                      onLoadMoreFolders={fetchMoreFolders}
                      onOpenPreview={setFilePreviewModalFile}
                      onPreview={handlePreview}
                      onScrollEnd={handleLoadMore}
                      onSelectFile={handleSelectFile}
                      onUploadFile={getDocumentsViewUploadHandler(
                        hasCreatePermission,
                        selectedFolderId,
                        handleUploadToFolder
                      )}
                    />
                    <ContextCenterDocumentPreview
                      isDetailLoaded={loadedPreviewId === previewFile?.id}
                      previewFile={previewFile}
                      url={previewFileUrl}
                      onClose={() => handlePreview(undefined)}
                      onFileRefreshed={handleFileRefreshed}
                      onFileUpdated={handlePreviewFileUpdated}
                    />
                  </Box>
                </Box>
              </ReflexElement>
            </ReflexContainer>
          )}
        </PageLayout.Content>
      </PageLayout>

      <FilePreviewModal
        file={filePreviewModalFile}
        isOpen={Boolean(filePreviewModalFile)}
        onClose={handleCloseFilePreviewModal}
      />

      <UploadDocumentModal
        folderFqn={selectedFolderFqn}
        isOpen={isUploadModalOpen}
        onClose={() => setIsUploadModalOpen(false)}
        onUploaded={handleUploaded}
      />

      <ContextCenterDeleteFileModal
        fileToDelete={fileToDelete}
        isDeleting={isDeletingFile}
        onCancel={handleCancelDelete}
        onDelete={handleConfirmDelete}
      />

      <DeleteModal
        entityTitle={bulkDeleteLabels.entityTitle}
        isDeleting={isBulkDeleting}
        message={bulkDeleteLabels.message}
        open={isBulkDeleteModalOpen}
        onCancel={() => setIsBulkDeleteModalOpen(false)}
        onDelete={handleConfirmBulkDelete}
      />
    </Box>
  );
};

export default ContextCenterDocumentsPage;
