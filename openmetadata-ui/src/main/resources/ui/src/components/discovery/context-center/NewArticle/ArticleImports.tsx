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
  Box,
  Button,
  Dialog,
  Modal,
  ModalOverlay,
  Typography,
} from '@openmetadata/ui-core-components';
import { FC, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ARTICLE_BUTTON } from '../ArticlePage/ArticlePage.styles';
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
  const close = () => setOrigin(undefined);

  const chooseFile = ({ accept }: ImportOrigin) => {
    if (input.current) {
      input.current.accept = accept;
      input.current.click();
    }
  };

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
          close();
          if (file) {
            onFile(file);
          }
        }}
      />
      <ModalOverlay
        isDismissable
        isOpen={Boolean(origin)}
        onOpenChange={(isOpen) => !isOpen && close()}>
        <Modal>
          <Dialog
            dividers="scroll"
            title={t('label.import-from-name', { name: origin?.name })}
            width={480}
            onClose={close}>
            <Dialog.Content>
              <Typography as="p" color="secondary" size="text-sm">
                {origin?.steps && t(origin.steps)}
              </Typography>
            </Dialog.Content>
            <Dialog.Footer>
              <Box className="tw:col-span-2" gap={3} justify="end">
                <Button color="secondary" size="sm" onPress={close}>
                  {t('label.cancel')}
                </Button>
                <Button
                  color="primary"
                  size="sm"
                  onPress={() => origin && chooseFile(origin)}>
                  {t('label.choose-file')}
                </Button>
              </Box>
            </Dialog.Footer>
          </Dialog>
        </Modal>
      </ModalOverlay>
    </div>
  );
};

export default ArticleImports;
