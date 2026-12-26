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
  ArticleCheck,
  ArticleComment,
  ArticleEditing,
  ArticleOpen,
  ArticleSuggesting,
  ArticleViewing,
} from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { ARTICLE_MODE } from './ArticlePage.styles';
import { ArticleMode } from './ArticlePage.types';
import { useActionsMenu } from './useActionsMenu';

const MODES = {
  editing: {
    Icon: ArticleEditing,
    labelKey: 'label.editing',
    descriptionKey: 'message.mode-editing-description',
  },
  suggesting: {
    Icon: ArticleSuggesting,
    labelKey: 'label.suggesting',
    descriptionKey: 'message.mode-suggesting-description',
  },
  commenting: {
    Icon: ArticleComment,
    labelKey: 'label.commenting',
    descriptionKey: 'message.mode-commenting-description',
  },
  viewing: {
    Icon: ArticleViewing,
    labelKey: 'label.viewing',
    descriptionKey: 'message.mode-viewing-description',
  },
};

interface ArticleModeMenuProps {
  mode: ArticleMode;
  /** The modes this person may use; someone without edit rights never gets Editing. */
  modes: ArticleMode[];
  onChange: (mode: ArticleMode) => void;
}

/** What someone does with the text: change it, suggest changes, or only read it. */
const ArticleModeMenu: FC<ArticleModeMenuProps> = ({
  mode,
  modes,
  onChange,
}) => {
  const { t } = useTranslation();
  const { isOpen, closeToButton, containerRef, buttonProps, menuProps } =
    useActionsMenu();
  const { Icon, labelKey } = MODES[mode];

  return (
    // Its own layer, so the menu covers the controls that float over the text.
    <div className="tw:relative tw:z-50 tw:flex-none" ref={containerRef}>
      <button
        {...buttonProps}
        aria-label={t('label.mode-with-name', { mode: t(labelKey) })}
        className={ARTICLE_MODE.button}
        type="button">
        <Icon className="tw:text-article-text-muted" size={16} />
        {t(labelKey)}
        <ArticleOpen
          className="tw:ml-0.5 tw:text-article-text-muted"
          size={15}
        />
      </button>
      {isOpen && (
        <div
          {...menuProps}
          aria-label={t('label.mode')}
          className={ARTICLE_MODE.menu}>
          {modes.map((item) => {
            const { Icon: ItemIcon, ...keys } = MODES[item];

            return (
              <button
                aria-checked={item === mode}
                className={ARTICLE_MODE.item}
                key={item}
                role="menuitemradio"
                type="button"
                onClick={() => {
                  onChange(item);
                  closeToButton();
                }}>
                <ItemIcon className="tw:mt-0.5 tw:flex-none" size={18} />
                <span className="tw:min-w-0 tw:flex-1">
                  <span className={ARTICLE_MODE.name}>{t(keys.labelKey)}</span>
                  <span className={ARTICLE_MODE.description}>
                    {t(keys.descriptionKey)}
                  </span>
                </span>
                {item === mode && (
                  <ArticleCheck
                    className="tw:mt-[3px] tw:flex-none tw:text-article-brand"
                    size={16}
                  />
                )}
              </button>
            );
          })}
        </div>
      )}
    </div>
  );
};

export default ArticleModeMenu;
