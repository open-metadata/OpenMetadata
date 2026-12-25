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
import { Tree } from '@openmetadata/ui-core-components';
import { FC } from 'react';
import type { Selection } from 'react-aria-components';
import { useTranslation } from 'react-i18next';
import { useLocation, useNavigate } from 'react-router-dom';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { useContextCenterMenuStore } from '../../../../hooks/useContextCenterMenuStore';
import { PagePlacement } from '../../../../interface/knowledge-center.interface';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import {
  getActiveArticlesKey,
  PageLevelScope,
} from '../../../../utils/ContextCenterMenuUtils';
import {
  createArticleKnowledgePage,
  createFolderKnowledgePage,
} from '../../../../utils/ContextCenterPureUtils';
import CreateFolderModal from '../../../ContextCenter/CreateFolderModal/CreateFolderModal.component';
import ArticlePagesLevel from './ArticlePagesLevel';
import { useActiveArticleChain } from './useActiveArticleChain';

const ALL_PAGES_SCOPE: PageLevelScope = {};

export interface ArticlesMenuTreeProps {
  /** Whether the person may create pages; the + is hidden without it. */
  canCreate: boolean;
}

const ArticlesMenuTree: FC<ArticlesMenuTreeProps> = ({ canCreate }) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { pathname, search } = useLocation();
  const userId = useApplicationStore((state) => state.currentUser?.id) ?? '';
  const {
    expandedKeys: { articles: expandedKeys },
    setExpandedKeys,
    articleFolderPlacement,
    setArticleFolderPlacement,
  } = useContextCenterMenuStore();
  const activeChain = useActiveArticleChain();
  const listPath = contextCenterClassBase.getArticlesListPath();
  const activeKey = getActiveArticlesKey(pathname, search, listPath);

  return (
    <>
      <Tree
        aria-label={t('label.article-plural')}
        data-testid="articles-menu-tree"
        expandedKeys={new Set(expandedKeys)}
        selectionMode="none"
        onExpandedChange={(keys: Selection) => {
          if (keys !== 'all') {
            setExpandedKeys('articles', Array.from(keys).map(String));
          }
        }}>
        <ArticlePagesLevel
          activeChain={activeChain}
          activeKey={activeKey}
          canCreate={canCreate}
          levelKey="articles"
          scope={ALL_PAGES_SCOPE}
          onCreateArticle={(placement: PagePlacement) =>
            void createArticleKnowledgePage(
              userId,
              navigate,
              undefined,
              placement
            )
          }
          onCreateFolder={setArticleFolderPlacement}
        />
      </Tree>
      <CreateFolderModal
        isOpen={articleFolderPlacement !== undefined}
        onClose={() => setArticleFolderPlacement(undefined)}
        onSubmitName={async (name) => {
          await createFolderKnowledgePage(name, userId, articleFolderPlacement);
        }}
      />
    </>
  );
};

export default ArticlesMenuTree;
