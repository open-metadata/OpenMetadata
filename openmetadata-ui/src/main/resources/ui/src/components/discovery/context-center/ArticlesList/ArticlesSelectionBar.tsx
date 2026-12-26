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
import { Dropdown } from '@openmetadata/ui-core-components';
import {
  ArticleAdd,
  ArticleArchived,
  ArticleMove,
} from '@openmetadata/ui-core-components/icons';
import { FC, useMemo, useState } from 'react';
import { Button as AriaButton } from 'react-aria-components';
import { useTranslation } from 'react-i18next';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { Operation } from '../../../../generated/entity/policies/policy';
import { EntityReference } from '../../../../generated/entity/type';
import { TagLabel } from '../../../../generated/type/tagLabel';
import { useBulkEntityPermissions } from '../../../../hooks/useEntityPermissions/useBulkEntityPermissions';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { ARTICLE_BUTTON } from '../ArticlePage/ArticlePage.styles';
import AddTagsModal from './AddTagsModal';
import ArticleFolderMenu from './ArticleFolderMenu';
import { ARTICLES_LIST_STYLES } from './ArticlesList.styles';
import SetDomainModal from './SetDomainModal';
import { useArticleArchive } from './useArticleArchive';
import { useArticleBulkActions } from './useArticleBulkActions';

interface ArticlesSelectionBarProps {
  folderFqn?: string;
  /** What the list shows, selected or not. */
  listed: KnowledgePage[];
  selected: KnowledgePage[];
  onClear: () => void;
  onChanged: (removedIds: string[], returnedIds?: string[]) => void;
}

/** What can be done to the selected articles, as far as the person may change every one of them. */
const ArticlesSelectionBar: FC<ArticlesSelectionBarProps> = ({
  folderFqn,
  listed,
  selected,
  onClear,
  onChanged,
}) => {
  const { t } = useTranslation();
  const [isTagging, setIsTagging] = useState(false);
  const [isSettingDomain, setIsSettingDomain] = useState(false);
  const fqns = useMemo(
    () => selected.map(({ fullyQualifiedName }) => fullyQualifiedName),
    [selected]
  );
  const { flagsByFqn } = useBulkEntityPermissions(
    ResourceEntity.KNOWLEDGE_PAGE,
    fqns
  );
  const { addTags, isApplying, move, setDomain } = useArticleBulkActions({
    folderFqn,
    selected,
    onChanged,
  });
  const { archive, isApplying: isArchiving } = useArticleArchive(
    listed,
    onChanged
  );
  const isBusy = isApplying || isArchiving;
  const canDelete = fqns.every((fqn) => flagsByFqn[fqn]?.canDelete);
  const canMove = fqns.every((fqn) => flagsByFqn[fqn]?.canEditAll);
  const canSetDomain = fqns.every((fqn) =>
    flagsByFqn[fqn]?.can(Operation.EditDomains)
  );
  const canTag = fqns.every((fqn) => flagsByFqn[fqn]?.canEditTags);

  const handleAddTags = (tags: TagLabel[]) => {
    setIsTagging(false);
    void addTags(tags);
  };

  const handleSetDomain = (domain: EntityReference) => {
    setIsSettingDomain(false);
    void setDomain(domain);
  };

  return (
    <div
      className={ARTICLES_LIST_STYLES.selection}
      data-testid="articles-selection-bar">
      <output className="tw:font-medium">
        {selected.length} {t('label.selected-lowercase')}
      </output>
      <span className="tw:flex-1" />
      <Dropdown.Root>
        <AriaButton
          className={ARTICLE_BUTTON.quietSmall}
          data-testid="bulk-move-articles"
          isDisabled={!canMove || isBusy}>
          <ArticleMove size={15} />
          {t('label.set-domain-or-folder')}
        </AriaButton>
        <Dropdown.Popover className="tw:w-60" placement="bottom end">
          <ArticleFolderMenu
            canSetDomain={canSetDomain}
            onPick={(folder) => void move(folder)}
            onSetDomain={() => setIsSettingDomain(true)}
          />
        </Dropdown.Popover>
      </Dropdown.Root>
      <button
        className={ARTICLE_BUTTON.quietSmall}
        data-testid="bulk-tag-articles"
        disabled={!canTag || isBusy}
        type="button"
        onClick={() => setIsTagging(true)}>
        <ArticleAdd size={15} />
        {t('label.add-entity', { entity: t('label.tag-lowercase') })}
      </button>
      <button
        className={ARTICLE_BUTTON.quietSmall}
        data-testid="bulk-archive-articles"
        disabled={!canDelete || isBusy}
        type="button"
        onClick={() => void archive(selected, canMove)}>
        <ArticleArchived size={15} />
        {t('label.archive')}
      </button>
      <button
        className={ARTICLE_BUTTON.quietSmall}
        type="button"
        onClick={onClear}>
        {t('label.clear')}
      </button>
      {isTagging && (
        <AddTagsModal
          onAdd={handleAddTags}
          onClose={() => setIsTagging(false)}
        />
      )}
      {isSettingDomain && (
        <SetDomainModal
          onClose={() => setIsSettingDomain(false)}
          onSet={handleSetDomain}
        />
      )}
    </div>
  );
};

export default ArticlesSelectionBar;
