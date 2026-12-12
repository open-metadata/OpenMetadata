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

import type { ContextFile } from '../../../generated/entity/data/contextFile';
import { Folder } from '../../../generated/entity/data/folder';
import type { DocumentFileFilter } from '../../../rest/assetAPI';

export interface FolderOption {
  id: string;
  name: string;
}

export interface DocumentsViewProps {
  canDelete?: boolean;
  canEdit?: boolean;
  totalFileCount: number;
  data: ContextFile[];
  folders?: FolderOption[];
  hasMoreFolders?: boolean;
  isLoadingMoreFolders?: boolean;
  isLoading: boolean;
  isLoadingMore?: boolean;
  previewFileId?: string;
  selectedIds?: Set<string>;
  selectedFolderName?: string;
  onDownload?: (file: ContextFile) => void;
  onDeleteFile?: (file: ContextFile) => void;
  onFileMoved?: (file: ContextFile, targetFolderId: string | null) => void;
  /** Replaces the file with a read that carries every field the list asks for. */
  onFileRefreshed?: (file: ContextFile) => void;
  onFileUpdated?: (file: ContextFile) => void;
  onOpenPreview?: (file: ContextFile) => void;
  onPreview?: (file: ContextFile | undefined) => void;
  onSelectFile?: (fileId: string) => void;
  onClearSelection?: () => void;
  onBulkDelete?: () => void;
  onBulkMove?: (folderId: string) => void;
  onBulkDownload?: () => void;
  onScrollEnd?: () => void;
  onUploadFile?: () => void;
  onLoadMoreFolders?: () => void;
}

export interface MetaRowProps {
  label: string;
  value: string;
}

export interface DocumentPreviewPanelProps {
  file: ContextFile;
  /** False while `file` may be a search hit; its governance stays read-only until the REST read lands. */
  isDetailLoaded?: boolean;
  url: string;
  onClose: () => void;
  onFileRefreshed?: (file: ContextFile) => void;
  /** Takes a PATCH response, which carries stored fields only. */
  onFileUpdated?: (file: ContextFile) => void;
}

export interface DocumentGovernanceCardProps {
  file: ContextFile;
  isDetailLoaded?: boolean;
  /** Takes a PATCH response, which carries stored fields only. */
  onFileUpdated?: (file: ContextFile) => void;
  /** Takes a full read of the file, which carries every field the Documents list reads. */
  onFileRefreshed?: (file: ContextFile) => void;
}

export interface FolderPickerMenuProps {
  folders: FolderOption[];
  currentFolderId?: string;
  hasMoreFolders?: boolean;
  isLoadingMoreFolders?: boolean;
  onPick: (folderId: string) => void;
  onLoadMoreFolders?: () => void;
}
export interface FileActionsProps {
  canDelete?: boolean;
  canEdit?: boolean;
  file: ContextFile;
  folders?: FolderOption[];
  hasMoreFolders?: boolean;
  isLoadingMoreFolders?: boolean;
  onDeleteFile?: (file: ContextFile) => void;
  onFileMoved?: (file: ContextFile, targetFolderId: string | null) => void;
  onFileRefreshed?: (file: ContextFile) => void;
  onFileUpdated?: (file: ContextFile) => void;
  onLoadMoreFolders?: () => void;
}
export interface ListHeaderProps {
  canDelete?: boolean;
  canEdit?: boolean;
  totalFileCount: number;
  folders?: FolderOption[];
  hasMoreFolders?: boolean;
  isLoadingMoreFolders?: boolean;
  selectedCount: number;
  onClear?: () => void;
  onBulkDelete?: () => void;
  onBulkMove?: (folderId: string) => void;
  onBulkDownload?: () => void;
  onLoadMoreFolders?: () => void;
}

export interface FileRowProps {
  canDelete?: boolean;
  canEdit?: boolean;
  file: ContextFile;
  folders?: FolderOption[];
  hasMoreFolders?: boolean;
  isActive?: boolean;
  isLoadingMoreFolders?: boolean;
  isSelected?: boolean;
  onDownload?: (file: ContextFile) => void;
  onDeleteFile?: (file: ContextFile) => void;
  onFileMoved?: (file: ContextFile, targetFolderId: string | null) => void;
  onFileRefreshed?: (file: ContextFile) => void;
  onFileUpdated?: (file: ContextFile) => void;
  onOpenPreview?: (file: ContextFile) => void;
  onPreview?: (file: ContextFile) => void;
  onSelectFile?: (fileId: string) => void;
  onLoadMoreFolders?: () => void;
}

export type { FolderFilesState } from '../../../hooks/discovery/context-center/useFolderTreeFilter';

export interface DocumentFolderViewProps {
  folders: Folder[];
  isLoading: boolean;
  totalFileCount?: number;
  totalFolderCount?: number;
  selectedFolderId?: string;
  canCreate?: boolean;
  canDelete?: boolean;
  hasMoreFolders?: boolean;
  isLoadingMoreFolders?: boolean;
  onSelectFolder: (folderId: string | undefined) => void;
  onFoldersChanged: () => void;
  onUploadToFolder?: (folderId: string) => void;
  onLoadMoreFolders?: () => void;
  /** The active filters and search; the tree then shows only the folders and files that match. */
  fileFilter?: DocumentFileFilter;
}

export interface DocumentFolderViewHandle {
  refetchFolderFiles: (folderIds: string[]) => Promise<void>;
}
