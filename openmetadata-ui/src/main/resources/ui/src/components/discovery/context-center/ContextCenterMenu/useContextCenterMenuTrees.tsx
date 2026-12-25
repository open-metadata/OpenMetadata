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
  Article,
  FolderPlus,
  Upload01,
} from '@openmetadata/ui-core-components/icons';
import { useQueryClient } from '@tanstack/react-query';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useLocation } from 'react-router-dom';
import { usePermissionProvider } from '../../../../context/PermissionProvider/PermissionProvider';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { Folder } from '../../../../generated/entity/data/folder';
import {
  ContextCenterMenuTreeName,
  useContextCenterMenuStore,
} from '../../../../hooks/useContextCenterMenuStore';
import { SubNavItemTree } from '../../../../interface/app-module.interface';
import {
  getActiveArticleFqn,
  getActiveDocumentId,
} from '../../../../utils/ContextCenterMenuUtils';
import { CONTEXT_CENTER_MENU_DOCUMENTS_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';
import CreateFolderModal from '../../../ContextCenter/CreateFolderModal/CreateFolderModal.component';
import { Intent } from '../../../platform/ai-shell/AppModule.types';
import { emitIntent } from '../../../platform/ai-shell/useIntent';
import ArticlesMenuTree from './ArticlesMenuTree';
import DocumentsMenuTree from './DocumentsMenuTree';
import MenuAddButton from './MenuAddButton';

/** The trees the Articles and Documents menu items open into, keyed by sub-nav item key. */
export const useContextCenterMenuTrees = (): Record<string, SubNavItemTree> => {
  const { t } = useTranslation();
  const { pathname } = useLocation();
  const queryClient = useQueryClient();
  const { permissions } = usePermissionProvider();
  const openTrees = useContextCenterMenuStore((state) => state.openTrees);
  const setTreeOpen = useContextCenterMenuStore((state) => state.setTreeOpen);
  const setUploadFolderFqn = useContextCenterMenuStore(
    (state) => state.setUploadFolderFqn
  );
  const setArticleFolderPlacement = useContextCenterMenuStore(
    (state) => state.setArticleFolderPlacement
  );
  const [isCreateFolderOpen, setIsCreateFolderOpen] = useState(false);
  const canCreate = Boolean(
    permissions?.[ResourceEntity.KNOWLEDGE_PAGE]?.Create
  );

  // Opening an article or a document opens its tree, so the open item can be seen in the menu.
  const activeTree: ContextCenterMenuTreeName | undefined = useMemo(() => {
    let tree: ContextCenterMenuTreeName | undefined;
    if (getActiveArticleFqn(pathname)) {
      tree = 'articles';
    } else if (getActiveDocumentId(pathname)) {
      tree = 'documents';
    }

    return tree;
  }, [pathname]);
  useEffect(() => {
    if (activeTree) {
      setTreeOpen(activeTree, true);
    }
  }, [activeTree, pathname, setTreeOpen]);

  const handleUpload = useCallback(
    (folder?: Folder) => {
      setUploadFolderFqn(folder?.fullyQualifiedName);
      emitIntent(Intent.UploadFile);
    },
    [setUploadFolderFqn]
  );

  const handleNewArticleFolder = useCallback(() => {
    setTreeOpen('articles', true);
    setArticleFolderPlacement({});
  }, [setTreeOpen, setArticleFolderPlacement]);

  const handleFolderCreated = useCallback(() => {
    queryClient.invalidateQueries({
      queryKey: CONTEXT_CENTER_MENU_DOCUMENTS_QUERY_KEY,
    });
    setTreeOpen('documents', true);
  }, [queryClient, setTreeOpen]);

  return useMemo(
    () => ({
      articles: {
        isOpen: openTrees.articles,
        onToggle: () => setTreeOpen('articles', !openTrees.articles),
        actions: (
          <MenuAddButton
            actions={
              canCreate
                ? [
                    {
                      id: 'new-article',
                      label: t('label.new-article'),
                      icon: Article,
                      onAction: () => emitIntent(Intent.CreateArticle),
                    },
                    {
                      id: 'new-folder',
                      label: t('label.new-folder'),
                      icon: FolderPlus,
                      onAction: handleNewArticleFolder,
                    },
                  ]
                : []
            }
            label={t('label.add')}
            testId="menu-articles-add"
          />
        ),
        content: <ArticlesMenuTree canCreate={canCreate} />,
      },
      documents: {
        isOpen: openTrees.documents,
        onToggle: () => setTreeOpen('documents', !openTrees.documents),
        actions: (
          <>
            <MenuAddButton
              actions={
                canCreate
                  ? [
                      {
                        id: 'new-folder',
                        label: t('label.new-folder'),
                        icon: FolderPlus,
                        onAction: () => setIsCreateFolderOpen(true),
                      },
                      {
                        id: 'upload',
                        label: t('label.upload-file'),
                        icon: Upload01,
                        onAction: () => handleUpload(),
                      },
                    ]
                  : []
              }
              label={t('label.add')}
              testId="menu-documents-add"
            />
            <CreateFolderModal
              isOpen={isCreateFolderOpen}
              onClose={() => setIsCreateFolderOpen(false)}
              onCreated={handleFolderCreated}
            />
          </>
        ),
        content: (
          <DocumentsMenuTree canCreate={canCreate} onUpload={handleUpload} />
        ),
      },
    }),
    [
      openTrees,
      canCreate,
      isCreateFolderOpen,
      t,
      setTreeOpen,
      handleUpload,
      handleNewArticleFolder,
      handleFolderCreated,
    ]
  );
};
