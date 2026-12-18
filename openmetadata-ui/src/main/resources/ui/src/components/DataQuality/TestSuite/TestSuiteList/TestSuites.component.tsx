/*
 *  Copyright 2023 Collate.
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
  EmptyPlaceholderAction,
  Grid,
  Typography,
} from '@openmetadata/ui-core-components';
import { ChevronDown, Plus } from '@openmetadata/ui-core-components/icons';
import { isEmpty } from 'lodash';
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { useDataQualityProvider } from '../../../../pages/DataQuality/DataQualityProvider';
import { UserTeamSelectableList } from '../../../common/UserTeamSelectableList/UserTeamSelectableList.component';
import PieChartSummaryPanel from '../../SummaryPannel/PieChartSummaryPanel.component';
import { TestSuiteListPanel } from './TestSuiteListPanel.component';
import { useTestSuitesListPage } from './useTestSuitesListPage';

export const TestSuites = () => {
  const { t } = useTranslation();
  const { createActions } = useDataQualityProvider();
  const {
    subTab,
    filterParams,
    searchValue,
    selectedOwner,
    ownerFilterValue,
    sortedData,
    isLoading,
    columnList,
    sortDescriptor,
    setSortDescriptor,
    currentPage,
    pageSize,
    paging,
    showPagination,
    handlePageSizeChange,
    handleTestSuitesPageChange,
    handleSearchParam,
    handleOwnerSelect,
    handleSubTabChange,
    isTestCaseSummaryLoading,
    testCaseSummary,
  } = useTestSuitesListPage();

  const emptyStateAction: EmptyPlaceholderAction | undefined = useMemo(() => {
    let action: EmptyPlaceholderAction | undefined;
    if (
      createActions?.canCreateBundleSuite &&
      createActions?.onAddBundleSuite
    ) {
      action = {
        key: 'new-bundle-suite',
        label: t('label.new-entity', { entity: t('label.bundle-suite') }),
        color: 'primary',
        iconLeading: Plus,
        onPress: createActions.onAddBundleSuite,
      };
    }

    return action;
  }, [createActions?.canCreateBundleSuite, createActions?.onAddBundleSuite, t]);

  return (
    <Grid
      className="layout-row layout-grid tw:[--layout-gutter:var(--om-space-16)] tw:-mx-2"
      data-testid="test-suite-container"
      rowGap="4">
      <Grid.Item className="layout-column" span={24}>
        <Box align="center" gap={2}>
          <Typography as="span" size="text-sm">
            {t('label.owner')}
          </Typography>
          <UserTeamSelectableList
            hasPermission
            owner={selectedOwner}
            onUpdate={handleOwnerSelect}>
            <Button
              aria-label={t('label.owner')}
              color="secondary"
              data-testid="owner-select-filter"
              iconTrailing={ChevronDown}
              size="sm">
              {ownerFilterValue?.label ?? t('label.owner')}
            </Button>
          </UserTeamSelectableList>
        </Box>
      </Grid.Item>

      <Grid.Item className="layout-column" span={24}>
        <PieChartSummaryPanel
          isLoading={isTestCaseSummaryLoading}
          testSummary={testCaseSummary}
        />
      </Grid.Item>

      <Grid.Item className="layout-column" span={24}>
        <TestSuiteListPanel
          columnList={columnList}
          currentPage={currentPage}
          data={sortedData}
          emptyStateAction={emptyStateAction}
          hasActiveFilters={!isEmpty(filterParams)}
          isLoading={isLoading}
          pageSize={pageSize}
          paging={paging}
          pagingHandler={handleTestSuitesPageChange}
          searchValue={searchValue}
          showPagination={showPagination}
          sortDescriptor={sortDescriptor}
          subTab={subTab}
          onSearch={(value) => handleSearchParam(value, 'searchValue')}
          onShowSizeChange={handlePageSizeChange}
          onSortChange={setSortDescriptor}
          onSubTabChange={handleSubTabChange}
        />
      </Grid.Item>
    </Grid>
  );
};
