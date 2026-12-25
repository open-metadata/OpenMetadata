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
  File06,
  FolderOpen,
  Upload01,
} from '@openmetadata/ui-core-components/icons';
import { FC, ReactNode, useEffect } from 'react';
import { useTranslation } from 'react-i18next';
import { ContextFile } from '../../../../generated/entity/data/contextFile';
import { Folder } from '../../../../generated/entity/data/folder';
import { useContextCenterMenuStore } from '../../../../hooks/useContextCenterMenuStore';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import {
  getDocumentsListHref,
  getFileKey,
  getFileTypeLabel,
  getFolderKey,
} from '../../../../utils/ContextCenterMenuUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import MenuTreeItem from './MenuTreeItem';
import { useDocumentFolderLevel } from './useDocumentFolderLevel';

interface DocumentTreeContext {
  /** The open document, shown in its folder even when past the first few files. */
  activeFile?: ContextFile;
  /** The folder the Documents list is filtered to. */
  activeFolderId?: string;
  canCreate: boolean;
  onUpload: (folder: Folder) => void;
}

export interface DocumentFolderLevelProps extends DocumentTreeContext {
  /** The folder whose folders and files are listed; unset lists the top-level folders. */
  parentFolder?: Folder;
}

const getKeyOfFolder = (folder: Folder): string =>
  getFolderKey(folder.fullyQualifiedName ?? folder.id);

const hasContents = ({ children, childrenCount }: Folder): boolean =>
  Boolean(childrenCount) || Boolean(children?.length);

interface FolderRowProps
  extends Pick<DocumentTreeContext, 'canCreate' | 'onUpload'> {
  folder: Folder;
  isActive: boolean;
  /** Renders the folder's contents while it is open. */
  renderLevel: () => ReactNode;
}

const FolderRow: FC<FolderRowProps> = ({
  folder,
  isActive,
  canCreate,
  onUpload,
  renderLevel,
}) => {
  const { t } = useTranslation();
  const key = getKeyOfFolder(folder);
  const isExpanded = useContextCenterMenuStore((state) =>
    state.expandedKeys.documents.includes(key)
  );
  const expandKeys = useContextCenterMenuStore((state) => state.expandKeys);
  const name = getEntityName(folder);
  const uploadLabel = t('label.upload-to-name', { name });
  const addActions = canCreate
    ? [
        {
          id: 'upload',
          label: uploadLabel,
          icon: Upload01,
          onAction: () => onUpload(folder),
        },
      ]
    : [];

  // Filtering the list to a folder also opens it here; the person can close it afterwards.
  useEffect(() => {
    if (isActive) {
      expandKeys('documents', [key]);
    }
  }, [expandKeys, isActive, key]);

  return (
    <MenuTreeItem
      addActions={addActions}
      count={folder.childrenCount || undefined}
      hasChildren={hasContents(folder)}
      href={getDocumentsListHref(
        contextCenterClassBase.getDocumentsListPath(),
        folder.id
      )}
      icon={FolderOpen}
      id={key}
      isActive={isActive}
      label={name}
      testId={`menu-folder-${name}`}>
      {isExpanded ? renderLevel() : null}
    </MenuTreeItem>
  );
};

const FileRow: FC<{ file: ContextFile; isActive: boolean }> = ({
  file,
  isActive,
}) => {
  const name = getEntityName(file);

  return (
    <MenuTreeItem
      href={contextCenterClassBase.getDocumentPagePath(file.id)}
      icon={File06}
      id={getFileKey(file.id)}
      isActive={isActive}
      label={name}
      testId={`menu-file-${name}`}
      typeLabel={getFileTypeLabel(file.name, file.fileExtension)}
    />
  );
};

const LevelNote: FC<{
  levelKey: string;
  isLoading: boolean;
  isTopLevel: boolean;
}> = ({ levelKey, isLoading, isTopLevel }) => {
  const { t } = useTranslation();
  const emptyLabel = isTopLevel
    ? t('label.no-entity', { entity: t('label.folder-plural') })
    : t('message.folder-has-no-files-yet');

  return (
    <MenuTreeItem
      isMuted
      id={`${levelKey}:note`}
      label={isLoading ? t('label.loading') : emptyLabel}
      testId={isLoading ? 'menu-tree-loading' : 'menu-tree-empty'}
    />
  );
};

const DocumentFolderLevel: FC<DocumentFolderLevelProps> = ({
  parentFolder,
  ...context
}) => {
  const { t } = useTranslation();
  const { activeFile } = context;
  const level = useDocumentFolderLevel(parentFolder?.id, activeFile);
  const levelKey = parentFolder ? getKeyOfFolder(parentFolder) : 'documents';

  if (level.hasFailed) {
    return (
      <MenuTreeItem
        isLink
        id={`${levelKey}:failed`}
        label={t('message.menu-level-failed')}
        testId="menu-tree-failed"
        onAction={level.onRetry}
      />
    );
  }

  if (level.isLoading || level.folders.length + level.files.length === 0) {
    return (
      <LevelNote
        isLoading={level.isLoading}
        isTopLevel={!parentFolder}
        levelKey={levelKey}
      />
    );
  }

  return (
    <>
      {level.folders.map((folder) => (
        <FolderRow
          canCreate={context.canCreate}
          folder={folder}
          isActive={context.activeFolderId === folder.id}
          key={folder.id}
          renderLevel={() => (
            <DocumentFolderLevel {...context} parentFolder={folder} />
          )}
          onUpload={context.onUpload}
        />
      ))}
      {level.hasMoreFolders ? (
        <MenuTreeItem
          isLink
          id={`${levelKey}:more-folders`}
          label={t('label.show-more')}
          testId={`menu-more-folders-${levelKey}`}
          onAction={level.showMoreFolders}
        />
      ) : null}
      {level.files.map((file) => (
        <FileRow
          file={file}
          isActive={activeFile?.id === file.id}
          key={file.id}
        />
      ))}
      {level.hasMoreFiles ? (
        <MenuTreeItem
          isLink
          href={getDocumentsListHref(
            contextCenterClassBase.getDocumentsListPath(),
            parentFolder?.id
          )}
          id={`${levelKey}:all`}
          label={t('label.all-count-files', { count: level.fileTotal })}
          testId={`menu-all-files-${levelKey}`}
        />
      ) : null}
    </>
  );
};

export default DocumentFolderLevel;
