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
import {
  Article,
  FolderPlus,
  Globe01,
} from '@openmetadata/ui-core-components/icons';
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
  getArticlesListHref,
  PageLevelScope,
} from '../../../../utils/ContextCenterMenuUtils';
import {
  createArticleKnowledgePage,
  createFolderKnowledgePage,
} from '../../../../utils/ContextCenterPureUtils';
import CreateFolderModal from '../../../ContextCenter/CreateFolderModal/CreateFolderModal.component';
import ArticlePagesLevel from './ArticlePagesLevel';
import MenuTreeItem from './MenuTreeItem';
import { ArticleBranch, useArticleBranches } from './useArticleBranches';

const ALL_PAGES_SCOPE: PageLevelScope = {};
const NO_CHAIN: string[] = [];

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
  const { activeBranchKey, activeChain, branches, isLoading } =
    useArticleBranches();
  const listPath = contextCenterClassBase.getArticlesListPath();
  const activeKey = getActiveArticlesKey(pathname, search, listPath);

  const levelProps = {
    activeKey,
    canCreate,
    onCreateArticle: (placement: PagePlacement) =>
      void createArticleKnowledgePage(userId, navigate, undefined, placement),
  };

  const getAddActions = ({ domainFqn }: ArticleBranch) =>
    canCreate
      ? [
          {
            id: 'new-article',
            label: t('label.new-article'),
            icon: Article,
            onAction: () => levelProps.onCreateArticle({ domainFqn }),
          },
          {
            id: 'new-folder',
            label: t('label.new-folder'),
            icon: FolderPlus,
            onAction: () => setArticleFolderPlacement({ domainFqn }),
          },
        ]
      : [];

  const renderBranch = (branch: ArticleBranch) => (
    <MenuTreeItem
      hasChildren
      addActions={getAddActions(branch)}
      addLabel={t('label.add')}
      href={getArticlesListHref(listPath, branch.scope)}
      icon={Globe01}
      id={branch.key}
      isActive={activeKey === branch.key}
      key={branch.key}
      label={branch.label}
      testId={`menu-domain-${branch.domainFqn ?? 'none'}`}>
      {expandedKeys.includes(branch.key) ? (
        <ArticlePagesLevel
          {...levelProps}
          activeChain={branch.key === activeBranchKey ? activeChain : NO_CHAIN}
          domainFqn={branch.domainFqn}
          levelKey={branch.key}
          scope={branch.scope}
        />
      ) : null}
    </MenuTreeItem>
  );

  return (
    <>
      {isLoading ? null : (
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
          {branches.length > 0 ? (
            branches.map(renderBranch)
          ) : (
            <ArticlePagesLevel
              {...levelProps}
              activeChain={activeChain}
              levelKey="articles"
              scope={ALL_PAGES_SCOPE}
            />
          )}
        </Tree>
      )}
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
