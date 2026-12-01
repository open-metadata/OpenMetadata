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

/* eslint-disable openmetadata-imports/no-lower-layer-page-imports -- shared settings widget reused here */
import {
  ConfirmPopover,
  PaginationCardWithControls,
} from '@openmetadata/ui-core-components';
import { GlossaryTerm as GlossaryTermIcon } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { FC, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import CreatePlaceholder from '../../../../../../components/common/EmptyPlaceholder/CreatePlaceholder';
import NoSearchResultsPlaceholder from '../../../../../../components/common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import Searchbar from '../../../../../../components/common/SearchBarComponent/SearchBar.component';
import { LIST_PAGE_SIZE_OPTIONS } from '../../../../../../constants/constants';
import { RelationshipType } from '../../../../../../generated/entity/data/relationshipType';
import { usePageSizeState } from '../../../../../../hooks/paging/usePageSizeState';
import { useAnchoredConfirm } from '../../../../../../hooks/popover/useAnchoredConfirm';
import { filterRelationshipTypes } from '../../../../../../pages/GlossaryTermRelationSettings/RelationshipType.utils';
import RelationshipTypeTable from '../../../../../../pages/GlossaryTermRelationSettings/RelationshipTypeTable';
import { getRelationTypeUsageCounts } from '../../../../../../rest/glossaryAPI';
import {
  deleteRelationshipType,
  listRelationshipTypes,
} from '../../../../../../rest/ontologyAPI';
import { shouldShowPager } from '../../../../../../utils/PaginationUtils';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../../utils/ToastUtils';
import { GovernanceView } from './Governance.types';

const FETCH_PAGE_SIZE = 1000;
const fetchAll = async (): Promise<RelationshipType[]> => {
  const result: RelationshipType[] = [];
  let after: string | undefined;

  do {
    // eslint-disable-next-line openmetadata-imports/no-api-calls-in-iteration -- sequential page walk
    const response = await listRelationshipTypes({
      fields: 'owners,reviewers',
      limit: FETCH_PAGE_SIZE,
      ...(after ? { after } : {}),
    });
    result.push(...response.data);
    after = response.paging.after;
  } while (after);

  return result;
};

interface GovernanceGlossaryListProps {
  onNavigate: (view: GovernanceView) => void;
}

const GovernanceGlossaryList: FC<GovernanceGlossaryListProps> = ({
  onNavigate,
}) => {
  const { t } = useTranslation();
  const [isLoading, setIsLoading] = useState(false);
  const [items, setItems] = useState<RelationshipType[]>([]);
  const [usageCounts, setUsageCounts] = useState<Record<string, number>>({});
  const [currentPage, setCurrentPage] = useState(1);
  const [searchText, setSearchText] = useState('');
  const [pageSize, setPageSize] = usePageSizeState();
  const {
    target: deleteTarget,
    open: openDeleteConfirm,
    popoverProps,
  } = useAnchoredConfirm<RelationshipType>();

  const fetchData = useCallback(async () => {
    setIsLoading(true);
    try {
      const [fetchedItems, usageResponse] = await Promise.all([
        fetchAll(),
        getRelationTypeUsageCounts(),
      ]);
      setItems(fetchedItems);
      setUsageCounts(usageResponse);
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.entity-fetch-error', {
          entity: t('label.glossary-term-relation-plural'),
        })
      );
    } finally {
      setIsLoading(false);
    }
  }, [t]);

  useEffect(() => {
    void fetchData();
  }, [fetchData]);

  const filteredItems = useMemo(
    () => filterRelationshipTypes(items, searchText),
    [items, searchText]
  );

  const visibleItems = useMemo(() => {
    const start = (currentPage - 1) * pageSize;

    return filteredItems.slice(start, start + pageSize);
  }, [currentPage, pageSize, filteredItems]);

  const totalPages = Math.max(Math.ceil(filteredItems.length / pageSize), 1);

  const handleSearch = useCallback((text: string) => {
    setSearchText(text);
    setCurrentPage(1);
  }, []);

  /** Resolves `false` when the delete failed, keeping the confirmation open. */
  const handleDelete = async (relationshipType: RelationshipType) => {
    try {
      await deleteRelationshipType(relationshipType.id, true);
      const updated = items.filter((item) => item.id !== relationshipType.id);
      setItems(updated);
      const remaining = filterRelationshipTypes(updated, searchText).length;
      setCurrentPage((p) =>
        Math.min(p, Math.max(Math.ceil(remaining / pageSize), 1))
      );
      showSuccessToast(
        t('server.entity-deleted-success', { entity: t('label.relation-type') })
      );

      return true;
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.delete-entity-error', { entity: t('label.relation-type') })
      );

      return false;
    }
  };

  const renderContent = () => {
    if (isLoading) {
      return (
        <div className="tw:py-8 tw:text-center tw:text-sm tw:text-tertiary">
          {t('label.loading')}
        </div>
      );
    }

    if (items.length === 0) {
      return (
        <div className="tw:relative tw:min-h-90">
          <CreatePlaceholder
            data-testid="glossary-relations-empty"
            description={t('message.no-glossary-term-relation-yet-description')}
            icon={<GlossaryTermIcon className="tw:text-fg-brand-primary" />}
            title={t('message.no-glossary-term-relation-yet')}
          />
        </div>
      );
    }

    if (filteredItems.length === 0) {
      return (
        <div className="tw:relative tw:min-h-60">
          <NoSearchResultsPlaceholder />
        </div>
      );
    }

    return (
      <div className="tw:pt-0.25">
        <RelationshipTypeTable
          isAdminUser
          relationshipTypes={visibleItems}
          usageCounts={usageCounts}
          variant="muted"
          onDelete={openDeleteConfirm}
          onEdit={(item) =>
            onNavigate({ type: 'glossary-edit', name: item.name })
          }
        />
        {deleteTarget && (
          <ConfirmPopover
            {...popoverProps}
            data-testid="delete-relation-type-popover"
            description={t('message.delete-entity-permanently', {
              entityType: t('label.relation-type'),
            })}
            title={t('label.delete-entity', {
              entity: deleteTarget.displayName || deleteTarget.name,
            })}
            onConfirm={() => handleDelete(deleteTarget)}
          />
        )}
        {shouldShowPager(filteredItems) ? (
          <PaginationCardWithControls
            page={currentPage}
            pageSize={pageSize}
            pageSizeOptions={LIST_PAGE_SIZE_OPTIONS}
            total={totalPages}
            onPageChange={setCurrentPage}
            onPageSizeChange={(next) => {
              setPageSize(next);
              setCurrentPage(1);
            }}
          />
        ) : null}
      </div>
    );
  };

  return (
    <div className="tw:flex tw:flex-col tw:gap-4 tw:p-8 tw:pt-0">
      {items.length > 0 ? (
        <Searchbar
          removeMargin
          showClearSearch
          containerClassName="tw:w-full tw:max-w-86"
          placeholder={t('label.search-entity', {
            entity: t('label.glossary-term-relation-plural'),
          })}
          searchBarDataTestId="relation-type-search"
          searchValue={searchText}
          typingInterval={300}
          onSearch={handleSearch}
        />
      ) : null}
      {renderContent()}
    </div>
  );
};

export default GovernanceGlossaryList;
