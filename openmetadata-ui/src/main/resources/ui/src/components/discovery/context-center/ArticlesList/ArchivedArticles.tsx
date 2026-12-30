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
  Card,
  Checkbox,
  Input,
  PaginationCardWithControls,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Restore,
  Search,
  Trash01,
} from '@openmetadata/ui-core-components/icons';
import { FC, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { LIST_PAGE_SIZE_OPTIONS } from '../../../../constants/constants';
import { DEFAULT_ARTICLE_SORT_OPTION } from '../../../../constants/ContextCenter.constants';
import { useDebouncedValue } from '../../../../hooks/common/useDebouncedValue';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import DeleteModal from '../../../common/DeleteModal/DeleteModal';
import {
  KnowledgePageListErrorState,
  KnowledgePageListSkeleton,
} from '../../../KnowledgeCenter/KnowledgePageListComponent/KnowledgePageListStates';
import { useGlobalSearchStore } from '../../../platform/ai-shell/GlobalSearch/useGlobalSearchStore';
import EmptyList from '../EmptyList/EmptyList';
import ArchivedArticleRow from './ArchivedArticleRow';
import { useArticleArchive } from './useArticleArchive';
import { useArticleSelection } from './useArticleSelection';
import { useArticlesList } from './useArticlesList';

const SEARCH_DEBOUNCE_MS = 300;

interface ArchivedArticlesProps {
  canDelete: boolean;
  canRestore: boolean;
}

/** Deleted articles, newest first, to restore or to delete for good. */
const ArchivedArticles: FC<ArchivedArticlesProps> = ({
  canDelete,
  canRestore,
}) => {
  const { t } = useTranslation();
  const [searchText, setSearchText] = useState('');
  const [toDelete, setToDelete] = useState<KnowledgePage[]>([]);
  const debouncedSearchText = useDebouncedValue(
    searchText.trim(),
    SEARCH_DEBOUNCE_MS
  );
  const openSearch = useGlobalSearchStore((state) => state.openSearch);
  const list = useArticlesList({
    isArchived: true,
    searchText: debouncedSearchText,
    sort: DEFAULT_ARTICLE_SORT_OPTION,
  });
  const { articles, page, total } = list;
  const selection = useArticleSelection(articles);
  const { selected } = selection;
  const archive = useArticleArchive(articles, (removedIds) => {
    selection.clear();
    setToDelete([]);
    void list.reload(removedIds);
  });

  if (list.isEmpty) {
    return <EmptyList kind="archive" />;
  }

  const renderRows = () => {
    let rows = (
      <Card className="tw:flex tw:flex-col tw:overflow-hidden">
        {articles.map((article) => (
          <ArchivedArticleRow
            article={article}
            canDelete={canDelete}
            canRestore={canRestore}
            isBusy={archive.isApplying}
            isSelected={selection.selectedIds.has(article.id)}
            key={article.id}
            onDelete={() => setToDelete([article])}
            onRestore={() => void archive.restore([article])}
            onToggle={() => selection.toggle(article.id)}
          />
        ))}
      </Card>
    );
    if (list.isLoading) {
      rows = <KnowledgePageListSkeleton />;
    } else if (list.hasFailed) {
      rows = (
        <KnowledgePageListErrorState
          onReload={() => void list.onPageChange(page)}
        />
      );
    } else if (articles.length === 0) {
      rows = (
        <EmptyList
          actions={{
            clearSearch: () => setSearchText(''),
            searchEverything: () => openSearch('all', debouncedSearchText),
          }}
          kind="archive"
          searchText={debouncedSearchText}
        />
      );
    }

    return rows;
  };

  return (
    <Box
      className="tw:min-h-0 tw:flex-1"
      data-testid="archived-articles"
      direction="col">
      <Box align="center" className="tw:mb-3 tw:min-h-10" gap={2}>
        {selected.length > 0 ? (
          <>
            <Checkbox
              isSelected
              aria-label={t('label.clear')}
              onChange={selection.clear}
            />
            <Typography
              as="span"
              className="tw:flex-1"
              size="text-sm"
              weight="semibold">
              {selected.length} {t('label.selected-lowercase')}
            </Typography>
            <Button
              color="secondary"
              data-testid="bulk-restore-articles"
              iconLeading={Restore}
              isDisabled={!canRestore || archive.isApplying}
              size="sm"
              onClick={() => void archive.restore(selected)}>
              {t('label.restore')}
            </Button>
            <Button
              color="secondary-destructive"
              data-testid="bulk-delete-forever"
              iconLeading={Trash01}
              isDisabled={!canDelete || archive.isApplying}
              size="sm"
              onClick={() => setToDelete(selected)}>
              {t('label.delete-forever')}
            </Button>
          </>
        ) : (
          <Input
            aria-label={t('label.search-archive')}
            autoComplete="off"
            className="tw:max-w-80"
            data-testid="search-archive"
            icon={Search}
            placeholder={t('label.search-archive')}
            value={searchText}
            onChange={setSearchText}
          />
        )}
      </Box>
      <div className="tw:relative tw:min-h-0 tw:flex-1 tw:overflow-auto tw:py-0.5">
        {renderRows()}
      </div>
      {total > 0 ? (
        <div className="tw:shrink-0 tw:pt-3">
          <PaginationCardWithControls
            page={page}
            pageSize={list.pageSize}
            pageSizeOptions={LIST_PAGE_SIZE_OPTIONS}
            total={Math.max(1, list.totalPages)}
            onPageChange={(next) => void list.onPageChange(next)}
            onPageSizeChange={list.onPageSizeChange}
          />
        </div>
      ) : null}
      <DeleteModal
        entityTitle={t('label.article-with-count-forever', {
          count: toDelete.length,
        })}
        isDeleting={archive.isApplying}
        message={t('message.this-can-not-be-undone')}
        open={toDelete.length > 0}
        onCancel={() => setToDelete([])}
        onDelete={() => void archive.deleteForever(toDelete)}
      />
    </Box>
  );
};

export default ArchivedArticles;
