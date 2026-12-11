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
  Card,
  PageLayout,
  PaginationCardWithControls,
} from '@openmetadata/ui-core-components';
import { CpuChip01 } from '@openmetadata/ui-core-components/icons';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate, useSearchParams } from 'react-router-dom';
import DocumentTitle from '../../../components/common/DocumentTitle/DocumentTitle';
import NoDataPlaceholder from '../../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import NoFilteredResultsPlaceholder from '../../../components/common/EmptyPlaceholder/NoFilteredResultsPlaceholder';
import SomethingWentWrongPlaceholder from '../../../components/common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import Loader from '../../../components/common/Loader/Loader';
import { getRegistryBrowseLabel } from '../../../components/governance/ai-registry/aiRegistry.module';
import RegistryAssetForm from '../../../components/governance/ai-registry/RegistryAssetForm';
import { useRegistryCreateTypes } from '../../../hooks/governance/useRegistryCreateTypes';
import { useIsAiMode } from '../../../hooks/useAppMode';
import { useDomainStore } from '../../../hooks/useDomainStore';
import { getAIRegistryDetailPath } from '../../../utils/RouterUtils';
import RegistryAssetSearch from './RegistryAssetSearch';
import RegistryFilterBar from './RegistryFilterBar';
import { REGISTRY_PAGE_SIZE } from './RegistryPresentation.constants';
import RegistryResults from './RegistryResults';

import {
  readRegistryFilters,
  registryPageNumber,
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
  const [registering, setRegistering] = useState(false);
  const filters = readRegistryFilters(params);
  const page = registryPageNumber(params.get('page'));
  const view = registryView(params.get('view'));
  const search = params.get('q') ?? '';
  const setParam = (key: string, value?: string) => {
    setParams(
      (current) => {
        const next = new URLSearchParams(current);
        if (value) {
          next.set(key, value);
        } else {
          next.delete(key);
        }
        if (key !== 'page' && key !== 'view') {
          next.delete('page');
        }

        return next;
      },
      { replace: key === 'q' }
    );
  };
  const filtered = Boolean(search || Object.values(filters).some(Boolean));
  const clear = () => setParams(view === 'table' ? {} : { view });
  const result = useQuery({
    queryKey: ['ai-registry-list', activeDomain, search, filters, page],
    queryFn: ({ signal }) => fetchRegistryPage(filters, search, page, signal),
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
      onClose={() => setRegistering(false)}
      onSaved={(type, asset) => {
        setRegistering(false);
        void queryClient.invalidateQueries({
          queryKey: ['ai-registry-list'],
        });
        navigate(
          getAIRegistryDetailPath(type, asset.fullyQualifiedName ?? asset.name)
        );
      }}
    />
  );
  const filterBar = (
    <RegistryFilterBar
      canRegister={createTypes.length > 0}
      filtered={filtered}
      filters={filters}
      search={search}
      total={total}
      view={view}
      onClear={clear}
      onFilterChange={setParam}
      onRegister={() => setRegistering(true)}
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
        actions={<RegistryAssetSearch asAction />}
        badge={
          <Badge color="brand" size="sm" type="color">
            {t('label.beta')}
          </Badge>
        }
        className="tw:mb-2"
        icon={CpuChip01}
        title={t(getRegistryBrowseLabel(filters.type))}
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
