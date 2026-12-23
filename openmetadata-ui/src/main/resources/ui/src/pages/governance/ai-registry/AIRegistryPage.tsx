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
  Badge,
  Box,
  Button,
  Card,
  Dropdown,
  PageLayout,
  PaginationCardWithControls,
} from '@openmetadata/ui-core-components';
import { ChevronDown, CpuChip01 } from '@openmetadata/ui-core-components/icons';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate, useSearchParams } from 'react-router-dom';
import DocumentTitle from '../../../components/common/DocumentTitle/DocumentTitle';
import NoDataPlaceholder from '../../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import NoFilteredResultsPlaceholder from '../../../components/common/EmptyPlaceholder/NoFilteredResultsPlaceholder';
import SomethingWentWrongPlaceholder from '../../../components/common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import HeaderBreadcrumb from '../../../components/common/HeaderBreadcrumb/HeaderBreadcrumb.component';
import Loader from '../../../components/common/Loader/Loader';
import Searchbar from '../../../components/common/SearchBarComponent/SearchBar.component';
import RegistryAssetForm from '../../../components/governance/ai-registry/RegistryAssetForm';
import { ROUTES } from '../../../constants/constants';
import { useRegistryCreateTypes } from '../../../hooks/governance/useRegistryCreateTypes';
import { useIsAiMode } from '../../../hooks/useAppMode';
import { useDomainStore } from '../../../hooks/useDomainStore';
import type { RegistryAssetType } from '../../../rest/aiRegistryAPI';
import { getAIRegistryDetailPath } from '../../../utils/RouterUtils';
import RegistryFilterBar from './RegistryFilterBar';
import {
  REGISTRY_ADD_OPTIONS,
  REGISTRY_PAGE_SIZE,
  REGISTRY_TYPE_STYLES,
} from './RegistryPresentation.constants';
import RegistryResults from './RegistryResults';

import {
  readRegistryFilters,
  registryPageNumber,
  registrySort,
  registryView,
} from './RegistryBrowse.utils';
import { fetchRegistryPage } from './RegistrySearch.utils';

export default function AIRegistryPage() {
  const { t } = useTranslation();
  const [params, setParams] = useSearchParams();
  const navigate = useNavigate();
  const isAiMode = useIsAiMode();
  const queryClient = useQueryClient();
  const activeDomain = useDomainStore((state) => state.activeDomain);
  const createTypes = useRegistryCreateTypes();
  const [registering, setRegistering] = useState<RegistryAssetType | 'agent'>();
  const filters = readRegistryFilters(params);
  const page = registryPageNumber(params.get('page'));
  const view = registryView(params.get('view'));
  const sort = registrySort(params.get('sort'));
  const search = params.get('q') ?? '';
  const setParam = (key: string, value?: string | string[]) => {
    setParams(
      (current) => {
        const next = new URLSearchParams(current);
        next.delete(key);
        [value ?? []].flat().forEach((item) => item && next.append(key, item));
        if (key !== 'page' && key !== 'view' && key !== 'sort') {
          next.delete('page');
        }

        return next;
      },
      { replace: key === 'q' }
    );
  };
  const filtered = Boolean(
    search || Object.values(filters).some((values) => values?.length)
  );
  const clear = () => setParams(view === 'table' ? {} : { view });
  const result = useQuery({
    queryKey: ['ai-registry-list', activeDomain, search, filters, page, sort],
    queryFn: ({ signal }) =>
      fetchRegistryPage(filters, search, page, sort, signal),
  });
  const title = t('label.ai-registry');
  const total = result.data?.total;
  const rows = result.data?.rows;
  const renderResults = () => {
    if (result.isLoading) {
      return <Loader />;
    }
    if (result.isError) {
      return (
        <Box className="tw:relative tw:min-h-80">
          <SomethingWentWrongPlaceholder
            onReload={() => void result.refetch()}
          />
        </Box>
      );
    }
    if (rows?.length) {
      return <RegistryResults rows={rows} view={view} />;
    }

    return (
      <Box className="tw:relative tw:min-h-80">
        {filtered ? (
          <NoFilteredResultsPlaceholder onClearFilters={clear} />
        ) : (
          <NoDataPlaceholder />
        )}
      </Box>
    );
  };

  const registrationForm = registering && (
    <RegistryAssetForm
      type={registering}
      onClose={() => setRegistering(undefined)}
      onSaved={(type, asset) => {
        setRegistering(undefined);
        void queryClient.invalidateQueries({
          queryKey: ['ai-registry-list'],
        });
        navigate(
          getAIRegistryDetailPath(type, asset.fullyQualifiedName ?? asset.name)
        );
      }}
    />
  );
  const searchBar = (
    <Searchbar
      removeMargin
      containerClassName="tw:w-full tw:min-w-0 tw:sm:w-85! tw:[&_[role=group]]:shadow-none"
      placeholder={t('label.search-entity', {
        entity: t('label.asset-plural'),
      })}
      searchValue={search}
      typingInterval={250}
      onSearch={(value) => setParam('q', value)}
    />
  );
  const addOptions = REGISTRY_ADD_OPTIONS.filter(({ type }) =>
    createTypes.includes(type === 'agent' ? 'aiApplication' : type)
  );
  const addButton = addOptions.length > 0 && (
    <Dropdown.Root>
      <Button color="primary" iconTrailing={ChevronDown} size="md">
        {t('label.add')}
      </Button>
      <Dropdown.Popover className="tw:w-auto">
        <Dropdown.Menu
          aria-label={t('label.register-ai-asset')}
          selectionMode="none"
          onAction={(key) =>
            setRegistering(key as RegistryAssetType | 'agent')
          }>
          {addOptions.map(({ type, labelKey }) => (
            <Dropdown.Item
              icon={REGISTRY_TYPE_STYLES[type].icon}
              id={type}
              key={type}
              label={t(labelKey)}
            />
          ))}
        </Dropdown.Menu>
      </Dropdown.Popover>
    </Dropdown.Root>
  );
  const filterBar = (
    <RegistryFilterBar
      filtered={filtered}
      filters={filters}
      leading={
        isAiMode ? undefined : (
          <>
            {searchBar}
            {addButton}
          </>
        )
      }
      sort={sort}
      total={total}
      view={view}
      onClear={clear}
      onFilterChange={setParam}
    />
  );
  const results = (
    <>
      {renderResults()}
      {total !== undefined && (page > 1 || total > REGISTRY_PAGE_SIZE) && (
        <PaginationCardWithControls
          className="tw:shrink-0 tw:bg-surface"
          page={page}
          pageSize={REGISTRY_PAGE_SIZE}
          total={Math.max(page, Math.ceil(total / REGISTRY_PAGE_SIZE))}
          onPageChange={(next) => setParam('page', String(next))}
        />
      )}
    </>
  );

  // Classic takes its registry title and asset search from the NavBar's
  // registry top bar; AI mode titles the page on the shell's own canvas and
  // keeps the toolbar and results together on one surface card.
  return isAiMode ? (
    <PageLayout>
      <DocumentTitle title={title} />
      <PageLayout.PageHeader
        actions={
          <Box align="center" gap={3}>
            {searchBar}
            {addButton}
          </Box>
        }
        badge={
          <Badge color="brand" size="sm" type="color">
            {t('label.beta')}
          </Badge>
        }
        breadcrumb={
          <HeaderBreadcrumb
            noMargin
            items={[
              {
                label: null,
                ariaLabel: title,
                icon: CpuChip01,
                href: ROUTES.AI_REGISTRY,
              },
              { label: title },
            ]}
            showHome={false}
          />
        }
        className="tw:mb-2"
        subtitle={t('message.ai-registry-subtitle')}
        title={title}
        variant="gradient"
      />
      <PageLayout.Content>
        <Card className="tw:flex tw:min-h-full tw:flex-col">
          {filterBar}
          {results}
        </Card>
      </PageLayout.Content>
      {registrationForm}
    </PageLayout>
  ) : (
    <PageLayout className="tw:p-0!">
      <DocumentTitle title={title} />
      <PageLayout.Header>{filterBar}</PageLayout.Header>
      <PageLayout.Content className="tw:flex tw:flex-col tw:bg-canvas tw:p-0!">
        {results}
      </PageLayout.Content>
      {registrationForm}
    </PageLayout>
  );
}
