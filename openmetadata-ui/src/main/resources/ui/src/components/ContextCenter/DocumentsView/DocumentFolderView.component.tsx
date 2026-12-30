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
  Button,
  ButtonUtility,
  Card,
  Dot,
  FileIcon,
  Skeleton,
  Tree,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Documents,
  Plus,
  Trash01,
  UploadCloud01,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import {
  ForwardedRef,
  forwardRef,
  MouseEvent,
  UIEvent,
  useCallback,
  useImperativeHandle,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import DeleteModal from '../../../components/common/DeleteModal/DeleteModal';
import {
  FOLDER_FILES_PAGE_SIZE,
  PANEL_ICON_BOX_CLASS,
} from '../../../constants/ContextCenter.constants';
import type { ContextFile } from '../../../generated/entity/data/contextFile';
import { Folder } from '../../../generated/entity/data/folder';
import { useFolderTreeFilter } from '../../../hooks/discovery/context-center/useFolderTreeFilter';
import { queryClient } from '../../../queryClient';
import { deleteFolder, listFolderFiles } from '../../../rest/assetAPI';
import { CONTEXT_CENTER_DOCUMENTS_COUNT_QUERY_KEY } from '../../../utils/ContextCenterQueryKeys';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import CreateFolderModal from '../CreateFolderModal/CreateFolderModal.component';
import {
  DocumentFolderViewHandle,
  DocumentFolderViewProps,
  FolderFilesState,
} from './DocumentsView.interface';

const FOLDERS_SCROLL_THRESHOLD = 100;
const FOLDER_LABEL_KEY = 'label.folder';

const deriveFolderFilesState = ({
  folderState,
  isExpanded,
  isFolderLoading,
}: {
  folderState?: FolderFilesState;
  isExpanded: boolean;
  isFolderLoading: boolean;
}) => {
  const allFetchedFiles = isExpanded ? folderState?.files ?? [] : [];
  const hasMore = Boolean(folderState?.after);
  const isFolderFilesExpanded = Boolean(folderState?.isExpanded);
  const visibleFiles = isFolderFilesExpanded
    ? allFetchedFiles
    : allFetchedFiles.slice(0, FOLDER_FILES_PAGE_SIZE);
  const showToggle = hasMore || allFetchedFiles.length > FOLDER_FILES_PAGE_SIZE;
  const isFolderEmpty =
    isExpanded && !hasMore && !isFolderLoading && allFetchedFiles.length === 0;

  return {
    hasMore,
    isFolderFilesExpanded,
    isFolderEmpty,
    showToggle,
    visibleFiles,
  };
};

const FolderRowContent = ({
  folder,
  canDelete,
  onSelectFolderItem,
  onRequestDelete,
}: {
  folder: Folder;
  canDelete: boolean;
  onSelectFolderItem: (folderId: string) => void;
  onRequestDelete: (folder: Folder) => void;
}) => {
  const { t } = useTranslation();

  return (
    <Tree.ItemContent hasChildItems={(folder.childrenCount ?? 0) > 0}>
      <div className="tw:group/folder-row tw:flex tw:flex-1 tw:items-center tw:gap-2 tw:min-w-0">
        <Button
          ellipsis
          className="tw:flex-1 tw:min-w-0 tw:text-left tw:p-0 tw:text-primary tw:justify-start tw:font-normal!"
          color="tertiary"
          iconLeading={Documents}
          size="sm"
          onClick={(e: MouseEvent) => {
            e.stopPropagation();
            onSelectFolderItem(folder.id);
          }}>
          {getEntityName(folder)}
        </Button>

        <div className="tw:relative tw:shrink-0 tw:h-5 tw:w-8 tw:flex tw:items-center tw:justify-end">
          <div
            className={
              canDelete
                ? 'tw:absolute tw:right-0 tw:group-hover/folder-row:opacity-0'
                : 'tw:absolute tw:right-0'
            }
            data-testid={`folder-file-count-badge-${folder.id}`}>
            <Badge size="sm" type="color">
              {folder.childrenCount ?? 0}
            </Badge>
          </div>

          {canDelete && (
            <ButtonUtility
              className="tw:opacity-0 tw:absolute tw:right-0 tw:group-hover/folder-row:opacity-100"
              data-testid={`delete-folder-btn-${folder.id}`}
              icon={Trash01}
              size="lg"
              tooltip={t('label.delete')}
              onClick={(e: MouseEvent) => {
                e.stopPropagation();
                onRequestDelete(folder);
              }}
            />
          )}
        </div>
      </div>
    </Tree.ItemContent>
  );
};

const FolderLoadingRow = ({ folderId }: { folderId: string }) => {
  const { t } = useTranslation();

  return (
    <Tree.Item id={`${folderId}-loading`} textValue={t('label.loading')}>
      <Tree.ItemContent
        className="tw:ml-7! tw:cursor-default tw:hover:bg-transparent"
        showExpandIcon={false}>
        <div className="tw:flex tw:flex-col tw:gap-2 tw:flex-1 tw:py-1">
          {/* Static-length skeleton placeholder, never reordered */}
          {Array.from({ length: 2 }, (_, i) => `folder-item-skeleton-${i}`).map(
            (skeletonKey) => (
              <Skeleton
                height="20px"
                key={skeletonKey}
                variant="rounded"
                width="100%"
              />
            )
          )}
        </div>
      </Tree.ItemContent>
    </Tree.Item>
  );
};

const FolderEmptyRow = ({
  folder,
  onUploadToFolder,
}: {
  folder: Folder;
  onUploadToFolder?: (folderId: string) => void;
}) => {
  const { t } = useTranslation();

  return (
    <Tree.Item
      id={`${folder.id}-empty`}
      textValue={t('label.folder-name-is-empty', {
        folderName: getEntityName(folder),
      })}>
      <Tree.ItemContent
        className="tw:ml-7! tw:cursor-default tw:hover:bg-transparent"
        showExpandIcon={false}>
        <div className="tw:flex tw:flex-1 tw:items-center tw:gap-3 tw:py-2">
          <div
            className={classNames(PANEL_ICON_BOX_CLASS, 'tw:p-2 tw:shrink-0')}>
            <UploadCloud01 className="tw:text-fg-quaternary" size={14} />
          </div>
          <div className="tw:min-w-0 tw:flex-1">
            <Typography ellipsis size="text-sm" weight="medium">
              {t('label.folder-name-is-empty', {
                folderName: getEntityName(folder),
              })}
            </Typography>
            <Typography className="tw:text-quaternary" size="text-xs">
              {t('message.context-center-folder-empty-subtitle')}
            </Typography>
          </div>
          {onUploadToFolder && (
            <Button
              className="tw:shrink-0"
              color="secondary"
              data-testid={`folder-upload-btn-${folder.id}`}
              size="sm"
              onClick={(e: MouseEvent) => {
                e.stopPropagation();
                onUploadToFolder(folder.id);
              }}>
              {t('label.upload-file')}
            </Button>
          )}
        </div>
      </Tree.ItemContent>
    </Tree.Item>
  );
};

const FolderFileRow = ({ file }: { file: ContextFile }) => (
  <Tree.Item id={file.id} textValue={getEntityName(file)}>
    <Tree.ItemContent className="tw:ml-7!" showExpandIcon={false}>
      <FileIcon
        className="tw:size-5 tw:shrink-0"
        theme="light"
        type={file.fileExtension ?? ''}
        variant="default"
      />
      <Typography
        ellipsis
        className="tw:text-secondary"
        size="text-sm"
        weight="medium">
        {getEntityName(file)}
      </Typography>
    </Tree.ItemContent>
  </Tree.Item>
);

const FolderToggleRow = ({
  folderId,
  isLoadingMore,
  toggleLabel,
  onToggle,
}: {
  folderId: string;
  isLoadingMore?: boolean;
  toggleLabel: string;
  onToggle: (folderId: string) => void;
}) => (
  <Tree.Item id={`${folderId}-view-more`} textValue={toggleLabel}>
    <Tree.ItemContent
      className="tw:cursor-default tw:hover:bg-transparent"
      showExpandIcon={false}>
      <Button
        className="tw:font-normal tw:ml-3"
        color="link-color"
        data-testid={`folder-files-toggle-${folderId}`}
        isDisabled={isLoadingMore}
        type="button"
        onClick={(e: MouseEvent) => {
          e.stopPropagation();
          onToggle(folderId);
        }}>
        {toggleLabel}
      </Button>
    </Tree.ItemContent>
  </Tree.Item>
);

const FolderTreeItem = ({
  folder,
  folderState,
  isSelected,
  isExpanded,
  isFolderLoading,
  canDelete,
  onSelectFolderItem,
  onRequestDelete,
  onUploadToFolder,
  onFolderFilesToggle,
}: {
  folder: Folder;
  folderState?: FolderFilesState;
  isSelected: boolean;
  isExpanded: boolean;
  isFolderLoading: boolean;
  canDelete: boolean;
  onSelectFolderItem: (folderId: string) => void;
  onRequestDelete: (folder: Folder) => void;
  onUploadToFolder?: (folderId: string) => void;
  onFolderFilesToggle: (folderId: string) => void;
}) => {
  const { t } = useTranslation();
  const {
    hasMore,
    isFolderFilesExpanded,
    isFolderEmpty,
    showToggle,
    visibleFiles,
  } = deriveFolderFilesState({ folderState, isExpanded, isFolderLoading });
  const toggleLabel =
    isFolderFilesExpanded && !hasMore
      ? t('label.show-less-lowercase')
      : t('label.show-more-lowercase');

  return (
    <Tree.Item
      className={isSelected ? 'tw:bg-brand-primary tw:rounded-lg' : ''}
      id={folder.id}
      textValue={folder.displayName ?? folder.name}>
      <FolderRowContent
        canDelete={canDelete}
        folder={folder}
        onRequestDelete={onRequestDelete}
        onSelectFolderItem={onSelectFolderItem}
      />

      {isFolderLoading && <FolderLoadingRow folderId={folder.id} />}

      {isFolderEmpty && (
        <FolderEmptyRow folder={folder} onUploadToFolder={onUploadToFolder} />
      )}

      {visibleFiles.map((file) => (
        <FolderFileRow file={file} key={file.id} />
      ))}

      {showToggle && (
        <FolderToggleRow
          folderId={folder.id}
          isLoadingMore={folderState?.isLoadingMore}
          toggleLabel={toggleLabel}
          onToggle={onFolderFilesToggle}
        />
      )}
    </Tree.Item>
  );
};

const DocumentFolderView = (
  {
    folders,
    isLoading,
    totalFileCount = 0,
    totalFolderCount,
    selectedFolderId,
    canCreate = false,
    canDelete = false,
    hasMoreFolders = false,
    isLoadingMoreFolders = false,
    onSelectFolder,
    onFoldersChanged,
    onUploadToFolder,
    onLoadMoreFolders,
    fileFilter,
  }: DocumentFolderViewProps,
  ref: ForwardedRef<DocumentFolderViewHandle>
) => {
  const { t } = useTranslation();
  const [isCreateModalOpen, setIsCreateModalOpen] = useState(false);
  const [folderToDelete, setFolderToDelete] = useState<Folder>();
  const [isDeletingFolder, setIsDeletingFolder] = useState(false);
  const [expandedKeys, setExpandedKeys] = useState<Set<string>>(new Set());
  const [folderFilesState, setFolderFilesState] = useState<
    Map<string, FolderFilesState>
  >(new Map());
  const [fetchingFolderIds, setFetchingFolderIds] = useState<Set<string>>(
    new Set()
  );
  const {
    fileFilterRef,
    filterGenerationRef,
    visibleFolders,
    folderCount,
    fileCount,
    isCountsLoading,
    refreshMatchCounts,
  } = useFolderTreeFilter({
    fileFilter,
    folders,
    selectedFolderId,
    expandedKeys,
    hasMoreFolders,
    isLoadingMoreFolders,
    onLoadMoreFolders,
    totalFolderCount,
    totalFileCount,
    setFolderFilesState,
  });

  const handleFoldersScroll = (e: UIEvent<HTMLDivElement>) => {
    const { scrollHeight, scrollTop, clientHeight } = e.currentTarget;
    if (
      hasMoreFolders &&
      !isLoadingMoreFolders &&
      scrollHeight - scrollTop - clientHeight < FOLDERS_SCROLL_THRESHOLD
    ) {
      onLoadMoreFolders?.();
    }
  };

  const fetchFolderFilesIfNeeded = useCallback(
    async (folderId: string) => {
      if (folderFilesState.has(folderId)) {
        return;
      }
      setFetchingFolderIds((prev) => new Set(prev).add(folderId));
      const generation = filterGenerationRef.current;
      try {
        const response = await listFolderFiles(
          folderId,
          FOLDER_FILES_PAGE_SIZE,
          fileFilterRef.current
        );
        if (generation !== filterGenerationRef.current) {
          return;
        }
        setFolderFilesState((prev) =>
          new Map(prev).set(folderId, {
            files: response.data,
            after: response.after,
            isExpanded: false,
            isLoadingMore: false,
          })
        );
      } catch (err) {
        showErrorToast(err as AxiosError);
      } finally {
        setFetchingFolderIds((prev) => {
          const next = new Set(prev);
          next.delete(folderId);

          return next;
        });
      }
    },
    [folderFilesState, fileFilterRef, filterGenerationRef]
  );

  const handleViewMore = useCallback(
    async (folderId: string) => {
      const current = folderFilesState.get(folderId);
      if (!current?.after) {
        return;
      }

      setFolderFilesState((prev) =>
        new Map(prev).set(folderId, { ...current, isLoadingMore: true })
      );
      const generation = filterGenerationRef.current;
      try {
        const response = await listFolderFiles(
          folderId,
          FOLDER_FILES_PAGE_SIZE,
          fileFilterRef.current,
          current.after
        );
        if (generation !== filterGenerationRef.current) {
          return;
        }
        setFolderFilesState((prev) => {
          const existing = prev.get(folderId) ?? current;

          return new Map(prev).set(folderId, {
            files: [...existing.files, ...response.data],
            after: response.after,
            isExpanded: true,
            isLoadingMore: false,
          });
        });
      } catch (err) {
        showErrorToast(err as AxiosError);
        setFolderFilesState((prev) => {
          const existing = prev.get(folderId);
          if (!existing) {
            return prev;
          }

          return new Map(prev).set(folderId, {
            ...existing,
            isLoadingMore: false,
          });
        });
      }
    },
    [folderFilesState, fileFilterRef, filterGenerationRef]
  );

  const handleShowLess = useCallback((folderId: string) => {
    setFolderFilesState((prev) => {
      const existing = prev.get(folderId);
      if (!existing) {
        return prev;
      }

      return new Map(prev).set(folderId, { ...existing, isExpanded: false });
    });
  }, []);

  const handleFolderFilesToggle = (folderId: string) => {
    const state = folderFilesState.get(folderId);
    if (state?.after) {
      handleViewMore(folderId);
    } else if (state?.isExpanded) {
      handleShowLess(folderId);
    } else {
      setFolderFilesState((prev) => {
        const existing = prev.get(folderId);
        if (!existing) {
          return prev;
        }

        return new Map(prev).set(folderId, { ...existing, isExpanded: true });
      });
    }
  };

  const refetchFolderFiles = useCallback(
    async (folderIds: string[]) => {
      const collapsed = folderIds.filter((id) => !expandedKeys.has(id));
      if (collapsed.length > 0) {
        setFolderFilesState((prev) => {
          const next = new Map(prev);
          collapsed.forEach((id) => next.delete(id));

          return next;
        });
      }

      // A move, upload or delete changes how many files match in each folder.
      refreshMatchCounts();

      const targets = folderIds.filter((id) => expandedKeys.has(id));
      if (targets.length === 0) {
        return;
      }

      // A refetch read under an earlier filter must not land in the tree of the current one.
      const generation = filterGenerationRef.current;
      const refreshedEntries = await Promise.all(
        targets.map(async (folderId) => {
          try {
            // eslint-disable-next-line openmetadata-imports/no-api-calls-in-iteration -- one read per expanded folder
            const response = await listFolderFiles(
              folderId,
              FOLDER_FILES_PAGE_SIZE,
              fileFilterRef.current
            );

            return [folderId, response] as const;
          } catch (err) {
            showErrorToast(err as AxiosError);

            return null;
          }
        })
      );

      if (generation !== filterGenerationRef.current) {
        return;
      }

      setFolderFilesState((prev) => {
        const next = new Map(prev);
        refreshedEntries.forEach((entry) => {
          if (!entry) {
            return;
          }
          const [folderId, response] = entry;
          const existing = next.get(folderId);
          next.set(folderId, {
            files: response.data,
            after: response.after,
            isExpanded: existing?.isExpanded ?? false,
            isLoadingMore: false,
          });
        });

        return next;
      });
    },
    [expandedKeys, refreshMatchCounts, fileFilterRef, filterGenerationRef]
  );

  const isTreeLoading = isLoading || isCountsLoading;

  useImperativeHandle(ref, () => ({ refetchFolderFiles }), [
    refetchFolderFiles,
  ]);

  const handleFolderCreated = () => {
    onFoldersChanged();
  };

  const handleDeleteConfirm = async () => {
    if (!folderToDelete) {
      return;
    }

    try {
      setIsDeletingFolder(true);
      await deleteFolder(folderToDelete.id);
      queryClient.invalidateQueries({
        queryKey: CONTEXT_CENTER_DOCUMENTS_COUNT_QUERY_KEY,
      });
      onFoldersChanged();
      if (selectedFolderId === folderToDelete.id) {
        onSelectFolder(undefined);
      }
      showSuccessToast(
        t('server.entity-deleted-successfully', { entity: t(FOLDER_LABEL_KEY) })
      );
      setFolderToDelete(undefined);
    } catch (err) {
      showErrorToast(err as AxiosError);
    } finally {
      setFolderToDelete(undefined);
      setIsDeletingFolder(false);
    }
  };

  const handleFolderItemSelect = (folderId: string) => {
    const next = selectedFolderId === folderId ? undefined : folderId;
    onSelectFolder(next);
  };

  const handleExpandedChange = (keys: Set<string | number>) => {
    const next = new Set(Array.from(keys).map(String));
    const added = Array.from(next).find((k) => !expandedKeys.has(k));
    setExpandedKeys(next);
    if (added) {
      fetchFolderFilesIfNeeded(added);
    }
  };

  return (
    <>
      <Card className="tw:p-4 tw:h-full tw:flex tw:flex-col tw:min-w-70">
        <div className="tw:flex tw:items-center tw:justify-between tw:mb-5 tw:shrink-0">
          <div className="tw:flex tw:items-center tw:gap-3">
            <div className={classNames(PANEL_ICON_BOX_CLASS, 'tw:p-3')}>
              <Documents className="tw:text-fg-quaternary" size={20} />
            </div>
            <div>
              <Typography size="text-md" weight="semibold">
                {t(FOLDER_LABEL_KEY)}
              </Typography>
              <Typography
                className="tw:text-quaternary tw:flex tw:items-center tw:gap-2"
                size="text-xs">
                <span>
                  {folderCount} {t('label.folder-plural')}
                </span>
                <Dot className="tw:text-quaternary" size="micro" />
                <span data-testid="folder-view-file-count">
                  {fileCount} {t('label.file-plural')}
                </span>
              </Typography>
            </div>
          </div>
          {canCreate && (
            <ButtonUtility
              color="secondary"
              data-testid="add-folder-btn"
              icon={Plus}
              size="sm"
              tooltip={t('label.add-entity', { entity: t(FOLDER_LABEL_KEY) })}
              onClick={() => setIsCreateModalOpen(true)}
            />
          )}
        </div>

        <div
          className="tw:flex-1 tw:overflow-y-auto"
          onScroll={handleFoldersScroll}>
          {isTreeLoading ? (
            <div className="tw:flex tw:flex-col tw:gap-2">
              {/* Static-length skeleton placeholder, never reordered */}
              {Array.from({ length: 4 }, (_, i) => `folder-skeleton-${i}`).map(
                (skeletonKey) => (
                  <Skeleton
                    height="32px"
                    key={skeletonKey}
                    variant="rounded"
                    width="100%"
                  />
                )
              )}
            </div>
          ) : (
            <Tree
              aria-label={t('label.folder-plural')}
              className="tw:w-full"
              expandedKeys={expandedKeys}
              onExpandedChange={handleExpandedChange}>
              {visibleFolders.map((folder) => (
                <FolderTreeItem
                  canDelete={canDelete}
                  folder={folder}
                  folderState={folderFilesState.get(folder.id)}
                  isExpanded={expandedKeys.has(folder.id)}
                  isFolderLoading={
                    expandedKeys.has(folder.id) &&
                    fetchingFolderIds.has(folder.id)
                  }
                  isSelected={selectedFolderId === folder.id}
                  key={folder.id}
                  onFolderFilesToggle={handleFolderFilesToggle}
                  onRequestDelete={setFolderToDelete}
                  onSelectFolderItem={handleFolderItemSelect}
                  onUploadToFolder={onUploadToFolder}
                />
              ))}
            </Tree>
          )}
          {!isLoading && isLoadingMoreFolders && (
            <div
              className="tw:flex tw:flex-col tw:gap-2 tw:px-1 tw:py-2"
              data-testid="folders-loading-more">
              <Skeleton height="28px" variant="rounded" width="100%" />
            </div>
          )}
        </div>
      </Card>

      <CreateFolderModal
        isOpen={isCreateModalOpen}
        onClose={() => setIsCreateModalOpen(false)}
        onCreated={handleFolderCreated}
      />

      {folderToDelete && (
        <DeleteModal
          entityTitle={folderToDelete.displayName ?? folderToDelete.name}
          isDeleting={isDeletingFolder}
          message={t('message.delete-entity-message', {
            entity: folderToDelete.displayName ?? folderToDelete.name,
          })}
          open={Boolean(folderToDelete)}
          onCancel={() => setFolderToDelete(undefined)}
          onDelete={handleDeleteConfirm}
        />
      )}
    </>
  );
};

export default forwardRef(DocumentFolderView);
