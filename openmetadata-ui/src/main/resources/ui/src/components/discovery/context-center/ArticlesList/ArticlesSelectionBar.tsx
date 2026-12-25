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
  Dropdown,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Documents,
  Tag01,
  Trash01,
} from '@openmetadata/ui-core-components/icons';
import { FC, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { TagLabel } from '../../../../generated/type/tagLabel';
import { useBulkEntityPermissions } from '../../../../hooks/useEntityPermissions/useBulkEntityPermissions';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import DeleteModal from '../../../common/DeleteModal/DeleteModal';
import AddTagsModal from './AddTagsModal';
import ArticleFolderMenu from './ArticleFolderMenu';
import { useArticleArchive } from './useArticleArchive';
import { useArticleBulkActions } from './useArticleBulkActions';

interface ArticlesSelectionBarProps {
  folderId?: string;
  selected: KnowledgePage[];
  onClear: () => void;
  onChanged: (removedIds: string[], returnedIds?: string[]) => void;
}

/** What can be done to the selected articles, as far as the person may change every one of them. */
const ArticlesSelectionBar: FC<ArticlesSelectionBarProps> = ({
  folderId,
  selected,
  onClear,
  onChanged,
}) => {
  const { t } = useTranslation();
  const [isTagging, setIsTagging] = useState(false);
  const [isDeleting, setIsDeleting] = useState(false);
  const fqns = useMemo(
    () => selected.map(({ fullyQualifiedName }) => fullyQualifiedName),
    [selected]
  );
  const { flagsByFqn } = useBulkEntityPermissions(
    ResourceEntity.KNOWLEDGE_PAGE,
    fqns
  );
  const { addTags, isApplying, move } = useArticleBulkActions({
    folderId,
    selected,
    onChanged,
  });
  const { archive, isApplying: isArchiving } = useArticleArchive(onChanged);
  const isBusy = isApplying || isArchiving;
  const canDelete = fqns.every((fqn) => flagsByFqn[fqn]?.canDelete);
  const canMove = fqns.every((fqn) => flagsByFqn[fqn]?.canEditAll);
  const canTag = fqns.every((fqn) => flagsByFqn[fqn]?.canEditTags);

  const handleAddTags = (tags: TagLabel[]) => {
    setIsTagging(false);
    void addTags(tags);
  };

  return (
    <Box
      align="center"
      className="tw:mb-3 tw:rounded-xl tw:border tw:border-brand-subtle tw:bg-brand-primary tw:px-4 tw:py-2"
      data-testid="articles-selection-bar"
      gap={2}>
      <Typography
        as="span"
        className="tw:text-brand-secondary"
        size="text-sm"
        weight="semibold">
        {selected.length} {t('label.selected-lowercase')}
      </Typography>
      <Button color="tertiary" size="sm" onClick={onClear}>
        {t('label.clear')}
      </Button>
      <span className="tw:flex-1" />
      <Dropdown.Root>
        <Button
          color="tertiary"
          data-testid="bulk-move-articles"
          iconLeading={Documents}
          isDisabled={!canMove || isBusy}
          size="sm">
          {t('label.move')}
        </Button>
        <Dropdown.Popover className="tw:w-60" placement="bottom end">
          <ArticleFolderMenu onPick={(folder) => void move(folder)} />
        </Dropdown.Popover>
      </Dropdown.Root>
      <Button
        color="tertiary"
        data-testid="bulk-tag-articles"
        iconLeading={Tag01}
        isDisabled={!canTag || isBusy}
        size="sm"
        onClick={() => setIsTagging(true)}>
        {t('label.add-entity', { entity: t('label.tag-plural') })}
      </Button>
      <Button
        color="tertiary"
        data-testid="bulk-delete-articles"
        iconLeading={Trash01}
        isDisabled={!canDelete || isBusy}
        size="sm"
        onClick={() => setIsDeleting(true)}>
        {t('label.delete')}
      </Button>
      <DeleteModal
        entityTitle={t('label.article-with-count', { count: selected.length })}
        isDeleting={isArchiving}
        message={t('message.delete-articles-move-to-archive')}
        open={isDeleting}
        onCancel={() => setIsDeleting(false)}
        onDelete={() => void archive(selected)}
      />
      {isTagging && (
        <AddTagsModal
          onAdd={handleAddTags}
          onClose={() => setIsTagging(false)}
        />
      )}
    </Box>
  );
};

export default ArticlesSelectionBar;
