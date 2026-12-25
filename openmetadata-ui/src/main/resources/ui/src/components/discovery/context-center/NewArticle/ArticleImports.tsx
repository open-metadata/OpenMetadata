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

import { FC, useCallback, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  ARTICLE_BUTTON,
  ARTICLE_DIALOG,
} from '../ArticlePage/ArticlePage.styles';
import { IMPORT_ORIGINS } from './NewArticle.constants';
import { NEW_ARTICLE_STYLES } from './NewArticle.styles';
import { ImportOrigin } from './NewArticle.types';

interface ArticleImportsProps {
  isDisabled: boolean;
  onFile: (file: File) => void;
}

/** Starts an article from a file; for another product it first says how to get the file. */
const ArticleImports: FC<ArticleImportsProps> = ({ isDisabled, onFile }) => {
  const { t } = useTranslation();
  const input = useRef<HTMLInputElement>(null);
  const [origin, setOrigin] = useState<ImportOrigin>();
  const showDialog = useCallback((dialog: HTMLDialogElement | null) => {
    if (dialog && !dialog.open) {
      dialog.showModal();
    }
  }, []);

  const chooseFile = ({ accept }: ImportOrigin) => {
    if (input.current) {
      input.current.accept = accept;
      input.current.click();
    }
  };
  const title = t('label.import-from-name', { name: origin?.name });

  return (
    <div className={NEW_ARTICLE_STYLES.imports}>
      {IMPORT_ORIGINS.map((item) => (
        <button
          className={ARTICLE_BUTTON.neutral}
          disabled={isDisabled}
          key={item.id}
          type="button"
          onClick={() => (item.steps ? setOrigin(item) : chooseFile(item))}>
          {item.name}
        </button>
      ))}
      <input
        hidden
        aria-label={t('label.choose-file')}
        data-testid="article-import-file"
        ref={input}
        type="file"
        onChange={({ target }) => {
          const file = target.files?.[0];
          // The same file can be chosen again after it could not be read.
          target.value = '';
          setOrigin(undefined);
          if (file) {
            onFile(file);
          }
        }}
      />
      {origin?.steps && (
        <dialog
          aria-label={title}
          className={ARTICLE_DIALOG.frame}
          ref={showDialog}
          onClose={() => setOrigin(undefined)}>
          <h2 className={ARTICLE_DIALOG.title}>{title}</h2>
          <p className={ARTICLE_DIALOG.text}>{t(origin.steps)}</p>
          <div className={ARTICLE_DIALOG.actions}>
            <button
              className={ARTICLE_BUTTON.neutral}
              type="button"
              onClick={() => setOrigin(undefined)}>
              {t('label.cancel')}
            </button>
            <button
              className={ARTICLE_BUTTON.main}
              type="button"
              onClick={() => chooseFile(origin)}>
              {t('label.choose-file')}
            </button>
          </div>
        </dialog>
      )}
    </div>
  );
};

export default ArticleImports;
