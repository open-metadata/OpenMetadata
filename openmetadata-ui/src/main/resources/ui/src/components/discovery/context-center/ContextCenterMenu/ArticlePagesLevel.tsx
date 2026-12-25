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
  Folder,
  QuickLink,
} from '@openmetadata/ui-core-components/icons';
import { FC, ReactNode, useEffect } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityType } from '../../../../enums/entity.enum';
import { useContextCenterMenuStore } from '../../../../hooks/useContextCenterMenuStore';
import {
  PageHierarchy,
  PagePlacement,
  PageType,
} from '../../../../interface/knowledge-center.interface';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import {
  getArticlesListHref,
  getMenuPageName,
  getPageKey,
  isChainAncestor,
  isFolderPage,
  PageLevelScope,
} from '../../../../utils/ContextCenterMenuUtils';
import { MenuIcon } from './ContextCenterMenu.types';
import MenuTreeItem from './MenuTreeItem';
import { usePageLevel } from './usePageLevel';

const PAGE_ICONS: Record<PageType, MenuIcon> = {
  [PageType.ARTICLE]: Article,
  [PageType.FOLDER]: Folder,
  [PageType.QUICK_LINK]: QuickLink,
};

interface ArticleTreeContext {
  /** The domain the level sits in; new articles added here take it. */
  domainFqn?: string;
  /** The open article's chain of pages from the top, when it lies in this level's branch. */
  activeChain: string[];
  /** The tree key of the row to highlight. */
  activeKey?: string;
  canCreate: boolean;
  onCreateArticle: (placement: PagePlacement) => void;
}

export interface ArticlePagesLevelProps extends ArticleTreeContext {
  scope: PageLevelScope;
  /** Unique within the tree; names this level's "All N articles" and note rows. */
  levelKey: string;
  /** Folders sit at the top or in other folders, never under an article. */
  holdsFolders?: boolean;
}

interface PageRowProps extends ArticleTreeContext {
  page: PageHierarchy;
  /** Renders the level under the row while it is open. */
  renderLevel: (levelKey: string, scope: PageLevelScope) => ReactNode;
}

const PageRow: FC<PageRowProps> = ({
  page,
  renderLevel,
  activeChain,
  activeKey,
  canCreate,
  domainFqn,
  onCreateArticle,
}) => {
  const { t } = useTranslation();
  const key = getPageKey(page.fullyQualifiedName);
  const isExpanded = useContextCenterMenuStore((state) =>
    state.expandedKeys.articles.includes(key)
  );
  // Selected per row, so a keystroke in the title renders only the row of the open article.
  const typedTitle = useContextCenterMenuStore(({ typedTitle }) =>
    typedTitle?.fqn === page.fullyQualifiedName ? typedTitle.title : undefined
  );
  const clearTypedTitle = useContextCenterMenuStore(
    (state) => state.clearTypedTitle
  );
  // Once the menu's own data has the title, that data leads again, so a later rename shows.
  const isTypedTitleSaved = typedTitle?.trim() === page.displayName;
  useEffect(() => {
    if (isTypedTitleSaved) {
      clearTypedTitle();
    }
  }, [clearTypedTitle, isTypedTitleSaved]);
  const name =
    getMenuPageName({
      ...page,
      displayName: typedTitle ?? page.displayName,
    }) || t('label.untitled');
  const isFolder = isFolderPage(page);
  const addActions =
    canCreate && page.pageType !== PageType.QUICK_LINK
      ? [
          {
            id: 'new-article',
            label: t(isFolder ? 'label.new-article' : 'label.new-sub-article'),
            onAction: () =>
              onCreateArticle({
                parent: { id: page.id, type: EntityType.KNOWLEDGE_PAGE },
                domainFqn,
              }),
          },
        ]
      : [];

  return (
    <MenuTreeItem
      addActions={addActions}
      hasChildren={
        page.childrenCount > 0 ||
        isChainAncestor(activeChain, page.fullyQualifiedName)
      }
      href={
        isFolder
          ? getArticlesListHref(contextCenterClassBase.getArticlesListPath(), {
              parent: page.fullyQualifiedName,
            })
          : contextCenterClassBase.getArticlePath(page.fullyQualifiedName)
      }
      icon={PAGE_ICONS[page.pageType]}
      id={key}
      isActive={activeKey === key}
      label={name}
      testId={`menu-page-${name}`}>
      {isExpanded
        ? renderLevel(key, { parent: page.fullyQualifiedName })
        : null}
    </MenuTreeItem>
  );
};

const ArticlePagesLevel: FC<ArticlePagesLevelProps> = ({
  scope,
  levelKey,
  holdsFolders = true,
  ...context
}) => {
  const { t } = useTranslation();
  const level = usePageLevel(scope, context.activeChain, holdsFolders);

  if (level.isLoading || level.folders.length + level.articles.length === 0) {
    return (
      <MenuTreeItem
        isMuted
        id={`${levelKey}:note`}
        label={
          level.isLoading
            ? t('label.loading')
            : t('label.no-entity', { entity: t('label.article-plural') })
        }
        testId={level.isLoading ? 'menu-tree-loading' : 'menu-tree-empty'}
      />
    );
  }

  const renderPage = (page: PageHierarchy) => (
    <PageRow
      {...context}
      key={page.fullyQualifiedName}
      page={page}
      renderLevel={(childKey, childScope) => (
        <ArticlePagesLevel
          {...context}
          holdsFolders={isFolderPage(page)}
          levelKey={childKey}
          scope={childScope}
        />
      )}
    />
  );

  return (
    <>
      {level.folders.map(renderPage)}
      {level.hasMoreFolders ? (
        <MenuTreeItem
          isMuted
          id={`${levelKey}:more-folders`}
          label={t('label.show-more')}
          testId={`menu-more-folders-${levelKey}`}
          onAction={level.showMoreFolders}
        />
      ) : null}
      {level.articles.map(renderPage)}
      {level.hasMoreArticles ? (
        <MenuTreeItem
          isMuted
          href={getArticlesListHref(
            contextCenterClassBase.getArticlesListPath(),
            scope
          )}
          id={`${levelKey}:all`}
          label={t('label.all-count-articles', { count: level.articleCount })}
          testId={`menu-all-articles-${levelKey}`}
        />
      ) : null}
    </>
  );
};

export default ArticlePagesLevel;
