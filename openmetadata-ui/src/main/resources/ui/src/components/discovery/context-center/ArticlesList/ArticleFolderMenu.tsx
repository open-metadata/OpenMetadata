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
import { Dropdown, Typography } from '@openmetadata/ui-core-components';
import { FC, UIEvent } from 'react';
import { useTranslation } from 'react-i18next';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { useArticleFolders } from './useArticleFolders';

const TOP_LEVEL = 'top-level';
const SET_DOMAIN = 'set-domain';
const LOAD_MORE_WITHIN_PX = 80;

interface ArticleFolderMenuProps {
  /** Nothing is given for the top level, outside every folder. */
  onPick: (folder?: KnowledgePage) => void;
  onSetDomain: () => void;
  canSetDomain: boolean;
}

/** Where articles can go: into a domain, or into one of the folders a person can see. */
const ArticleFolderMenu: FC<ArticleFolderMenuProps> = ({
  canSetDomain,
  onPick,
  onSetDomain,
}) => {
  const { t } = useTranslation();
  const { folders, isLoading, loadMore } = useArticleFolders();

  const handleScroll = ({ currentTarget }: UIEvent<HTMLElement>) => {
    const { clientHeight, scrollHeight, scrollTop } = currentTarget;
    if (scrollHeight - scrollTop - clientHeight < LOAD_MORE_WITHIN_PX) {
      loadMore();
    }
  };

  return (
    <div className="tw:max-h-60 tw:overflow-y-auto" onScroll={handleScroll}>
      <Dropdown.Menu
        aria-label={t('label.set-domain-or-folder')}
        selectionMode="none"
        onAction={(key) =>
          key === SET_DOMAIN
            ? onSetDomain()
            : onPick(folders.find(({ id }) => id === key))
        }>
        {[
          <Dropdown.Item
            id={SET_DOMAIN}
            isDisabled={!canSetDomain}
            key={SET_DOMAIN}
            label={t('label.set-domain')}
          />,
          <Dropdown.Separator key="separator" />,
          <Dropdown.Item
            id={TOP_LEVEL}
            key={TOP_LEVEL}
            label={t('label.article-plural')}
          />,
          ...folders.map((folder) => (
            <Dropdown.Item
              id={folder.id}
              key={folder.id}
              label={getEntityName(folder)}
            />
          )),
        ]}
      </Dropdown.Menu>
      {isLoading && (
        <Typography
          as="p"
          className="tw:px-3 tw:py-2"
          color="quaternary"
          size="text-xs">
          {t('label.loading')}
        </Typography>
      )}
    </div>
  );
};

export default ArticleFolderMenu;
