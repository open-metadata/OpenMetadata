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
import { ArticleOpenFolder } from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EMPTY_LIST_STYLES } from './EmptyList.styles';

interface MissingFolderProps {
  /** The whole list, and what its link says. */
  listPath: string;
  listLabel: string;
}

/** Stands where a link leads to a folder that is gone or closed to the reader. */
const MissingFolder: FC<MissingFolderProps> = ({ listPath, listLabel }) => {
  const { t } = useTranslation();

  return (
    <section className={EMPTY_LIST_STYLES.frame} data-testid="missing-folder">
      <span className={EMPTY_LIST_STYLES.tile}>
        <ArticleOpenFolder size={24} />
      </span>
      <h2 className={EMPTY_LIST_STYLES.title}>
        {t('message.folder-not-opened')}
      </h2>
      <p className={EMPTY_LIST_STYLES.description}>
        {t('message.folder-deleted-or-no-access')}
      </p>
      <div className={EMPTY_LIST_STYLES.actions}>
        <Link className={EMPTY_LIST_STYLES.action} to={listPath}>
          {listLabel}
        </Link>
      </div>
    </section>
  );
};

export default MissingFolder;
