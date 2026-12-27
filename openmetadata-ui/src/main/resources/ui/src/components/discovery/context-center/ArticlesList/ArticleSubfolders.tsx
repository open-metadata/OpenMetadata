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
import { ArticleFolder } from '@openmetadata/ui-core-components/icons';
import { useQuery } from '@tanstack/react-query';
import { FC } from 'react';
import { Link } from 'react-router-dom';
import {
  PageHierarchy,
  PageType,
} from '../../../../interface/knowledge-center.interface';
import { getPageTreeLevel } from '../../../../rest/knowledgeCenterAPI';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import {
  getArticlesListHref,
  MENU_MORE_FOLDERS_SIZE,
} from '../../../../utils/ContextCenterMenuUtils';
import { CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';
import { formatNumberWithComma } from '../../../../utils/NumberUtils';
import {
  ARTICLE_BUTTON,
  ARTICLE_STYLES,
} from '../ArticlePage/ArticlePage.styles';
import { getArticleCountQuery } from '../ContextCenterMenu/usePageLevel';
import { usePageName } from '../ContextCenterMenu/usePageName';
import { ARTICLES_LIST_STYLES } from './ArticlesList.styles';

const Subfolder: FC<{ folder: PageHierarchy }> = ({ folder }) => {
  const name = usePageName(folder);
  const parent = folder.fullyQualifiedName;
  const { data: count } = useQuery(getArticleCountQuery({ parent }));

  return (
    <Link
      className={ARTICLE_BUTTON.neutral}
      to={getArticlesListHref(contextCenterClassBase.getArticlesListPath(), {
        parent,
      })}>
      <ArticleFolder className="tw:text-article-brand" size={16} />
      {name}
      {count !== undefined && (
        <span className={ARTICLE_STYLES.meta}>
          {formatNumberWithComma(count)}
        </span>
      )}
    </Link>
  );
};

/** The folders right inside the folder the list shows. */
const ArticleSubfolders: FC<{ folderFqn: string }> = ({ folderFqn }) => {
  const { data } = useQuery({
    queryKey: [
      ...CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY,
      'subfolders',
      folderFqn,
    ],
    queryFn: () =>
      getPageTreeLevel({
        limit: MENU_MORE_FOLDERS_SIZE,
        pageType: PageType.FOLDER,
        parent: folderFqn,
      }),
  });

  return data?.data.length ? (
    <div className={ARTICLES_LIST_STYLES.folders} data-testid="subfolders">
      {data.data.map((folder) => (
        <Subfolder folder={folder} key={folder.id} />
      ))}
    </div>
  ) : null;
};

export default ArticleSubfolders;
