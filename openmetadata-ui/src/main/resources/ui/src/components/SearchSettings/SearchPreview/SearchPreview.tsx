/*
 *  Copyright 2025 Collate.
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
  Input,
  Toggle,
  Typography,
} from '@openmetadata/ui-core-components';
import { Search } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { debounce } from 'lodash';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ENTITY_PATH } from '../../../constants/constants';
import { ENTITY_PATH_TO_SEARCH_INDEX } from '../../../constants/SearchSettings.constant';
import { SearchIndex } from '../../../enums/search.enum';
import { SearchSettings } from '../../../generated/api/search/previewSearchRequest';
import { usePaging } from '../../../hooks/paging/usePaging';
import { searchPreview } from '../../../rest/searchAPI';
import { showErrorToast } from '../../../utils/ToastUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import NoDataPlaceholder from '../../common/EmptyPlaceholder/NoDataPlaceholder';
import Loader from '../../common/Loader/Loader';
import NextPrevious from '../../common/NextPrevious/NextPrevious';
import { PagingHandlerParams } from '../../common/NextPrevious/NextPrevious.interface';
import ExploreSearchCard from '../../ExploreV1/ExploreSearchCard/ExploreSearchCard';
import { SearchedDataProps } from '../../SearchedData/SearchedData.interface';
interface SearchPreviewProps {
  searchConfig: SearchSettings;
  handleRestoreDefaults: () => void;
  handleSaveChanges: () => void;
  isSaving: boolean;
  disabledSave: boolean;
}

const SearchPreview = ({
  searchConfig,
  handleRestoreDefaults,
  handleSaveChanges,
  isSaving,
  disabledSave,
}: SearchPreviewProps) => {
  const { t } = useTranslation();
  const { fqn } = useRequiredParams<{ fqn: keyof typeof ENTITY_PATH }>();
  const [isLoading, setIsLoading] = useState(true);
  const [data, setData] = useState<SearchedDataProps['data']>([]);
  const [searchValue, setSearchValue] = useState<string>('');
  const [showRankingDetails, setShowRankingDetails] = useState(false);
  const latestRequestId = useRef(0);
  const {
    currentPage,
    pageSize,
    paging,
    handlePageChange,
    handlePageSizeChange,
    handlePagingChange,
    showPagination,
  } = usePaging();

  const entityType = useMemo(() => {
    const entityKey = ENTITY_PATH[fqn as keyof typeof ENTITY_PATH];

    return ENTITY_PATH_TO_SEARCH_INDEX[entityKey];
  }, [fqn]);

  const fetchAssets = useCallback(
    async ({
      page = currentPage,
      searchTerm = searchValue,
    }: { page?: number; searchTerm?: string } = {}) => {
      if (searchConfig && Object.keys(searchConfig).length > 0) {
        const requestId = latestRequestId.current + 1;
        latestRequestId.current = requestId;
        try {
          setIsLoading(true);
          const res = await searchPreview({
            from: (page - 1) * pageSize,
            size: pageSize,
            index: entityType as SearchIndex,
            query: searchTerm,
            queryFilter: '',
            explain: showRankingDetails,
            searchSettings: searchConfig,
          });

          // Ignore responses from superseded requests so a slow, stale response
          // can never overwrite the latest preview.
          if (requestId !== latestRequestId.current) {
            return;
          }

          const hits = res.hits.hits as unknown as SearchedDataProps['data'];
          const totalCount = res?.hits?.total.value ?? 0;

          handlePagingChange({ total: totalCount });
          setData(hits);
        } catch (error) {
          if (requestId === latestRequestId.current) {
            showErrorToast(error as AxiosError);
          }
        } finally {
          if (requestId === latestRequestId.current) {
            setIsLoading(false);
          }
        }
      }
    },
    [
      currentPage,
      pageSize,
      searchConfig,
      entityType,
      handlePagingChange,
      showRankingDetails,
    ]
  );

  const renderSearchResults = () => {
    if (isLoading) {
      return <Loader />;
    }

    if (data.length === 0) {
      return (
        <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
          <NoDataPlaceholder data-testid="no-data-placeholder" />
        </div>
      );
    }

    return (
      <>
        {data.map(
          ({
            _score,
            _source,
            _id = '',
            highlight,
            _explanation,
            matched_queries,
          }) => (
            <ExploreSearchCard
              showEntityIcon
              className="search-card tw:mb-3"
              classNameForBreadcrumb="breadcrumb-width tw:max-w-100"
              data-testid="searched-data-card"
              highlight={highlight}
              id={_id}
              key={_source.fullyQualifiedName}
              matchedQueries={showRankingDetails ? matched_queries : undefined}
              score={showRankingDetails ? _score : undefined}
              scoreExplanation={showRankingDetails ? _explanation : undefined}
              showTags={false}
              source={_source}
            />
          )
        )}
        {showPagination && (
          <NextPrevious
            isNumberBased
            currentPage={currentPage}
            pageSize={pageSize}
            paging={paging}
            pagingHandler={({ currentPage }: PagingHandlerParams) =>
              handlePageChange(currentPage)
            }
            onShowSizeChange={handlePageSizeChange}
          />
        )}
      </>
    );
  };

  const searchResults = renderSearchResults();

  const debouncedSearch = useMemo(
    () =>
      debounce((searchTerm: string) => {
        if (searchConfig && Object.keys(searchConfig).length > 0) {
          fetchAssets({ searchTerm });
        }
      }, 1000),
    [fetchAssets]
  );

  useEffect(() => {
    return () => {
      debouncedSearch.cancel();
    };
  }, [debouncedSearch]);

  const handleSearch = (value: string) => {
    setSearchValue(value);
    debouncedSearch(value);
  };

  useEffect(() => {
    if (searchConfig && Object.keys(searchConfig).length > 0) {
      fetchAssets({ searchTerm: searchValue, page: currentPage });
    }
  }, [searchConfig, currentPage, showRankingDetails]);

  return (
    <div className="search-preview tw:flex tw:min-h-0 tw:flex-1 tw:flex-col">
      <Box
        className="layout-row d-flex justify-between items-center m-b-sm search-preview-header tw:gap-3"
        wrap="wrap">
        <Box className="layout-column tw:block">
          <Typography
            className="header-title"
            data-testid="search-preview"
            size="text-md"
            weight="semibold">
            {t('label.preview')}
          </Typography>
        </Box>
        <Box className="layout-column search-preview-actions tw:flex tw:flex-wrap tw:items-center tw:justify-end tw:gap-3">
          <span className="ranking-details-control tw:inline-flex tw:items-center tw:gap-2 tw:whitespace-nowrap">
            <Typography>{t('label.ranking-detail-plural')}</Typography>
            <Toggle
              aria-label={t('label.ranking-detail-plural')}
              data-testid="ranking-details-switch"
              isSelected={showRankingDetails}
              onChange={setShowRankingDetails}
            />
          </span>
          <Button
            color="secondary"
            data-testid="restore-defaults-btn"
            onClick={handleRestoreDefaults}>
            {t('label.restore-default-plural')}
          </Button>
          <Button
            color="secondary"
            data-testid="save-btn"
            isDisabled={disabledSave}
            isLoading={isSaving}
            onClick={handleSaveChanges}>
            {t('label.save')}
          </Button>
        </Box>
      </Box>

      <Input
        aria-label={t('message.search-for-data-assets-placeholder')}
        autoComplete="off"
        icon={Search}
        inputDataTestId="searchbar"
        placeholder={t('message.search-for-data-assets-placeholder')}
        value={searchValue}
        onChange={handleSearch}
      />
      <div className="search-results-container tw:mt-3 tw:flex-1 tw:overflow-y-auto tw:py-2">
        {searchResults}
      </div>
    </div>
  );
};

export default SearchPreview;
