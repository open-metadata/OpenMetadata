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
  FolderOpen,
  FolderPlus,
  QuickLink,
} from '@openmetadata/ui-core-components/icons';
import { useQuery } from '@tanstack/react-query';
import { FC, ReactNode } from 'react';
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
  getPageKey,
  isChainAncestor,
  isFolderPage,
  PageLevelScope,
} from '../../../../utils/ContextCenterMenuUtils';
import { MenuIcon } from './ContextCenterMenu.types';
import MenuTreeItem from './MenuTreeItem';
import { getArticleCountQuery, usePageLevel } from './usePageLevel';
import { usePageName } from './usePageName';
import { useQuickLink } from './useQuickLink';

const PAGE_ICONS: Record<PageType, MenuIcon> = {
  [PageType.ARTICLE]: Article,
  [PageType.FOLDER]: FolderOpen,
  [PageType.QUICK_LINK]: QuickLink,
};

interface ArticleTreeContext {
  /** The open article's chain of pages from the top of the tree. */
  activeChain: string[];
  /** The tree key of the row to highlight. */
  activeKey?: string;
  canCreate: boolean;
  onCreateArticle: (placement: PagePlacement) => void;
  onCreateFolder: (placement: PagePlacement) => void;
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

/** A folder always opens, if only to say it is empty; an article opens once it has sub-articles. */
const hasLevel = (page: PageHierarchy, activeChain: string[]): boolean =>
  isFolderPage(page) ||
  page.childrenCount > 0 ||
  isChainAncestor(activeChain, page.fullyQualifiedName);

const getPageHref = (page: PageHierarchy): string =>
  isFolderPage(page)
    ? getArticlesListHref(contextCenterClassBase.getArticlesListPath(), {
        parent: page.fullyQualifiedName,
      })
    : contextCenterClassBase.getArticlePath(page.fullyQualifiedName);

const PageRow: FC<PageRowProps> = ({
  page,
  renderLevel,
  activeChain,
  activeKey,
  canCreate,
  onCreateArticle,
  onCreateFolder,
}) => {
  const { t } = useTranslation();
  const key = getPageKey(page.fullyQualifiedName);
  const isExpanded = useContextCenterMenuStore((state) =>
    state.expandedKeys.articles.includes(key)
  );
  const name = usePageName(page);
  const isFolder = isFolderPage(page);
  const { data: count } = useQuery({
    ...getArticleCountQuery({ parent: page.fullyQualifiedName }),
    enabled: isFolder && page.childrenCount > 0,
  });
  const placement = {
    parent: { id: page.id, type: EntityType.KNOWLEDGE_PAGE },
  };
  const addArticle = {
    id: 'new-article',
    label: isFolder
      ? t('label.new-article')
      : t('label.new-sub-article-in-name', { name }),
    icon: Article,
    onAction: () => onCreateArticle(placement),
  };
  const addFolder = {
    id: 'new-folder',
    label: t('label.new-folder'),
    icon: FolderPlus,
    onAction: () => onCreateFolder(placement),
  };
  const isQuickLink = page.pageType === PageType.QUICK_LINK;
  const openQuickLink = useQuickLink(page.fullyQualifiedName, isQuickLink);
  const canOpen = hasLevel(page, activeChain);
  const canAdd = canCreate && !isQuickLink;
  const addActions = isFolder ? [addArticle, addFolder] : [addArticle];

  return (
    <MenuTreeItem
      addActions={canAdd ? addActions : []}
      addLabel={t('label.add-to-name', { name })}
      count={count}
      hasChildren={canOpen}
      href={openQuickLink ? undefined : getPageHref(page)}
      icon={PAGE_ICONS[page.pageType]}
      id={key}
      isActive={activeKey === key}
      label={name}
      testId={`menu-page-${name}`}
      onAction={openQuickLink}>
      {isExpanded && canOpen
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

  if (level.hasFailed) {
    return (
      <MenuTreeItem
        isLink
        id={`${levelKey}:failed`}
        key="failed"
        label={t('message.menu-level-failed')}
        testId="menu-tree-failed"
        onAction={level.onRetry}
      />
    );
  }

  if (level.isLoading || level.folders.length + level.articles.length === 0) {
    return (
      <MenuTreeItem
        isMuted
        id={`${levelKey}:note`}
        key="note"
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
      {level.hiddenFolderCount > 0 ? (
        <MenuTreeItem
          isLink
          id={`${levelKey}:more-folders`}
          label={t('label.count-more-folder', {
            count: level.hiddenFolderCount,
          })}
          testId={`menu-more-folders-${levelKey}`}
          onAction={level.onShowMoreFolders}
        />
      ) : null}
      {level.hiddenFolderCount === 0 && level.showsMoreFolders ? (
        <MenuTreeItem
          isLink
          id={`${levelKey}:fewer-folders`}
          label={t('label.show-fewer-folders')}
          testId={`menu-fewer-folders-${levelKey}`}
          onAction={level.onShowFewerFolders}
        />
      ) : null}
      {level.articles.map(renderPage)}
      {level.hasMoreArticles ? (
        <MenuTreeItem
          isLink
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
