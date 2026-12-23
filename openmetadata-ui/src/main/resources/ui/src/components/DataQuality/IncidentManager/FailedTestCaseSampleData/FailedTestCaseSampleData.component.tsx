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
  Table,
  Typography,
} from '@openmetadata/ui-core-components';
import { Trash01 } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { isUndefined } from 'lodash';
import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useParams } from 'react-router-dom';
import {
  ManageMenu,
  ManageMenuItem,
} from '../../../common/EntityPageInfos/ManageButton/ManageMenu';

import { usePermissionProvider } from '../../../../context/PermissionProvider/PermissionProvider';
import { ClientErrors } from '../../../../enums/Axios.enum';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { Operation } from '../../../../generated/entity/policies/policy';
import {
  TableData,
  TestCaseResult,
  TestCaseStatus,
} from '../../../../generated/tests/testCase';
import { TestCasePageTabs } from '../../../../pages/IncidentManager/IncidentManager.interface';
import {
  deleteTestCaseFailedSampleData,
  getTestCaseFailedSampleData,
} from '../../../../rest/testAPI';
import { getEntityDeleteMessage } from '../../../../utils/EntityDisplayPureUtils';
import { getColumnNameFromEntityLink } from '../../../../utils/EntityPureUtils';
import observabilityRouterClassBase from '../../../../utils/ObservabilityRouterClassBase';
import { getDerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
import { checkPermission } from '../../../../utils/PermissionsUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import DeleteModal from '../../../common/DeleteModal/DeleteModal';
import Loader from '../../../common/Loader/Loader';
import { ManageButtonItemLabel } from '../../../common/ManageButtonContentItem/ManageButtonContentItem.component';
import { RowData } from '../../../Database/SampleDataTable/RowData';
import { SampleDataType } from '../../../Database/SampleDataTable/SampleData.interface';
import { useTestCaseStore } from '../useTestCase.store';
import { FailedTestCaseSampleDataProps } from './FailedTestCaseSampleData.interface';

const DIFF_TYPE = 'diffType';
const ROW_KEY = '__rowKey';

const DIFF_TYPE_VALUES = {
  ADD: '+',
  REMOVE: '-',
  NOT_EQUAL: '!=',
};

type SampleDataColumn = {
  id: string;
  name: string;
  label: string;
};

type LocalSampleData = {
  columns: SampleDataColumn[];
  rows: Record<string, SampleDataType>[];
};

const isFailedRowsSampleExpected = (testCaseResult?: TestCaseResult) => {
  switch (testCaseResult?.testCaseStatus) {
    case TestCaseStatus.Failed:
      return true;
    case TestCaseStatus.Success:
      return (testCaseResult.failedRows ?? 0) > 0;
    default:
      return false;
  }
};

const FailedTestCaseSampleData = ({
  testCaseData,
}: FailedTestCaseSampleDataProps) => {
  const { t } = useTranslation();
  const [sampleData, setSampleData] = useState<LocalSampleData>();
  const [isLoading, setIsLoading] = useState(false);
  const [isDeleteModalOpen, setIsDeleteModalOpen] = useState<boolean>(false);
  const [isDeleting, setIsDeleting] = useState<boolean>(false);
  const [showActions, setShowActions] = useState(false);
  const { permissions } = usePermissionProvider();
  const testCasePermission = useTestCaseStore(
    (state) => state.testCasePermission
  );
  const isPermissionLoading = useTestCaseStore(
    (state) => state.isPermissionLoading
  );
  const { version } = useParams<{ version: string }>();
  const isVersionPage = !isUndefined(version);

  const columnName = useMemo(
    () =>
      testCaseData?.entityLink
        ? getColumnNameFromEntityLink(testCaseData?.entityLink)
        : undefined,
    [testCaseData]
  );

  const diffColumnId = useMemo(
    () => sampleData?.columns.find((col) => col.name === DIFF_TYPE)?.id,
    [sampleData]
  );

  // react-aria needs one row header column; the diff marker column cannot name a row.
  const rowHeaderColumnId = useMemo(
    () => sampleData?.columns.find((col) => col.name !== DIFF_TYPE)?.id,
    [sampleData]
  );

  const hasViewSampleDataPermission = useMemo(() => {
    return checkPermission(
      Operation.ViewSampleData,
      ResourceEntity.TEST_CASE,
      permissions
    );
  }, [permissions]);

  // DELETE …/failedRowsSample authorizes DeleteTestCaseFailedRowsSample, which
  // EditAll does not subsume, and only the test case's own permissions resolve
  // owner rules (ADR:2026-11-22-deleting-a-failed-rows-sample-is-its-own-grant).
  const canDeleteFailedRowsSample = useMemo(
    () =>
      !isVersionPage &&
      !isPermissionLoading &&
      testCasePermission !== undefined &&
      getDerivedPermissionFlags(testCasePermission).can(
        Operation.DeleteTestCaseFailedRowsSample
      ),
    [isVersionPage, isPermissionLoading, testCasePermission]
  );

  const handleDeleteModal = () => {
    setIsDeleteModalOpen((prev) => !prev);
  };

  const manageButtonContent: ManageMenuItem[] = [
    {
      label: (
        <ManageButtonItemLabel
          description={t('message.delete-entity-type-action-description', {
            entityType: t('label.sample-data'),
          })}
          icon={Trash01}
          id="delete-button"
          name={t('label.delete')}
        />
      ),
      key: 'delete-button',
      onClick: (e) => {
        e.domEvent.stopPropagation();
        setShowActions(false);
        handleDeleteModal();
      },
    },
  ];

  const getSampleDataWithType = (tableData: TableData): LocalSampleData => {
    // Sample columns come from a query projection, so names can repeat; the Table
    // collection requires unique column ids.
    const columns: SampleDataColumn[] = (tableData?.columns ?? []).map(
      (column, index) => ({
        id: `${index}-${column}`,
        name: column,
        label: column === DIFF_TYPE ? '' : column,
      })
    );

    const rows = (tableData?.rows ?? []).map((item, index) => {
      const dataObject: Record<string, SampleDataType> = {};
      columns.forEach((col, colIndex) => {
        dataObject[col.id] = item[colIndex];
      });
      dataObject[ROW_KEY] = index;

      return dataObject;
    });

    return { columns, rows };
  };

  // `isStale` guards against a late response overwriting state after the test
  // case or result has changed while the request was
  // in flight — otherwise the resolved response would restore stale rows.
  const fetchFailedTestCaseSampleData = async (isStale?: () => boolean) => {
    if (testCaseData?.id) {
      setSampleData(undefined);
      setIsLoading(true);
      try {
        const response = await getTestCaseFailedSampleData(testCaseData.id);
        if (!isStale?.()) {
          setSampleData(getSampleDataWithType(response));
        }
      } catch (error) {
        if (!isStale?.()) {
          setSampleData(undefined);
          // A 404 is the backend's expected "no failed-rows sample stored"
          // response (sampling may be disabled or may have failed) — treat it
          // as an empty state, not an error.
          // Any other status (e.g. 403/500) is a real failure worth surfacing.
          if (
            (error as AxiosError)?.response?.status !== ClientErrors.NOT_FOUND
          ) {
            showErrorToast(error as AxiosError);
          }
        }
      } finally {
        if (!isStale?.()) {
          setIsLoading(false);
        }
      }
    }
  };

  const handleDeleteSampleData = async () => {
    if (testCaseData?.id) {
      try {
        setIsDeleting(true);
        await deleteTestCaseFailedSampleData(testCaseData.id);
        handleDeleteModal();
        fetchFailedTestCaseSampleData();
      } catch (error) {
        showErrorToast(
          error as AxiosError,
          t('server.delete-entity-error', {
            entity: t('label.sample-data'),
          })
        );
      } finally {
        setIsDeleting(false);
      }
    }
  };

  // Failed-rows samples are only stored for a run that found failed rows: a
  // failing run, or a passing run that stayed within its failure threshold.
  // Any other result is guaranteed to 404, so skip the request entirely.
  // See ADR:2026-10-09-failed-rows-sample-follows-failed-rows-not-status.
  const hasFailedRows = isFailedRowsSampleExpected(
    testCaseData?.testCaseResult
  );

  useEffect(() => {
    let cancelled = false;
    if (hasViewSampleDataPermission && hasFailedRows) {
      fetchFailedTestCaseSampleData(() => cancelled);
    } else {
      // Clear any previously loaded sample so it doesn't linger when the test
      // case no longer has failed rows, and reset loading so it shows its empty state
      // immediately instead of waiting on any in-flight request.
      setSampleData(undefined);
      setIsLoading(false);
    }

    return () => {
      cancelled = true;
    };
    // `testCaseResult.timestamp` is the run-identity signal: it changes on
    // every run completion, so a re-run that stays `Failed` with the same id
    // triggers a refetch instead of showing the previous run's rows. It is a
    // primitive (required on every TestCaseResult), so unrelated `testCaseData`
    // object replacements (e.g. owner/tag edits carrying the same result
    // reference) do not spuriously refetch.
  }, [
    testCaseData?.id,
    testCaseData?.testCaseResult?.timestamp,
    testCaseData?.testCaseResult?.testCaseStatus,
    testCaseData?.testCaseResult?.failedRows,
    hasViewSampleDataPermission,
    hasFailedRows,
  ]);

  if (!hasViewSampleDataPermission) {
    return <></>;
  }

  if (isLoading) {
    return <Loader />;
  }

  if (isUndefined(sampleData)) {
    return <></>;
  }

  return (
    <div className="w-full">
      <Box
        inline
        align="center"
        className="layout-space layout-space-horizontal m-b-md justify-between w-full"
        gap={2}
        itemClassName="layout-space-item">
        {/* not-prose: Typography wraps a heading in .prose, whose h2 style
            (24px, margins) would otherwise outrank the size classes. */}
        <Typography
          as="h2"
          className="not-prose tw:m-0 tw:text-primary"
          size="text-md"
          weight="bold">
          {t('label.sample-data')}
        </Typography>
        <Box gap={4}>
          {testCaseData?.inspectionQuery && !isVersionPage && (
            <Button
              color="primary"
              data-testid="explore-with-query"
              href={observabilityRouterClassBase.getTestCaseDetailPagePath(
                testCaseData?.fullyQualifiedName ?? '',
                TestCasePageTabs.SQL_QUERY
              )}
              size="md">
              {t('label.explore-with-query')}
            </Button>
          )}
          {canDeleteFailedRowsSample && (
            <ManageMenu
              data-testid="sample-data-manage-button"
              isOpen={showActions}
              items={manageButtonContent}
              label={t('label.manage-entity', {
                entity: t('label.sample-data'),
              })}
              onOpenChange={setShowActions}
            />
          )}
        </Box>
      </Box>
      <div className="tw:overflow-x-auto tw:border tw:border-border-secondary tw:rounded-[10px]">
        <Table
          aria-label={t('label.sample-data')}
          data-testid="sample-data-table"
          size="sm">
          <Table.Header columns={sampleData.columns}>
            {(col) => (
              <Table.Head
                className={classNames('tw:px-2 tw:py-2', {
                  'tw:min-w-52.5': col.name !== DIFF_TYPE,
                })}
                id={col.id}
                isRowHeader={col.id === rowHeaderColumnId}
                key={col.id}
                label={col.label}
              />
            )}
          </Table.Header>
          <Table.Body items={sampleData.rows}>
            {(record) => {
              const diffType = record[diffColumnId ?? DIFF_TYPE];

              return (
                <Table.Row
                  className={classNames({
                    'tw:bg-success-primary': diffType === DIFF_TYPE_VALUES.ADD,
                    'tw:bg-secondary': diffType === DIFF_TYPE_VALUES.NOT_EQUAL,
                    'tw:bg-error-primary': diffType === DIFF_TYPE_VALUES.REMOVE,
                  })}
                  columns={sampleData.columns}
                  id={record[ROW_KEY] as number}
                  key={record[ROW_KEY] as number}>
                  {(col) => {
                    const isDiffCol = col.name === DIFF_TYPE;
                    const isFailedCol = col.name === columnName;

                    return (
                      <Table.Cell
                        className={classNames('tw:p-2', {
                          'tw:border-r tw:border-r-gray-blue-100 tw:text-center tw:align-middle':
                            isDiffCol,
                          'failed-sample-data-column tw:bg-error-primary':
                            isFailedCol,
                          'tw:min-w-52.5': !isDiffCol,
                        })}>
                        {isDiffCol ? (
                          <Typography
                            className={classNames({
                              'tw:text-success-primary':
                                diffType === DIFF_TYPE_VALUES.ADD,
                              'tw:text-tertiary':
                                diffType === DIFF_TYPE_VALUES.NOT_EQUAL,
                              'tw:text-error-primary':
                                diffType === DIFF_TYPE_VALUES.REMOVE,
                            })}
                            size="text-sm"
                            weight="medium">
                            {record[col.id] as string}
                          </Typography>
                        ) : (
                          <Typography
                            className={
                              isFailedCol ? 'tw:text-error-primary' : undefined
                            }
                            size="text-sm">
                            <RowData data={record[col.id] as SampleDataType} />
                          </Typography>
                        )}
                      </Table.Cell>
                    );
                  }}
                </Table.Row>
              );
            }}
          </Table.Body>
        </Table>
      </div>
      {isDeleteModalOpen && (
        <DeleteModal
          entityTitle={t('label.sample-data')}
          isDeleting={isDeleting}
          message={getEntityDeleteMessage(t('label.sample-data'), '')}
          open={isDeleteModalOpen}
          onCancel={handleDeleteModal}
          onDelete={handleDeleteSampleData}
        />
      )}
    </div>
  );
};

export default FailedTestCaseSampleData;
