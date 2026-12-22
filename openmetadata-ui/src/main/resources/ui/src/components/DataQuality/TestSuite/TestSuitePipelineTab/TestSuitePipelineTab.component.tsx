/*
 *  Copyright 2022 Collate.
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
  Skeleton,
  Table,
  TableCard,
  Tooltip,
  TooltipTrigger,
} from '@openmetadata/ui-core-components';
import {
  Dataflow03,
  HelpCircle,
  Plus,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { sortBy } from 'lodash';
import { lazy, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { DISABLED, NO_DATA_PLACEHOLDER } from '../../../../constants/constants';
import { useAirflowStatus } from '../../../../context/AirflowStatusProvider/AirflowStatusProvider';
import { usePermissionProvider } from '../../../../context/PermissionProvider/PermissionProvider';
import { OperationPermission } from '../../../../context/PermissionProvider/PermissionProvider.interface';
import { TabSpecificField } from '../../../../enums/entity.enum';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { ServiceCategory } from '../../../../enums/service.enum';
import { PipelineType } from '../../../../generated/api/services/ingestionPipelines/createIngestionPipeline';
import { Table as TableType } from '../../../../generated/entity/data/table';
import { Operation } from '../../../../generated/entity/policies/accessControl/rule';
import {
  IngestionPipeline,
  StepSummary,
} from '../../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { TestSuite } from '../../../../generated/tests/testCase';
import { Paging } from '../../../../generated/type/paging';
import { usePaging } from '../../../../hooks/paging/usePaging';
import {
  deleteIngestionPipelineById,
  deployIngestionPipelineById,
  enableDisableIngestionPipelineById,
  getIngestionPipelines,
  triggerIngestionPipelineById,
} from '../../../../rest/ingestionPipelineAPI';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { Transi18next } from '../../../../utils/i18next/LocalUtil';
import {
  renderNameField,
  renderScheduleField,
  renderStatusField,
} from '../../../../utils/IngestionListTableUtils';
import { checkPermission } from '../../../../utils/PermissionsUtils';
import { getSkeletonMockData } from '../../../../utils/Skeleton.utils';
import { getServiceFromTestSuiteFQN } from '../../../../utils/TestSuiteUtils';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import withSuspenseFallback from '../../../AppRouter/withSuspenseFallback';
import AirflowSetupGuide from '../../../common/AirflowSetupGuide/AirflowSetupGuide';
import DeleteModal from '../../../common/DeleteModal/DeleteModal';
import NoDataPlaceholder from '../../../common/EmptyPlaceholder/NoDataPlaceholder';
import NextPrevious from '../../../common/NextPrevious/NextPrevious';
import { PagingHandlerParams } from '../../../common/NextPrevious/NextPrevious.interface';
import ButtonSkeleton from '../../../common/Skeleton/CommonSkeletons/ControlElements/ControlElements.component';
import IngestionStatusCount from '../../../Settings/Services/Ingestion/IngestionListTable/IngestionStatusCount/IngestionStatusCount';
import PipelineActions from '../../../Settings/Services/Ingestion/IngestionListTable/PipelineActions/PipelineActions';
import { IngestionRecentRuns } from '../../../Settings/Services/Ingestion/IngestionRecentRun/IngestionRecentRuns.component';

const TestSuitePipelineFormDrawer = withSuspenseFallback(
  lazy(
    () =>
      import('../../AddDataQualityTest/components/TestSuitePipelineFormDrawer')
  )
);

interface Props {
  // Hosts own the outer spacing; the tab sets none of its own.
  className?: string;
  testSuite: TableType['testSuite'] | TestSuite;
  deleted?: boolean;
  showAddPipelineButton?: boolean;
  // Lets a host with its own add drawer (and toolbar button) take over Add.
  onAddPipeline?: () => void;
  // Reports the pipeline total after each load or delete, so a host that shows
  // its own count or toolbar action stays in sync with the list.
  onPipelinesChange?: (total: number) => void;
}

interface SelectedRowDetails {
  id: string;
  name: string;
  state: string;
}

interface PipelineTableRow extends IngestionPipeline {
  runId?: string;
  runStatus?: StepSummary;
  pipelinePermissions?: OperationPermission;
}

const TestSuitePipelineTab = ({
  className,
  testSuite,
  deleted,
  showAddPipelineButton = true,
  onAddPipeline,
  onPipelinesChange,
}: Props) => {
  const airflowInformation = useAirflowStatus();
  const { t } = useTranslation();
  const testSuiteFQN = testSuite?.fullyQualifiedName ?? testSuite?.name ?? '';

  const { permissions, getEntityPermissionByFqn } = usePermissionProvider();
  const pipelinePaging = usePaging();
  const {
    currentPage,
    handlePageChange,
    handlePageSizeChange,
    handlePagingChange,
    pageSize,
    paging,
    showPagination,
  } = pipelinePaging;

  const [isLoading, setIsLoading] = useState(true);
  const [isConfirmationModalOpen, setIsConfirmationModalOpen] = useState(false);
  const [testSuitePipelines, setTestSuitePipelines] = useState<
    IngestionPipeline[]
  >([]);
  const [pipelineIdToFetchStatus, setPipelineIdToFetchStatus] =
    useState<string>();
  const [ingestionPipelinePermissions, setIngestionPipelinePermissions] =
    useState<Map<string, OperationPermission>>();
  const permissionFetchId = useRef(0);
  const hasLoadedPipelinesRef = useRef(false);
  const [pipelineDrawer, setPipelineDrawer] = useState<{
    open: boolean;
    pipeline?: IngestionPipeline;
  }>({ open: false });
  const [deleteSelection, setDeleteSelection] = useState<SelectedRowDetails>({
    id: '',
    name: '',
    state: '',
  });

  const { isAirflowAvailable, isFetchingStatus, platform } = airflowInformation;

  const isPlatformDisabled = useMemo(() => platform === DISABLED, [platform]);

  const createPermission = useMemo(
    () =>
      !deleted &&
      checkPermission(
        Operation.Create,
        ResourceEntity.INGESTION_PIPELINE,
        permissions
      ),
    [deleted, permissions]
  );

  const handlePipelineIdToFetchStatus = useCallback((pipelineId?: string) => {
    setPipelineIdToFetchStatus(pipelineId);
  }, []);

  const getAllIngestionWorkflows = useCallback(
    async (pagingValue?: Omit<Paging, 'total'>, limit?: number) => {
      try {
        setIsLoading(true);
        const response = await getIngestionPipelines({
          arrQueryFields: [
            TabSpecificField.OWNERS,
            TabSpecificField.PIPELINE_STATUSES,
          ],
          testSuite: testSuiteFQN,
          pipelineType: [PipelineType.TestSuite],
          paging: pagingValue,
          limit: limit ?? pageSize,
        });
        setTestSuitePipelines(response.data);
        handlePagingChange(response.paging);
        hasLoadedPipelinesRef.current = true;
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsLoading(false);
      }
    },
    [testSuiteFQN, pageSize, handlePagingChange]
  );

  const fetchIngestionPipelineExtraDetails = useCallback(async () => {
    if (!testSuitePipelines.length) {
      setIngestionPipelinePermissions(new Map<string, OperationPermission>());

      return;
    }

    permissionFetchId.current += 1;
    const fetchId = permissionFetchId.current;

    const permissionPromises = testSuitePipelines.map((item) =>
      getEntityPermissionByFqn(
        ResourceEntity.INGESTION_PIPELINE,
        item.fullyQualifiedName ?? ''
      )
    );

    const permissionResponse = await Promise.allSettled(permissionPromises);

    if (fetchId !== permissionFetchId.current) {
      return;
    }

    const permissionData = permissionResponse.reduce((acc, cv, index) => {
      if (cv.status === 'fulfilled') {
        acc.set(testSuitePipelines[index]?.name ?? '', cv.value);
      }

      return acc;
    }, new Map<string, OperationPermission>());

    setIngestionPipelinePermissions(permissionData);
  }, [testSuitePipelines, getEntityPermissionByFqn]);

  const handlePipelinePageChange = useCallback(
    ({ cursorType, currentPage: page }: PagingHandlerParams) => {
      if (cursorType) {
        getAllIngestionWorkflows(
          { [cursorType]: paging[cursorType] },
          pageSize
        );
        handlePageChange(page);
      }
    },
    [getAllIngestionWorkflows, paging, pageSize, handlePageChange]
  );

  const handleAddPipeline = () => {
    if (onAddPipeline) {
      onAddPipeline();

      return;
    }
    setPipelineDrawer({ open: true });
  };

  const handleEditPipeline = useCallback(
    (fqn: string) =>
      setPipelineDrawer({
        open: true,
        pipeline: testSuitePipelines.find(
          (pipeline) => pipeline.fullyQualifiedName === fqn
        ),
      }),
    [testSuitePipelines]
  );

  const handlePipelineSaved = useCallback(
    () => getAllIngestionWorkflows(undefined, pageSize),
    [getAllIngestionWorkflows, pageSize]
  );

  const handleEnableDisableIngestion = useCallback(async (id: string) => {
    try {
      const { data } = await enableDisableIngestionPipelineById(id);
      if (data.id) {
        setTestSuitePipelines((list) =>
          list.map((row) =>
            row.id === id ? { ...row, enabled: data.enabled } : row
          )
        );
      }
    } catch (error) {
      showErrorToast(error as AxiosError, t('server.unexpected-response'));
    }
  }, []);

  const handleTriggerIngestion = useCallback(
    async (id: string, displayName: string) => {
      try {
        await triggerIngestionPipelineById(id);
        showSuccessToast('Pipeline triggered successfully');

        setPipelineIdToFetchStatus(id);
      } catch {
        showErrorToast(
          t('server.ingestion-workflow-operation-error', {
            operation: 'triggering',
            displayName,
          })
        );
      }
    },
    []
  );

  const handleDeployIngestion = useCallback(
    async (id: string, displayName: string) => {
      try {
        await deployIngestionPipelineById(id);
        showSuccessToast(
          t('message.pipeline-action-success-message', {
            action: t('label.deployed-lowercase'),
          })
        );

        setPipelineIdToFetchStatus(id);
      } catch (error) {
        showErrorToast(
          error as AxiosError,
          t('server.ingestion-workflow-operation-error', {
            operation: 'updating',
            displayName,
          })
        );
      }
    },
    []
  );

  const deleteIngestion = useCallback(
    async (id: string, displayName: string) => {
      try {
        await deleteIngestionPipelineById(id);
        setTestSuitePipelines((pipelines) =>
          pipelines.filter((ing) => ing.id !== id)
        );
        handlePagingChange((prevData) => ({
          ...prevData,
          total: prevData.total > 0 ? prevData.total - 1 : 0,
        }));
        showSuccessToast(
          t('message.pipeline-action-success-message', {
            action: t('label.deleted-lowercase'),
          })
        );
      } catch (error) {
        showErrorToast(
          error as AxiosError,
          t('server.ingestion-workflow-operation-error', {
            operation: t('label.deleting-lowercase'),
            displayName,
          })
        );
      }
    },
    [handlePagingChange]
  );

  const handleCancelConfirmationModal = useCallback(() => {
    setIsConfirmationModalOpen(false);
    setDeleteSelection({ id: '', name: '', state: '' });
  }, []);

  const handleDelete = useCallback(
    async (id: string, displayName: string) => {
      try {
        setDeleteSelection({ id, name: displayName, state: 'waiting' });
        await deleteIngestion(id, displayName);
      } finally {
        handleCancelConfirmationModal();
      }
    },
    [deleteIngestion, handleCancelConfirmationModal]
  );

  const handleDeleteConfirm = useCallback(async () => {
    await handleDelete(deleteSelection.id, getEntityName(deleteSelection));
  }, [handleDelete, deleteSelection]);

  const dataSource = useMemo<PipelineTableRow[]>(() => {
    const sortedByTestCaseLength = sortBy(testSuitePipelines, (pipeline) => {
      const length = pipeline?.sourceConfig?.config?.testCases?.length;

      return length ? length : -Infinity;
    });

    return sortedByTestCaseLength.map((pipeline) => ({
      ...pipeline,
      key: pipeline.name,
      runStatus: pipeline.pipelineStatuses?.[0]?.status?.[0],
      runId: pipeline.pipelineStatuses?.[0]?.runId,
      pipelinePermissions: ingestionPipelinePermissions?.get(pipeline.name),
    }));
  }, [testSuitePipelines, ingestionPipelinePermissions]);

  const isAddPipelineButtonVisible = useMemo(
    () => !deleted && showAddPipelineButton && dataSource.length > 0,
    [deleted, showAddPipelineButton, dataSource.length]
  );

  const emptyPlaceholder = useMemo(
    () =>
      testSuite ? (
        <Box className="tw:relative tw:min-h-80 tw:w-full">
          <NoDataPlaceholder
            actions={
              createPermission
                ? [
                    {
                      key: 'add-pipeline',
                      label: t('label.add-entity', {
                        entity: t('label.pipeline'),
                      }),
                      color: 'primary' as const,
                      iconLeading: Plus,
                      onPress: handleAddPipeline,
                    },
                  ]
                : undefined
            }
            description={t('message.no-table-pipeline')}
            icon={<Dataflow03 className="tw:text-fg-brand-primary" />}
            title={t('message.no-pipelines-yet')}
          />
        </Box>
      ) : (
        <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
          <NoDataPlaceholder
            data-testid="no-data-placeholder"
            description={t('message.no-test-suite-table-pipeline')}
          />
        </div>
      ),
    [testSuite, createPermission, t]
  );

  const ingestionDeleteMessage = useMemo(
    () => (
      <Transi18next
        i18nKey="message.permanently-delete-ingestion-pipeline"
        renderElement={
          <span className="font-medium" data-testid="entityName" />
        }
        values={{
          entityName: getEntityName(deleteSelection),
        }}
      />
    ),
    [deleteSelection]
  );

  useEffect(() => {
    getAllIngestionWorkflows(undefined, pageSize);
  }, [pageSize]);

  useEffect(() => {
    fetchIngestionPipelineExtraDetails();
  }, [fetchIngestionPipelineExtraDetails]);

  useEffect(() => {
    // Until a load succeeds, paging.total is usePaging's default 0, which
    // would overwrite the host's own count (e.g. after a failed fetch).
    if (!isLoading && hasLoadedPipelinesRef.current) {
      onPipelinesChange?.(paging.total);
    }
  }, [isLoading, paging.total]);

  if (!isAirflowAvailable && !(isLoading || isFetchingStatus)) {
    return <AirflowSetupGuide />;
  }

  return (
    <Box
      className={classNames('test-suite-pipeline-tab', className)}
      direction="col"
      gap={4}>
      {isAddPipelineButtonVisible && (
        <Box justify="end">
          <Button data-testid="add-pipeline-button" onPress={handleAddPipeline}>
            {t('label.add-entity', { entity: t('label.pipeline') })}
          </Button>
        </Box>
      )}
      <TableCard.Root>
        <Table
          aria-label={t('label.pipeline')}
          data-testid="ingestion-list-table">
          <Table.Header
            columns={[
              { id: 'name', name: t('label.name') },
              {
                id: 'testCases',
                name: t('label.test-case-plural'),
                headerContent: (
                  <Tooltip
                    placement="top"
                    title={t('message.test-case-count-info')}>
                    <TooltipTrigger
                      className="tw:flex tw:items-center tw:text-fg-quaternary tw:transition tw:duration-100 tw:ease-linear tw:hover:text-fg-quaternary_hover tw:focus:text-fg-quaternary_hover"
                      data-testid="test-cases-info-tooltip-trigger">
                      <HelpCircle
                        className="tw:size-3"
                        data-testid="test-cases-info-tooltip-icon"
                      />
                    </TooltipTrigger>
                  </Tooltip>
                ),
              },
              { id: 'count', name: t('label.count') },
              { id: 'schedule', name: t('label.schedule') },
              { id: 'recentRuns', name: t('label.recent-run-plural') },
              { id: 'status', name: t('label.status') },
              { id: 'actions', name: t('label.action-plural') },
            ]}>
            {(column) => (
              <Table.Head
                id={column.id}
                isRowHeader={column.id === 'name'}
                key={column.id}
                label={column.name}>
                {column.headerContent}
              </Table.Head>
            )}
          </Table.Header>

          <Table.Body
            items={isLoading ? [] : dataSource}
            renderEmptyState={() =>
              isLoading ? (
                <div
                  className="tw:p-4"
                  data-testid="pipeline-table-loading-skeletons">
                  {getSkeletonMockData(5).map((skeletonId) => (
                    <Skeleton
                      className="tw:mb-2"
                      height={40}
                      key={skeletonId}
                      width="100%"
                    />
                  ))}
                </div>
              ) : (
                emptyPlaceholder
              )
            }>
            {(item) => {
              const record = item;
              const testCasesCount =
                record?.sourceConfig?.config?.testCases?.length ??
                t('label.all');

              const permissions = record.pipelinePermissions;

              return (
                <Table.Row
                  data-row-key={record.fullyQualifiedName}
                  id={record.id}
                  key={record.id}>
                  <Table.Cell className="tw:align-middle tw:w-full tw:min-w-56">
                    {renderNameField()(record.name, record)}
                  </Table.Cell>

                  <Table.Cell className="tw:align-middle tw:w-36">
                    <span data-testid={`test-case-count-${record.name}`}>
                      {testCasesCount}
                    </span>
                  </Table.Cell>

                  <Table.Cell className="tw:align-middle tw:w-44">
                    <IngestionStatusCount
                      runId={record.runId}
                      summary={record.runStatus}
                    />
                  </Table.Cell>

                  <Table.Cell className="tw:align-middle tw:w-44 tw:max-w-44">
                    {renderScheduleField(record.name, record)}
                  </Table.Cell>

                  <Table.Cell className="tw:align-middle tw:w-44">
                    <IngestionRecentRuns
                      appRuns={record.pipelineStatuses}
                      classNames="align-middle"
                      fetchStatus={false}
                      handlePipelineIdToFetchStatus={
                        handlePipelineIdToFetchStatus
                      }
                      ingestion={record}
                      pipelineIdToFetchStatus={pipelineIdToFetchStatus}
                    />
                  </Table.Cell>

                  <Table.Cell className="tw:align-middle tw:w-28">
                    {renderStatusField(record.name, record)}
                  </Table.Cell>

                  <Table.Cell className="tw:align-middle tw:w-60">
                    {isFetchingStatus && <ButtonSkeleton size="default" />}
                    {!isFetchingStatus &&
                      isPlatformDisabled &&
                      NO_DATA_PLACEHOLDER}
                    {!isFetchingStatus && !isPlatformDisabled && (
                      <PipelineActions
                        deployIngestion={handleDeployIngestion}
                        handleDeleteSelection={(row) => setDeleteSelection(row)}
                        handleEditClick={handleEditPipeline}
                        handleEnableDisableIngestion={
                          handleEnableDisableIngestion
                        }
                        handleIsConfirmationModalOpen={
                          setIsConfirmationModalOpen
                        }
                        ingestionPipelinePermissions={permissions}
                        pipeline={record}
                        serviceCategory={ServiceCategory.DATABASE_SERVICES}
                        serviceName={getServiceFromTestSuiteFQN(testSuiteFQN)}
                        triggerIngestion={handleTriggerIngestion}
                        onIngestionWorkflowsUpdate={getAllIngestionWorkflows}
                      />
                    )}
                  </Table.Cell>
                </Table.Row>
              );
            }}
          </Table.Body>
        </Table>

        {showPagination && paging.total > 0 && (
          <NextPrevious
            currentPage={currentPage}
            isLoading={isLoading}
            pageSize={pageSize}
            paging={paging}
            pagingHandler={handlePipelinePageChange}
            onShowSizeChange={handlePageSizeChange}
          />
        )}
      </TableCard.Root>

      <DeleteModal
        entityTitle={getEntityName(deleteSelection)}
        isDeleting={deleteSelection.state === 'waiting'}
        message={ingestionDeleteMessage}
        open={isConfirmationModalOpen}
        onCancel={handleCancelConfirmationModal}
        onDelete={handleDeleteConfirm}
      />

      <TestSuitePipelineFormDrawer
        ingestionPipeline={pipelineDrawer.pipeline}
        open={pipelineDrawer.open}
        testSuite={testSuite}
        // Keep the pipeline while the drawer slides out, so an edit drawer does
        // not flip to its Add title mid-animation; Add clears it on open.
        onClose={() => setPipelineDrawer((prev) => ({ ...prev, open: false }))}
        onSuccess={handlePipelineSaved}
      />
    </Box>
  );
};

export default TestSuitePipelineTab;
