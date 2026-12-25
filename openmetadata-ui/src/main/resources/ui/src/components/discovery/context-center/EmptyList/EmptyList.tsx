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
  ArticleArchived,
  ArticleCheck,
  ArticleClose,
  ArticleDocument,
  ArticleFilters,
  ArticleFollow,
  ArticleOpenFolder,
  ArticleSearch,
} from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { SearchPageRequest } from '../../../../utils/SearchPagedList.utils';
import { ArticlesView } from '../ArticlesList/articlesView.utils';
import { EMPTY_LIST_STYLES } from './EmptyList.styles';
import {
  describeEmptyList,
  EmptyListAction,
  EmptyListKind,
} from './emptyList.utils';
import { CountedWayOut, useWaysOut, WayOut } from './useWaysOut';

const ICONS = {
  archive: <ArticleArchived size={24} />,
  document: <ArticleDocument size={23} />,
  done: <ArticleCheck size={24} />,
  filters: <ArticleFilters size={23} />,
  folder: <ArticleOpenFolder size={24} />,
  search: <ArticleSearch size={23} />,
  star: <ArticleFollow size={23} />,
};

const COUNT_KEYS: Record<EmptyListKind, string> = {
  archive: 'label.article-with-count',
  articles: 'label.article-with-count',
  documents: 'label.file-with-count',
};

const NO_CANDIDATES: WayOut[] = [];

interface EmptyListProps {
  kind: EmptyListKind;
  folder?: string;
  /** The search for everything in the folder, when more than the folder narrows the list. */
  folderRequest?: SearchPageRequest;
  searchText?: string;
  view?: ArticlesView;
  hasFilters?: boolean;
  /** Everything that narrows the list and could be taken away. */
  candidates?: WayOut[];
  /** What the reader can do; an action that is not theirs is left out. */
  actions?: Partial<Record<EmptyListAction, () => void>>;
}

interface WaysOutProps {
  kind: EmptyListKind;
  waysOut: CountedWayOut[];
}

/** Each thing that could be taken away, with how much would show then. */
const WaysOut: FC<WaysOutProps> = ({ kind, waysOut }) => {
  const { t } = useTranslation();

  return waysOut.length > 0 ? (
    <div className={EMPTY_LIST_STYLES.waysOut}>
      {waysOut.map(({ id, label, count, remove }) => (
        <button
          className={EMPTY_LIST_STYLES.wayOut}
          key={id}
          type="button"
          onClick={remove}>
          <ArticleClose className={EMPTY_LIST_STYLES.wayOutSide} size={15} />
          <span className={EMPTY_LIST_STYLES.wayOutLabel}>
            {t('label.remove-named-filter', { filter: label })}
          </span>
          <span className={EMPTY_LIST_STYLES.wayOutSide}>
            {t(COUNT_KEYS[kind], { count })}
          </span>
        </button>
      ))}
    </div>
  ) : null;
};

/** Stands where a list has nothing to show: says why, and offers what would show something. */
const EmptyList: FC<EmptyListProps> = ({
  kind,
  folder,
  folderRequest,
  searchText = '',
  view = 'all',
  hasFilters = false,
  candidates = NO_CANDIDATES,
  actions = {},
}) => {
  const { t } = useTranslation();
  const { isFolderEmpty, isLoading, waysOut } = useWaysOut(
    candidates,
    folderRequest
  );
  const message = describeEmptyList({
    kind,
    folder,
    isFolderEmpty,
    searchText,
    view,
    hasFilters,
    wayOutCount: waysOut.length,
  });
  const actionLabels: Record<EmptyListAction, string> = {
    clearFilters: t('label.clear-filter-plural'),
    clearSearch: t('label.clear-search'),
    create: t(
      kind === 'documents' ? 'label.upload-file' : 'label.start-an-article'
    ),
    searchEverything: t('label.search-everything'),
    viewAll: folder
      ? t('label.view-all-in-folder', { folder })
      : t('label.view-all-article-plural'),
  };
  const offered = message.actions.filter((action) => actions[action]);

  return (
    <section
      aria-busy={isLoading}
      aria-live="polite"
      className={EMPTY_LIST_STYLES.frame}
      data-testid="empty-list">
      {!isLoading && (
        <>
          <span
            className={
              message.icon === 'done'
                ? EMPTY_LIST_STYLES.tileDone
                : EMPTY_LIST_STYLES.tile
            }>
            {ICONS[message.icon]}
          </span>
          <h2 className={EMPTY_LIST_STYLES.title}>
            {t(message.titleKey, {
              folder,
              folderName: folder,
              text: searchText,
            })}
          </h2>
          <p className={EMPTY_LIST_STYLES.description}>
            {t(message.descriptionKey)}
          </p>
          {!isFolderEmpty && <WaysOut kind={kind} waysOut={waysOut} />}
          {offered.length > 0 && (
            <div className={EMPTY_LIST_STYLES.actions}>
              {offered.map((action, index) => (
                <button
                  className={
                    index === 0 && action !== 'viewAll'
                      ? EMPTY_LIST_STYLES.mainAction
                      : EMPTY_LIST_STYLES.action
                  }
                  key={action}
                  type="button"
                  onClick={actions[action]}>
                  {actionLabels[action]}
                </button>
              ))}
            </div>
          )}
        </>
      )}
    </section>
  );
};

export default EmptyList;
