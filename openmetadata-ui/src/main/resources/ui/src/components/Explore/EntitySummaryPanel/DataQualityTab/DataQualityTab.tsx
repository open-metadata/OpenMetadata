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
  Card,
  Divider,
  Owner,
  Tabs,
  Typography,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { startCase } from 'lodash';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { PROFILER_FILTER_RANGE } from '../../../../constants/profiler.constant';
import { SORT_ORDER } from '../../../../enums/common.enum';
import { TestCaseType } from '../../../../enums/TestSuite.enum';
import { TestCase, TestCaseStatus } from '../../../../generated/tests/testCase';
import {
  TestCaseResolutionStatus,
  TestCaseResolutionStatusTypes,
} from '../../../../generated/tests/testCaseResolutionStatus';
import { Include } from '../../../../generated/type/include';
import { getListTestCaseIncidentStatus } from '../../../../rest/incidentManagerAPI';
import { getListTestCaseBySearch } from '../../../../rest/testAPI';
import {
  getCurrentMillis,
  getEpochMillisForPastDays,
} from '../../../../utils/date-time/DateTimeUtils';
import { getColumnNameFromEntityLink } from '../../../../utils/EntityPureUtils';
import { getTableFQNFromColumnFQN } from '../../../../utils/FqnUtils';
import observabilityRouterClassBase from '../../../../utils/ObservabilityRouterClassBase';
import { generateEntityLink } from '../../../../utils/TablePureUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import DataQualitySection from '../../../common/DataQualitySection/DataQualitySection';
import PanelEmptyPlaceholder from '../../../common/EmptyPlaceholder/PanelEmptyPlaceholder';
import PermissionPlaceholder from '../../../common/EmptyPlaceholder/PermissionPlaceholder';
import Loader from '../../../common/Loader/Loader';
import '../../../common/OverviewSection/OverviewSection.less';
import SearchBarComponent from '../../../common/SearchBarComponent/SearchBar.component';
import { StatusType } from '../../../common/StatusBadge/StatusBadge.interface';
import StatusBadgeV2 from '../../../common/StatusBadge/StatusBadgeV2.component';
import Severity from '../../../DataQuality/IncidentManager/Severity/Severity.component';
import {
  DataQualityTabProps,
  DetailItemProps,
  FilterStatus,
  IncidentFilterStatus,
  IncidentStatusCounts,
  TestCaseCardProps,
  TestCaseStatusCounts,
} from './DataQualityTab.interface';

const INCIDENT_STAT_CARD_CLASS = [
  'incident-stat-card tw:m-1.5 tw:flex tw:cursor-pointer tw:flex-col',
  'tw:items-center tw:justify-center tw:rounded-md tw:border',
  'tw:border-transparent tw:p-0',
  'tw:transition-all tw:duration-200 tw:focus-visible:outline-2',
  'tw:focus-visible:outline-focus-ring',
].join(' ');

// Each filter tints in its own colour on hover and while it is active. The
// idle and active colours are separate so a card never carries both.
const INCIDENT_STAT_CARD_TONE = {
  new: {
    base: 'new-card tw:w-1/4',
    idle: 'tw:bg-transparent tw:text-tertiary tw:hover:text-utility-purple-600',
    active: 'active tw:bg-utility-purple-50 tw:text-utility-purple-600',
  },
  ack: {
    base: 'ack-card tw:w-1/2',
    idle: 'tw:bg-transparent tw:text-tertiary tw:hover:text-utility-blue-700',
    active: 'active tw:bg-utility-blue-50 tw:text-utility-blue-700',
  },
  assigned: {
    base: 'assigned-card tw:w-1/4',
    idle: 'tw:bg-transparent tw:text-tertiary tw:hover:text-utility-warning-700',
    active: 'active tw:bg-utility-warning-50 tw:text-utility-warning-700',
  },
};

const DATA_QUALITY_TAB_KEY = 'data-quality';

const DetailItem: React.FC<DetailItemProps> = ({
  label,
  value,
  showDottedBorder = false,
}) => (
  <>
    <div className="test-case-detail-item tw:flex tw:items-center tw:gap-1">
      <Typography className="tw:min-w-15" color="secondary" size="text-xs">
        {`${label}:`}
      </Typography>
      <div>{value}</div>
    </div>
    {showDottedBorder && <Divider dashed />}
  </>
);

const TestCaseCard: React.FC<TestCaseCardProps> = ({ testCase, incident }) => {
  const { t } = useTranslation();

  const getColumnName = (entityLink: string) => {
    const isColumn = entityLink.includes('::columns::');
    if (isColumn) {
      const name = getColumnNameFromEntityLink(entityLink ?? '');

      return name;
    }

    return null;
  };

  const getStatusBadgeType = (status: TestCaseResolutionStatusTypes) => {
    switch (status) {
      case TestCaseResolutionStatusTypes.New:
        return StatusType.Started;
      case TestCaseResolutionStatusTypes.ACK:
        return StatusType.Acknowledged;
      case TestCaseResolutionStatusTypes.Assigned:
        return StatusType.Warning;
      case TestCaseResolutionStatusTypes.Resolved:
        return StatusType.Success;
      default:
        return StatusType.Success;
    }
  };

  const getTestCaseStatusType = (status: string): StatusType => {
    const lowerStatus = status?.toLowerCase();
    if (lowerStatus === 'failed') {
      return StatusType.Failure;
    }
    if (lowerStatus === 'success') {
      return StatusType.Success;
    }
    if (lowerStatus === 'aborted') {
      return StatusType.Aborted;
    }

    return lowerStatus as StatusType;
  };

  // If incident is provided, use incident data; otherwise use test case data
  const isIncidentMode = !!incident;

  const columnName = getColumnName(testCase.entityLink || '');
  const status = isIncidentMode
    ? incident?.testCaseResolutionStatusType
    : testCase.testCaseResult?.testCaseStatus;

  const testCaseName = isIncidentMode
    ? incident?.testCaseReference?.displayName ||
      incident?.testCaseReference?.name ||
      'Unknown Test Case'
    : testCase.name;

  const severity = incident?.severity;
  const statusBadgeType = isIncidentMode
    ? getStatusBadgeType(status as TestCaseResolutionStatusTypes)
    : getTestCaseStatusType(status as string);

  // Build detail items array for cleaner rendering
  const detailItems = useMemo(() => {
    if (isIncidentMode) {
      // Incident mode: show severity and assignee
      const assignee = incident?.testCaseResolutionStatusDetails?.assignee;

      return [
        ...(severity
          ? [
              {
                label: t('label.severity'),
                value: <Severity hasPermission={false} severity={severity} />,
                showDottedBorder: true, // Always show border before assignee
              },
            ]
          : []),
        {
          label: t('label.assignee'),
          value: (
            <div className="tw:ml-1">
              <Owner
                owners={assignee ? [assignee] : []}
                placeHolder={t('label.no-entity', {
                  entity: t('label.assignee'),
                })}
              />
            </div>
          ),
          showDottedBorder: false, // Last item, no border
        },
      ];
    }

    // Test case mode: show test type and column name if applicable
    return [
      ...(columnName
        ? [
            {
              label: t('label.test-type'),
              value: t('label.column'),
              showDottedBorder: true, // Always show border before column name
            },
            {
              label: t('label.column-name'),
              value: columnName,
              showDottedBorder: !!testCase.incidentId, // Show border only if incident follows
            },
          ]
        : [
            {
              label: t('label.test-type'),
              value: t('label.table'),
              showDottedBorder: !!testCase.incidentId, // Show border only if incident follows
            },
          ]),
      ...(testCase.incidentId
        ? [
            {
              label: t('label.incident'),
              value: (
                <StatusBadgeV2
                  label="Assigned"
                  showIcon={false}
                  status={StatusType.Warning}
                />
              ),
              showDottedBorder: false, // Last item, no border
            },
          ]
        : []),
    ];
  }, [isIncidentMode, columnName, testCase.incidentId, severity, incident, t]);

  return (
    <Card className="test-case-card tw:mx-4" size="sm">
      <Card.Header
        extra={
          <StatusBadgeV2
            className="test-case-status-section"
            label={status || 'Unknown'}
            showIcon={false}
            status={statusBadgeType}
          />
        }
        title={
          <Link
            className="test-case-name tw:line-clamp-2 tw:break-words"
            data-testid={`test-case-${testCaseName}`}
            to={observabilityRouterClassBase.getTestCaseDetailPagePath(
              testCase.fullyQualifiedName ?? ''
            )}>
            {testCaseName}
          </Link>
        }
      />
      <Card.Content className="tw:text-xs">
        <Box direction="col" gap={2}>
          {detailItems.map((item) => (
            <DetailItem
              key={item.label}
              label={item.label}
              showDottedBorder={item.showDottedBorder}
              value={item.value}
            />
          ))}
        </Box>
      </Card.Content>
    </Card>
  );
};

const INCIDENT_FILTER_STATUS_MAP: Record<
  IncidentFilterStatus,
  TestCaseResolutionStatusTypes
> = {
  new: TestCaseResolutionStatusTypes.New,
  ack: TestCaseResolutionStatusTypes.ACK,
  assigned: TestCaseResolutionStatusTypes.Assigned,
  resolved: TestCaseResolutionStatusTypes.Resolved,
};

const DataQualityTab: React.FC<DataQualityTabProps> = ({
  entityFQN,
  isColumnDetailPanel = false,
  hasViewTests = true,
}) => {
  const { t } = useTranslation();
  const [isLoading, setIsLoading] = useState<boolean>(true);
  const [testCases, setTestCases] = useState<TestCase[]>([]);
  const [statusCounts, setStatusCounts] = useState<TestCaseStatusCounts>({
    success: 0,
    failed: 0,
    aborted: 0,
    ack: 0,
    total: 0,
  });
  const [activeFilter, setActiveFilter] = useState<FilterStatus>('success');
  const [activeTab, setActiveTab] = useState<string>(DATA_QUALITY_TAB_KEY);
  const [searchText, setSearchText] = useState<string>('');

  // Incident-related state
  const [incidents, setIncidents] = useState<TestCaseResolutionStatus[]>([]);
  const [incidentCounts, setIncidentCounts] = useState<IncidentStatusCounts>({
    new: 0,
    assigned: 0,
    resolved: 0,
    total: 0,
    ack: 0,
  });
  const [activeIncidentFilter, setActiveIncidentFilter] =
    useState<IncidentFilterStatus>('new');
  const [isIncidentsLoading, setIsIncidentsLoading] = useState<boolean>(false);

  const fetchTestCases = async (searchQuery: string = '') => {
    if (!entityFQN) {
      setIsLoading(false);

      return;
    }

    try {
      setIsLoading(true);
      const entityLink = generateEntityLink(entityFQN);

      const response = await getListTestCaseBySearch({
        entityLink,
        q: searchQuery || undefined,
        includeAllTests: true,
        limit: 50,
        fields: 'testCaseResult,incidentId',
        include: Include.NonDeleted,
        sortType: SORT_ORDER.DESC,
        sortField: 'testCaseResult.timestamp',
        testCaseType: TestCaseType.all,
      });

      setTestCases(response.data || []);

      if (!searchQuery) {
        // Calculate status counts only when there is no search query
        const counts = (response.data || []).reduce(
          (acc, testCase) => {
            const status = testCase.testCaseResult?.testCaseStatus;
            if (status) {
              switch (status) {
                case TestCaseStatus.Success:
                  acc.success++;

                  break;
                case TestCaseStatus.Failed:
                  acc.failed++;

                  break;
                case TestCaseStatus.Aborted:
                  acc.aborted++;

                  break;
              }
              acc.total++;
            }

            return acc;
          },
          { success: 0, failed: 0, aborted: 0, ack: 0, total: 0 }
        );

        setStatusCounts(counts);
      }
    } catch (error) {
      showErrorToast(error as AxiosError);
      setTestCases([]);
      if (!searchQuery) {
        setStatusCounts({
          success: 0,
          failed: 0,
          aborted: 0,
          ack: 0,
          total: 0,
        });
      }
    } finally {
      setIsLoading(false);
    }
  };

  const fetchIncidents = useCallback(
    async (currentTestCases?: TestCase[]) => {
      if (!entityFQN) {
        setIsIncidentsLoading(false);

        return;
      }

      try {
        setIsIncidentsLoading(true);

        const startTs = getEpochMillisForPastDays(
          PROFILER_FILTER_RANGE.last30days.days
        );
        const endTs = getCurrentMillis();

        const originFQN = isColumnDetailPanel
          ? getTableFQNFromColumnFQN(entityFQN)
          : entityFQN;

        const response = await getListTestCaseIncidentStatus({
          latest: true,
          include: Include.NonDeleted,
          originEntityFQN: originFQN,
          startTs,
          endTs,
          limit: 100,
        });

        let allIncidents = response.data || [];

        if (
          isColumnDetailPanel &&
          currentTestCases &&
          currentTestCases.length > 0
        ) {
          const testCaseFQNSet = new Set(
            currentTestCases.map((testCase) => testCase.fullyQualifiedName)
          );
          allIncidents = allIncidents.filter(
            (incident) =>
              incident.testCaseReference?.fullyQualifiedName &&
              testCaseFQNSet.has(incident.testCaseReference.fullyQualifiedName)
          );
        }

        setIncidents(allIncidents);

        // Calculate incident status counts
        const counts = allIncidents.reduce(
          (acc, incident) => {
            const status = incident.testCaseResolutionStatusType;

            if (status) {
              switch (status) {
                case TestCaseResolutionStatusTypes.New:
                  acc.new++;

                  break;
                case TestCaseResolutionStatusTypes.Assigned:
                  acc.assigned++;

                  break;
                case TestCaseResolutionStatusTypes.Resolved:
                  acc.resolved++;

                  break;
                case TestCaseResolutionStatusTypes.ACK:
                  acc.ack++;

                  break;
              }
              acc.total++;
            }

            return acc;
          },
          {
            new: 0,
            assigned: 0,
            resolved: 0,
            ack: 0,
            total: 0,
          }
        );

        setIncidentCounts(counts);
      } catch (error) {
        showErrorToast(error as AxiosError);
        setIncidents([]);
        setIncidentCounts({
          new: 0,
          assigned: 0,
          resolved: 0,
          ack: 0,
          total: 0,
        });
      } finally {
        setIsIncidentsLoading(false);
      }
    },
    [entityFQN, isColumnDetailPanel]
  );

  useEffect(() => {
    if (!hasViewTests) {
      setIsLoading(false);

      return;
    }
    fetchTestCases(searchText);
  }, [entityFQN, hasViewTests, searchText]);

  useEffect(() => {
    if (!hasViewTests) {
      return;
    }
    if (!isColumnDetailPanel) {
      fetchIncidents();
    }
  }, [entityFQN, hasViewTests, fetchIncidents, isColumnDetailPanel]);

  const hasFetchedColumnIncidents = useRef(false);

  useEffect(() => {
    hasFetchedColumnIncidents.current = false;
  }, [entityFQN]);

  useEffect(() => {
    if (
      isColumnDetailPanel &&
      testCases.length > 0 &&
      hasViewTests &&
      !hasFetchedColumnIncidents.current
    ) {
      hasFetchedColumnIncidents.current = true;
      fetchIncidents(testCases);
    }
  }, [fetchIncidents, isColumnDetailPanel, testCases, hasViewTests]);

  // Filter test cases based on active filter (search text is handled server-side)
  const filteredTestCases = useMemo(() => {
    return testCases.filter((testCase) => {
      const status = testCase.testCaseResult?.testCaseStatus;

      return status?.toLowerCase() === activeFilter;
    });
  }, [testCases, activeFilter]);

  // Filter incidents based on active incident filter and search text
  const filteredIncidents = useMemo(() => {
    return incidents.filter((incident) => {
      const status = incident.testCaseResolutionStatusType;
      if (!status) {
        return false;
      }

      const matchesStatus =
        status === INCIDENT_FILTER_STATUS_MAP[activeIncidentFilter];

      if (!searchText) {
        return matchesStatus;
      }

      const searchLower = searchText.toLowerCase();
      const testCaseName =
        incident.testCaseReference?.name?.toLowerCase() || '';
      const testCaseDisplayName =
        incident.testCaseReference?.displayName?.toLowerCase() || '';

      return (
        matchesStatus &&
        (testCaseName.includes(searchLower) ||
          testCaseDisplayName.includes(searchLower))
      );
    });
  }, [incidents, activeIncidentFilter, searchText]);

  const handleFilterChange = (filter: FilterStatus) => {
    setActiveFilter(filter);
  };

  const handleIncidentFilterChange = (filter: IncidentFilterStatus) => {
    setActiveIncidentFilter(filter);
  };

  const handleTabChange = (key: string) => {
    setActiveTab(key);
  };

  // Convert incident to test case format for reuse
  const convertIncidentToTestCase = (
    incident: TestCaseResolutionStatus
  ): TestCase => {
    const matchingTestCase = testCases.find(
      (tc) =>
        tc.fullyQualifiedName === incident.testCaseReference?.fullyQualifiedName
    );

    return {
      id: incident.id || '',
      name:
        incident.testCaseReference?.displayName ||
        incident.testCaseReference?.name ||
        'Unknown Test Case',
      fullyQualifiedName: incident.testCaseReference?.fullyQualifiedName || '',
      entityLink: matchingTestCase?.entityLink || '',
      testCaseResult: {
        testCaseStatus: incident.testCaseResolutionStatusType as string,
        timestamp: incident.timestamp || Date.now(),
      },
      incidentId: incident.id,
    } as TestCase;
  };

  const renderTestCaseCards = () => {
    if (isLoading) {
      return <Loader />;
    }

    if (filteredTestCases.length > 0) {
      return (
        <Box className="tw:-ml-4" direction="col" gap={3}>
          {filteredTestCases.map((testCase) => (
            <TestCaseCard key={testCase.id} testCase={testCase} />
          ))}
        </Box>
      );
    }

    // The entity has tests here, so an empty list means the search or the
    // status filter matched none of them.
    return (
      <PanelEmptyPlaceholder
        searchText={searchText}
        title={t('label.no-entity', {
          entity: t('label.test-case-plural'),
        })}
      />
    );
  };

  const renderIncidentCards = () => {
    if (isIncidentsLoading) {
      return (
        <div className="flex-center p-lg">
          <Loader size="default" />
        </div>
      );
    }

    if (filteredIncidents.length > 0) {
      return (
        <Box direction="col" gap={3}>
          {filteredIncidents.map((incident) => (
            <TestCaseCard
              incident={incident}
              key={incident.id}
              testCase={convertIncidentToTestCase(incident)}
            />
          ))}
        </Box>
      );
    }

    return (
      <PanelEmptyPlaceholder
        searchText={searchText}
        title={t('message.no-entity-found-for-name', {
          entity: t('label.incident-plural'),
          name: `${t('label.type-filed-name', {
            fieldName: startCase(activeIncidentFilter),
          })}`,
        })}
      />
    );
  };

  const renderDataQualityTabContent = () => {
    if (isLoading && statusCounts.total === 0) {
      return (
        <div className="flex-center p-lg">
          <Loader size="default" />
        </div>
      );
    }

    if (statusCounts.total === 0) {
      return (
        <PanelEmptyPlaceholder
          description={t('message.no-data-quality-test-message')}
        />
      );
    }

    return (
      <div className="data-quality-tab-content tw:h-screen tw:pl-4">
        <DataQualitySection
          isDataQualityTab
          activeFilter={activeFilter}
          tests={[
            { type: 'success', count: statusCounts.success },
            { type: 'aborted', count: statusCounts.aborted },
            { type: 'failed', count: statusCounts.failed },
          ]}
          totalTests={statusCounts.total}
          onEdit={() => {
            // Handle edit functionality
          }}
          onFilterChange={handleFilterChange}
        />
        <div className="test-case-cards-section tw:mt-4">
          <div className="p-r-md tw:pb-5">
            <SearchBarComponent
              removeMargin
              containerClassName="searchbar-container"
              placeholder={t('label.search-for-type', {
                type: t('label.test-case-plural'),
              })}
              searchValue={searchText}
              typingInterval={350}
              onSearch={setSearchText}
            />
          </div>
          {renderTestCaseCards()}
        </div>
      </div>
    );
  };

  const renderIncidentsTabContent = () => {
    if (isIncidentsLoading) {
      return (
        <div className="flex-center p-lg">
          <Loader size="default" />
        </div>
      );
    }

    if (incidentCounts.total === 0) {
      return (
        <div className="m-t-lg">
          <PanelEmptyPlaceholder description={t('message.no-incident-found')} />
        </div>
      );
    }

    return (
      <div className="incidents-tab-content tw:px-4">
        <div className="incidents-stats-container tw:static tw:z-2 tw:mb-3.5 tw:flex tw:flex-col tw:rounded-lg tw:border tw:border-secondary tw:bg-surface">
          <div className="incidents-stats-cards-container tw:flex tw:rounded-b-lg tw:border-b tw:border-secondary">
            <button
              className={classNames(
                INCIDENT_STAT_CARD_CLASS,
                INCIDENT_STAT_CARD_TONE.new.base,
                activeIncidentFilter === 'new'
                  ? INCIDENT_STAT_CARD_TONE.new.active
                  : INCIDENT_STAT_CARD_TONE.new.idle
              )}
              type="button"
              onClick={() => handleIncidentFilterChange('new')}>
              <Typography size="text-xs" weight="semibold">
                {incidentCounts.new}
              </Typography>
              <Typography size="text-xs">{t('label.new')}</Typography>
            </button>
            <Divider
              aria-hidden="true"
              className="tw:my-3"
              orientation="vertical"
            />
            <button
              className={classNames(
                INCIDENT_STAT_CARD_CLASS,
                INCIDENT_STAT_CARD_TONE.ack.base,
                activeIncidentFilter === 'ack'
                  ? INCIDENT_STAT_CARD_TONE.ack.active
                  : INCIDENT_STAT_CARD_TONE.ack.idle
              )}
              type="button"
              onClick={() => handleIncidentFilterChange('ack')}>
              <Typography size="text-xs" weight="semibold">
                {incidentCounts.ack}
              </Typography>
              <Typography size="text-xs">{t('label.acknowledged')}</Typography>
            </button>
            <Divider
              aria-hidden="true"
              className="tw:my-3"
              orientation="vertical"
            />
            <button
              className={classNames(
                INCIDENT_STAT_CARD_CLASS,
                INCIDENT_STAT_CARD_TONE.assigned.base,
                activeIncidentFilter === 'assigned'
                  ? INCIDENT_STAT_CARD_TONE.assigned.active
                  : INCIDENT_STAT_CARD_TONE.assigned.idle
              )}
              type="button"
              onClick={() => handleIncidentFilterChange('assigned')}>
              <Typography size="text-xs" weight="semibold">
                {incidentCounts.assigned}
              </Typography>
              <Typography size="text-xs">{t('label.assigned')}</Typography>
            </button>
          </div>
          <div>
            <button
              className={classNames(
                'resolved-section tw:relative tw:flex tw:w-full tw:items-center tw:gap-2 tw:rounded-b-lg tw:border-none tw:px-3 tw:py-1.5',
                activeIncidentFilter === 'resolved'
                  ? 'active tw:bg-utility-success-50'
                  : 'tw:bg-surface tw:hover:bg-utility-success-50'
              )}
              type="button"
              onClick={() => handleIncidentFilterChange('resolved')}>
              <Typography
                className="resolved-label"
                color="success"
                size="text-xs">
                {t('label.-with-colon', { text: t('label.resolved') })}
              </Typography>
              <Typography
                className="resolved-value"
                color="success"
                size="text-xs"
                weight="semibold">
                {incidentCounts.resolved}
              </Typography>
            </button>
          </div>
        </div>
        <div className="test-cases-section">
          <div className="tw:pb-5">
            <SearchBarComponent
              removeMargin
              containerClassName="searchbar-container"
              placeholder={t('label.search-for-type', {
                type: t('label.incident-plural'),
              })}
              searchValue={searchText}
              typingInterval={350}
              onSearch={setSearchText}
            />
          </div>
          <div className="incident-cards-section tw:-mx-4">
            {renderIncidentCards()}
          </div>
        </div>
      </div>
    );
  };

  const tabItems = [
    {
      key: DATA_QUALITY_TAB_KEY,
      label: t('label.data-quality'),
      count: statusCounts.total,
      children: renderDataQualityTabContent(),
    },
    {
      key: 'incidents',
      label: t('label.incident-plural'),
      count: incidentCounts.total,
      children: renderIncidentsTabContent(),
    },
  ];

  if (!hasViewTests) {
    return (
      <div className="lineage-items-list">
        <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
          <PermissionPlaceholder data-testid="permission-error-placeholder" />
        </div>
      </div>
    );
  }

  return (
    // The profiler's data-quality-tab.less styles the same class (kept as a
    // test hook) with a border once loaded; the ! keeps this panel borderless
    // against that unlayered rule.
    <div className="data-quality-tab-container tw:border-0!">
      <Tabs
        className="data-quality-tabs"
        selectedKey={activeTab}
        onSelectionChange={(key) => handleTabChange(String(key))}>
        <Tabs.List
          className={classNames(
            'tw:sticky tw:z-3 tw:gap-8 tw:bg-surface tw:px-4 tw:pt-2.5',
            // Sits below the 44px sticky entity title, which the column panel and the side drawer do not render.
            isColumnDetailPanel
              ? 'tw:top-0'
              : 'tw:top-11 tw:[.drawer-summary-panel-container_&]:top-0'
          )}
          size="sm"
          type="underline">
          {tabItems.map(({ key, label, count }) => (
            <Tabs.Item badge={count} id={key} key={key}>
              {label}
            </Tabs.Item>
          ))}
        </Tabs.List>
        {tabItems.map(({ key, children }) => (
          <Tabs.Panel id={key} key={key}>
            {children}
          </Tabs.Panel>
        ))}
      </Tabs>
    </div>
  );
};

export default DataQualityTab;
