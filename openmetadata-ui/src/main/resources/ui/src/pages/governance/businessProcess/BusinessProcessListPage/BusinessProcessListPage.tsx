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
import { Box, Card, Input, Typography } from '@openmetadata/ui-core-components';
import { isEmpty } from 'lodash';
import { ReactNode, useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { useDelete } from '../../../../components/common/atoms/actions/useDelete';
import { useListingData } from '../../../../components/common/atoms/compositions/useListingData';
import {
  CLIPPED_NAME_CLASS,
  renderDomainClassificationTagsCell,
  renderDomainOwnersCell,
} from '../../../../components/common/atoms/domain/ui/domainFieldRenderers';
import { useListSearchInput } from '../../../../components/common/atoms/navigation/useListSearchInput';
import { usePageHeader } from '../../../../components/common/atoms/navigation/usePageHeader';
import { useTitleAndCount } from '../../../../components/common/atoms/navigation/useTitleAndCount';
import NoDataPlaceholder from '../../../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import EntityListingTable from '../../../../components/common/EntityListingTable/EntityListingTable.component';
import { ColumnDef } from '../../../../components/common/EntityListingTable/EntityListingTable.interface';
import NextPrevious from '../../../../components/common/NextPrevious/NextPrevious';
import AddBusinessProcessModal from '../../../../components/governance/businessProcess/AddBusinessProcessModal/AddBusinessProcessModal';
import PageLayoutV1 from '../../../../components/PageLayoutV1/PageLayoutV1';
import { usePermissionProvider } from '../../../../context/PermissionProvider/PermissionProvider';
import { EntityType } from '../../../../enums/entity.enum';
import { SearchIndex } from '../../../../enums/search.enum';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import { useSavedPageSize } from '../../../../hooks/paging/useSavedPageSize';
import { SearchResponse } from '../../../../interface/search.interface';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getEntityDetailsPath } from '../../../../utils/RouterUtils';

const NO_COLUMNS: never[] = [];
const NO_FILTERS: string[] = [];

const transform = (response: SearchResponse<SearchIndex.BUSINESS_PROCESS>) =>
  response.hits.hits.map(({ _source }) => _source);

const BusinessProcessListPage = () => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { permissions } = usePermissionProvider();
  const [isAdding, setIsAdding] = useState(false);
  const { savedPageSize } = useSavedPageSize();

  const handleEntityClick = useCallback(
    ({ fullyQualifiedName, name }: BusinessProcess) =>
      navigate(
        getEntityDetailsPath(
          EntityType.BUSINESS_PROCESS,
          fullyQualifiedName ?? name
        )
      ),
    [navigate]
  );

  const listing = useListingData<BusinessProcess, SearchIndex.BUSINESS_PROCESS>(
    {
      columns: NO_COLUMNS,
      filterKeys: NO_FILTERS,
      onCustomEntityClick: handleEntityClick,
      pageSize: savedPageSize,
      searchIndex: SearchIndex.BUSINESS_PROCESS,
      transform,
    }
  );

  const canCreate = Boolean(permissions.businessProcess?.Create);
  const { pageHeader } = usePageHeader({
    titleKey: 'label.process-plural',
    descriptionMessageKey: 'message.business-process-description',
    createPermission: canCreate,
    addButtonLabelKey: 'label.add-process',
    addButtonTestId: 'add-business-process',
    onAddClick: () => setIsAdding(true),
  });
  const { titleAndCount } = useTitleAndCount({
    titleKey: 'label.process',
    count: listing.totalEntities,
    loading: listing.loading,
  });
  const { searchInputProps } = useListSearchInput({
    searchQuery: listing.urlState.searchQuery,
    onSearchChange: listing.handleSearchChange,
  });

  const selected = listing.entities.filter(({ id }) =>
    listing.selectedEntities.includes(id)
  );
  const { deleteIconButton, deleteModal } = useDelete({
    entityType: 'businessProcesses',
    entityLabel: t('label.process'),
    selectedEntities: selected,
    onDeleteComplete: () => {
      listing.clearSelection();
      listing.refetch();
    },
  });

  const columns: ColumnDef[] = [
    { id: 'name', label: t('label.process') },
    { id: 'owners', label: t('label.owner') },
    { id: 'tags', label: t('label.tag-plural') },
  ];

  const renderCell = (entity: BusinessProcess, columnId: string): ReactNode => {
    switch (columnId) {
      case 'owners':
        return renderDomainOwnersCell(entity, { showDashPlaceholder: true });
      case 'tags':
        return renderDomainClassificationTagsCell(entity);
      default:
        return (
          <Typography
            className={CLIPPED_NAME_CLASS}
            data-testid="entity-name"
            size="text-sm"
            weight="medium">
            {getEntityName(entity)}
          </Typography>
        );
    }
  };

  const isEmptyList = !listing.loading && isEmpty(listing.entities);

  return (
    <PageLayoutV1 pageTitle={t('label.process-plural')}>
      {pageHeader}
      <Card
        className="tw:mb-5 tw:flex tw:min-h-0 tw:flex-1 tw:flex-col"
        variant="elevated">
        <Box
          align="center"
          className="tw:px-6 tw:py-4 tw:border-b tw:border-secondary"
          gap={5}>
          {titleAndCount}
          <Input className="tw:max-w-86" {...searchInputProps} />
          <Box className="tw:ml-auto" />
          {deleteIconButton}
        </Box>
        {isEmptyList ? (
          <div
            className="tw:relative tw:min-h-70"
            data-testid="no-data-placeholder">
            <NoDataPlaceholder
              title={t('label.no-entity', {
                entity: t('label.process-plural'),
              })}
            />
          </div>
        ) : (
          <>
            <EntityListingTable
              ariaLabel={t('label.process-plural')}
              columns={columns}
              containerClassName="tw:min-h-0 tw:flex-1 tw:overflow-y-auto"
              entities={listing.entities}
              loading={listing.loading}
              renderCell={renderCell}
              selectedEntities={listing.selectedEntities}
              onEntityClick={handleEntityClick}
              onSelect={listing.handleSelect}
              onSelectAll={listing.handleSelectAll}
            />
            <Box
              className="tw:border-t tw:border-secondary tw:p-3"
              justify="center">
              <NextPrevious
                isNumberBased
                currentPage={listing.currentPage}
                pageSize={listing.pageSize}
                paging={{ total: listing.totalEntities }}
                pagingHandler={({ currentPage }) =>
                  listing.handlePageChange(currentPage)
                }
              />
            </Box>
          </>
        )}
      </Card>
      {deleteModal}
      {isAdding && (
        <AddBusinessProcessModal
          onClose={() => setIsAdding(false)}
          onCreated={(created) => {
            setIsAdding(false);
            handleEntityClick(created);
          }}
        />
      )}
    </PageLayoutV1>
  );
};

export default BusinessProcessListPage;
