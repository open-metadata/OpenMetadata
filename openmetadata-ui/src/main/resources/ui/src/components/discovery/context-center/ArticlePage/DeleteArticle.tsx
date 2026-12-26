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
import { useQuery } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { FC, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import {
  deleteKnowledgePage,
  getArticleCount,
} from '../../../../rest/knowledgeCenterAPI';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import { refreshArticleCountAndMenu } from '../../../../utils/ContextCenterPureUtils';
import { CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { removeFromKnowledgeCenterRecentViewed } from '../../../../utils/KnowledgePageUtils';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import DeleteModal from '../../../common/DeleteModal/DeleteModal';

interface DeleteArticleProps {
  article: KnowledgePage;
  onClose: () => void;
}

/** Asks before an article, and everything under it, moves to the archive. */
const DeleteArticle: FC<DeleteArticleProps> = ({ article, onClose }) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [isDeleting, setIsDeleting] = useState(false);
  const { fullyQualifiedName: parent } = article;
  const {
    data: subArticleCount = 0,
    isError: isCountUnknown,
    isLoading: isCounting,
  } = useQuery({
    queryKey: [...CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY, 'count', parent],
    queryFn: () => getArticleCount({ parent }),
  });
  const name = getEntityName(article) || t('label.untitled');

  const remove = async () => {
    setIsDeleting(true);
    try {
      await deleteKnowledgePage(article.id, true, false);
      removeFromKnowledgeCenterRecentViewed(article.id);
      refreshArticleCountAndMenu();
      showSuccessToast(t('message.article-moved-to-archive', { name }));
      // A folder's page is the list of what it holds.
      navigate(
        article.parent?.fullyQualifiedName
          ? contextCenterClassBase.getArticlePath(
              article.parent.fullyQualifiedName
            )
          : contextCenterClassBase.getArticlesListPath()
      );
    } catch (error) {
      showErrorToast(error as AxiosError);
      setIsDeleting(false);
    }
  };

  return (
    <DeleteModal
      entityTitle={name}
      isDeleting={isDeleting}
      message={[
        subArticleCount > 0 &&
          t('message.delete-article-with-sub-articles', {
            count: subArticleCount,
          }),
        isCountUnknown && t('message.sub-articles-not-counted'),
        t('message.delete-article-moves-to-archive'),
      ]
        .filter(Boolean)
        .join(' ')}
      // Opens once it can say what goes along.
      open={!isCounting}
      onCancel={onClose}
      onDelete={remove}
    />
  );
};

export default DeleteArticle;
