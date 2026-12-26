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
  ArticleComment,
  ArticleCopyLink,
  ArticleDelete,
  ArticleFollow,
  ArticleMore,
} from '@openmetadata/ui-core-components/icons';
import { FC, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ComposeOnArticle } from './useArticleComment';
import { useClipboard } from '../../../../hooks/useClipBoard';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import { showSuccessToast } from '../../../../utils/ToastUtils';
import {
  ARTICLE_BUTTON,
  ARTICLE_STYLES,
  BLOCK_MENU_STYLES,
} from './ArticlePage.styles';
import { ArticleSocialActions } from './ArticlePage.types';
import DeleteArticle from './DeleteArticle';
import { useActionsMenu } from './useActionsMenu';

interface ArticleMoreMenuProps {
  article: KnowledgePage;
  canDelete: boolean;
  social: ArticleSocialActions;
  /** Unset for someone who only reads. */
  onComposeOnArticle?: ComposeOnArticle;
}

/** What can be done with an article besides writing and reading it. */
const ArticleMoreMenu: FC<ArticleMoreMenuProps> = ({
  article,
  canDelete,
  social: { isFollowing, toggleFollow },
  onComposeOnArticle,
}) => {
  const { t } = useTranslation();
  const { isOpen, closeToButton, containerRef, buttonProps, menuProps } =
    useActionsMenu();
  const [isDeleting, setIsDeleting] = useState(false);

  const link = `${
    globalThis.location.origin
  }${contextCenterClassBase.getArticlePath(article.fullyQualifiedName)}`;
  const { onCopyToClipBoard } = useClipboard(link, undefined, () =>
    showSuccessToast(t('message.link-copied'))
  );
  const run = (action: () => unknown) => () => {
    closeToButton();
    void action();
  };

  return (
    // Its own layer, so the menu covers the controls that float over the text.
    <div className="tw:relative tw:z-50" ref={containerRef}>
      <button
        {...buttonProps}
        aria-label={t('label.more-actions')}
        className={ARTICLE_BUTTON.icon}
        type="button">
        <ArticleMore size={18} />
      </button>
      {isOpen && (
        <div
          {...menuProps}
          aria-label={t('label.more-actions')}
          className={`${ARTICLE_STYLES.menu} tw:top-[42px] tw:right-0 tw:w-[210px] tw:p-1.5`}>
          <button
            className={BLOCK_MENU_STYLES.item}
            role="menuitem"
            type="button"
            onClick={run(() => onCopyToClipBoard(link))}>
            <ArticleCopyLink size={17} />
            {t('label.copy-link')}
          </button>
          <button
            className={BLOCK_MENU_STYLES.item}
            role="menuitem"
            type="button"
            onClick={run(toggleFollow)}>
            <ArticleFollow size={17} />
            {t(isFollowing ? 'label.un-follow' : 'label.follow')}
          </button>
          {onComposeOnArticle && (
            <button
              className={BLOCK_MENU_STYLES.item}
              role="menuitem"
              type="button"
              onClick={run(() => onComposeOnArticle('comment'))}>
              <ArticleComment size={17} />
              {t('label.comment-on-article')}
            </button>
          )}
          {canDelete && (
            <>
              <div className="tw:my-[5px] tw:h-px tw:bg-article-line" />
              <button
                className={BLOCK_MENU_STYLES.itemRemove}
                role="menuitem"
                type="button"
                onClick={run(() => setIsDeleting(true))}>
                <ArticleDelete size={17} />
                {t('label.delete-article')}
              </button>
            </>
          )}
        </div>
      )}
      {isDeleting && (
        <DeleteArticle article={article} onClose={() => setIsDeleting(false)} />
      )}
    </div>
  );
};

export default ArticleMoreMenu;
