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
  Alert,
  Badge,
  Box,
  Button,
  ButtonUtility,
  Card,
  Dialog,
  Modal,
  ModalOverlay,
  ProgressBar,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  CheckCircle,
  ChevronRight,
  Download01,
  File06,
  FilterLines,
  Plus,
  RefreshCcw01,
  RefreshCw01,
  StopCircle,
  XClose,
} from '@openmetadata/ui-core-components/icons';

import { AxiosError } from 'axios';
import { capitalize, isEmpty, startCase } from 'lodash';
import { unparse } from 'papaparse';
import {
  Fragment,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import type {
  Column,
  ColumnOrColumnGroup,
  RenderCellProps,
} from 'react-data-grid';
import { useTranslation } from 'react-i18next';
import { usePapaParse } from 'react-papaparse';
import { useLocation, useNavigate } from 'react-router-dom';
import BulkEditEntity from '../../../components/BulkEditEntity/BulkEditEntity.component';
import {
  BULK_EDIT_OPERATION_KEY,
  filterBulkEditRows,
  getBulkEditRenderedColumns,
} from '../../../components/BulkEditEntity/BulkEditEntity.utils';
import Banner from '../../../components/common/Banner/Banner';
import { LazyDataGrid } from '../../../components/common/DataGrid/LazyDataGrid';
import { CSV_JOBS_REFRESH_EVENT } from '../../../components/common/EntityImport/CsvJobsTray/CsvJobsTray.constants';
import CsvUploadChecks from '../../../components/common/EntityImport/CsvUploadChecks/CsvUploadChecks';
import CsvWorkflowHeader from '../../../components/common/EntityImport/CsvWorkflowHeader/CsvWorkflowHeader.component';
import { ImportStatus } from '../../../components/common/EntityImport/ImportStatus/ImportStatus.component';
import {
  OperationBadge,
  OperationSummary,
} from '../../../components/common/EntityImport/OperationCell/OperationCell.component';
import { TitleBreadcrumbProps } from '../../../components/common/TitleBreadcrumb/TitleBreadcrumb.interface';
import { DataAssetsHeaderProps } from '../../../components/DataAssets/DataAssetsHeader/DataAssetsHeader.interface';
import { ProfilerTabPath } from '../../../components/Database/Profiler/ProfilerDashboard/profilerDashboard.interface';
import PageLayoutV1 from '../../../components/PageLayoutV1/PageLayoutV1';
import UploadFile from '../../../components/UploadFile/UploadFile';
import {
  ENTITY_IMPORT_STEPS,
  VALIDATION_STEP,
} from '../../../constants/BulkImport.constant';
import { WILD_CARD_CHAR } from '../../../constants/char.constants';
import { ROUTES, SOCKET_EVENTS } from '../../../constants/constants';
import { useWebSocketConnector } from '../../../context/WebSocketProvider/WebSocketProvider';
import { EntityTabs, EntityType } from '../../../enums/entity.enum';
import { CSVImportResult } from '../../../generated/type/csvImportResult';
import { useEntityRules } from '../../../hooks/useEntityRules';
import { useFqn } from '../../../hooks/useFqn';
import { useGridEditController } from '../../../hooks/useGridEditController';
import { usePollingEffect } from '../../../hooks/usePollingEffect';
import { CSVImportAsyncResponse } from '../../../interface/entity/csv.interface';
import {
  cancelCsvAsyncJob,
  CsvAsyncJob,
  CsvDocumentation,
  getCsvAsyncJob,
  getCsvAsyncJobs,
  getCsvDocumentation,
  isPollableCsvAsyncJobId,
  resolveCsvImportResult,
} from '../../../rest/csvAPI';
import {
  getCsvHeaderKey,
  getEntityColumnsAndDataSourceFromCSV,
  getImportOperation,
  getImportOperationRowClass,
  getImportOperationSummary,
  IMPORT_OPERATIONS,
  IMPORT_OPERATION_COLUMN_KEY,
  isMetricBulkEditHiddenColumn,
} from '../../../utils/CSV/CSV.utils';
import {
  COLUMNS_WIDTH,
  getCsvGridRowHeight,
  getCSVStringFromColumnsAndDataSource,
  getFailedImportRowIds,
  restoreFormula,
} from '../../../utils/CSV/CSVPureUtils';
import {
  getCsvUploadExpectations,
  NormalizedCsvUpload,
} from '../../../utils/CSV/CsvUpload.utils';
import { readCsvUpload } from '../../../utils/CSV/CsvUploadReader';
import csvUtilsClassBase from '../../../utils/CSV/CSVUtilsClassBase';
import entityBulkEditConfigClassBase, {
  BulkEditListingScope,
} from '../../../utils/CSV/EntityBulkEditConfigClassBase';
import {
  getBulkEntityNavigationPath,
  isBulkEditRoute,
} from '../../../utils/EntityBulkEdit/EntityBulkEditUtils';
import {
  getBulkEntityBreadcrumbList,
  getImportedEntityType,
  getImportValidateAPIEntityType,
  validateCsvString,
} from '../../../utils/EntityImport/EntityImportUtils';
import entityUtilClassBase from '../../../utils/EntityUtilClassBase';
import { downloadCsv } from '../../../utils/Export/ExportUtils';
import observabilityRouterClassBase from '../../../utils/ObservabilityRouterClassBase';
import {
  getEntityDetailsPath,
  getTestSuitePath,
} from '../../../utils/RouterUtils';
import {
  showErrorToast,
  showSuccessToast,
  showWarningToast,
} from '../../../utils/ToastUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import { DataQualityPageTabs } from '../../DataQuality/DataQualityPage.interface';
import './bulk-entity-import-page.less';
import {
  BulkEntityImportLocationState,
  CSVImportAsyncWebsocketResponse,
  CSVImportJobType,
} from './BulkEntityImportPage.interface';
import {
  getPolledImportJobUpdate,
  IMPORT_JOB_POLL_INTERVAL_MS,
  isImportJobEndStatus,
} from './BulkEntityImportPage.utils';

interface SelectedCsvFile {
  content: string;
  name: string;
  rowCount: number;
  sizeLabel: string;
  // What the browser fixed in the file and the rows it already knows will fail.
  upload?: NormalizedCsvUpload;
}

type CsvProcessingStage = 'done' | 'active' | 'pending';

const CSV_FILE_SIZE_UNITS = ['B', 'KB', 'MB', 'GB'];

const getCsvFileSizeLabel = (bytes = 0) => {
  if (!bytes) {
    return `0 ${CSV_FILE_SIZE_UNITS[0]}`;
  }

  const unitIndex = Math.min(
    Math.floor(Math.log(bytes) / Math.log(1024)),
    CSV_FILE_SIZE_UNITS.length - 1
  );
  const normalizedSize = bytes / 1024 ** unitIndex;

  return `${normalizedSize.toFixed(unitIndex === 0 ? 0 : 1)} ${
    CSV_FILE_SIZE_UNITS[unitIndex]
  }`;
};

// Extracted so the TEST_CASE breadcrumb branches don't add to the cyclomatic
// complexity of the `breadcrumbList` memo that calls this.
const getTestCaseBreadcrumbList = (
  breadcrumbEntityType: EntityType,
  entity: NonNullable<DataAssetsHeaderProps['dataAsset']>,
  isBulkEdit: boolean,
  t: (key: string, options?: Record<string, unknown>) => string
): TitleBreadcrumbProps['titleLinks'] | undefined => {
  if (breadcrumbEntityType === EntityType.TABLE) {
    return getBulkEntityBreadcrumbList(EntityType.TABLE, entity, isBulkEdit, [
      {
        name: t('label.data-quality'),
        url: getEntityDetailsPath(
          EntityType.TABLE,
          entity.fullyQualifiedName ?? '',
          EntityTabs.PROFILER,
          ProfilerTabPath.DATA_QUALITY
        ),
      },
    ]);
  }

  if (breadcrumbEntityType === EntityType.TEST_SUITE) {
    return [
      {
        name: t('label.test-suite-plural'),
        url: observabilityRouterClassBase.getDataQualityPagePath(
          DataQualityPageTabs.TEST_SUITES
        ),
      },
      {
        name: entity.displayName ?? entity.name ?? '',
        url: getTestSuitePath(entity.fullyQualifiedName ?? ''),
      },
    ];
  }

  return undefined;
};

// Extracted so this check doesn't add to the cyclomatic complexity of the
// websocket-response handler that calls it.
const isAbortedOrEmptyFailureImport = (importResults?: CSVImportResult) =>
  ['aborted'].includes(importResults?.status ?? '') ||
  (importResults?.status === 'failure' &&
    (importResults?.numberOfRowsProcessed ?? 0) === 0);

// Extracted so this ternary doesn't add to the cyclomatic complexity of the
// footer-rendering code that calls it.
const getImportNextButtonLabel = (
  activeStep: VALIDATION_STEP,
  isRichGridImport: boolean,
  t: (key: string, options?: Record<string, unknown>) => string
) => {
  if (activeStep === VALIDATION_STEP.EDIT_VALIDATE && isRichGridImport) {
    return `${t('label.start')} ${t('label.import')}`;
  }

  if (activeStep === VALIDATION_STEP.UPDATE) {
    return t('label.update');
  }

  return t('label.next');
};

// Extracted so these checks don't add to the cyclomatic complexity of the
// active-job-banner render function that calls them.
const getActiveJobBannerType = (
  job: CSVImportJobType
): 'error' | 'info' | 'success' => {
  if (job.error) {
    return 'error';
  }
  if (job.status === 'IN_PROGRESS') {
    return 'info';
  }

  return 'success';
};

const getActiveJobBannerMessage = (job: CSVImportJobType) =>
  job.error ?? job.message ?? '';

const isActiveJobBannerLoading = (job: CSVImportJobType) =>
  isEmpty(job.error) && job.status !== 'IN_PROGRESS';

const shouldShowActiveJobProgress = (job: CSVImportJobType) =>
  job.status === 'IN_PROGRESS' && job.total !== undefined && job.total > 0;

const getActiveJobProgressValue = (job: CSVImportJobType) =>
  Math.round(((job.progress ?? 0) / (job.total ?? 0)) * 100);

const BulkEntityImportPage = () => {
  const location = useLocation();
  const { socket } = useWebSocketConnector();
  const [activeAsyncImportJob, setActiveAsyncImportJob] =
    useState<CSVImportJobType>();
  const activeAsyncImportJobRef = useRef<CSVImportJobType>();
  const pendingImportWebsocketResponsesRef = useRef(
    new Map<string, CSVImportAsyncWebsocketResponse>()
  );
  const handleImportWebsocketResponseRef =
    useRef<(response: CSVImportAsyncWebsocketResponse) => void>();
  // The websocket and the status poll can both report the end of a job; it is handled once.
  const endedImportJobIdRef = useRef<string>();
  // This ref is used to track the bulk action processing for the Current/Active Page or Tab
  const isBulkActionProcessingRef = useRef<{
    isProcessing: boolean;
    entityType?: EntityType;
  }>({
    isProcessing: false,
    entityType: undefined,
  });

  const sourceEntityTypeFromURL = useMemo(() => {
    const params = new URLSearchParams(location.search);
    const sourceType = params.get('sourceEntityType');

    return sourceType === EntityType.TABLE ||
      sourceType === EntityType.TEST_SUITE
      ? sourceType
      : undefined;
  }, [location.search]);

  const routeState = useMemo(
    () => location.state as BulkEntityImportLocationState | null,
    [location.state]
  );

  const metricBulkEditScope = routeState?.metricBulkEditScope;
  const selectedMetricNamesForBulkEdit = useMemo(
    () => routeState?.selectedMetricNames ?? [],
    [routeState]
  );

  const [activeStep, setActiveStep] = useState<VALIDATION_STEP>(
    VALIDATION_STEP.UPLOAD
  );
  const activeStepRef = useRef<VALIDATION_STEP>(VALIDATION_STEP.UPLOAD);
  const { t } = useTranslation();
  const { entityType } = useRequiredParams<{ entityType: EntityType }>();
  const { fqn } = useFqn();
  const [isValidating, setIsValidating] = useState(false);
  const { entityRules } = useEntityRules(entityType);
  const canAddMultipleUserOwners = entityRules.canAddMultipleUserOwners;
  const canAddMultipleTeamOwner = entityRules.canAddMultipleTeamOwner;

  const translatedSteps = useMemo(
    () =>
      ENTITY_IMPORT_STEPS.map((step) => ({
        ...step,
        name: startCase(t(step.name)),
      })),
    [t]
  );
  const [validationData, setValidationData] = useState<CSVImportResult>();
  // What the last validation was given, so its result rows map back to grid rows.
  const [validatedSubmission, setValidatedSubmission] = useState<{
    csv: string;
    rowIds?: string[];
  }>();
  const [columns, setColumns] = useState<Column<Record<string, string>>[]>([]);
  const [dataSource, setDataSource] = useState<Record<string, string>[]>([]);
  const navigate = useNavigate();
  const { readString } = usePapaParse();
  const [validateCSVData, setValidateCSVData] = useState<{
    columns: Column<Record<string, string>>[];
    dataSource: Record<string, string>[];
  }>();

  const [entity, setEntity] = useState<DataAssetsHeaderProps['dataAsset']>();
  const [sourceEntityType, setSourceEntityType] = useState<EntityType>();
  const [csvDocumentation, setCsvDocumentation] = useState<CsvDocumentation>();
  const [isColumnReferenceOpen, setIsColumnReferenceOpen] = useState(false);
  const [rowFilter, setRowFilter] = useState<'all' | 'failed'>('all');
  const [initialDataSource, setInitialDataSource] = useState<
    Record<string, string>[]
  >([]);
  const [csvJobs, setCsvJobs] = useState<CsvAsyncJob[]>([]);
  const [isCancellingJob, setIsCancellingJob] = useState(false);
  const [selectedCsvFile, setSelectedCsvFile] = useState<SelectedCsvFile>();
  const [editingRowHeight, setEditingRowHeight] = useState<{
    rowIdx: number;
    height: number;
  } | null>(null);
  const [activeImportLogLines, setActiveImportLogLines] = useState<string[]>(
    []
  );

  const handleEditCellHeightChange = useCallback(
    (rowIdx: number, height: number | null) => {
      setEditingRowHeight(height === null ? null : { rowIdx, height });
    },
    []
  );
  const [bulkEditLoadState, setBulkEditLoadState] = useState({
    isLoading: Boolean(metricBulkEditScope),
    loadedCount: 0,
    matchedCount: 0,
  });

  const effectiveSourceEntityType = useMemo(() => {
    return sourceEntityType ?? sourceEntityTypeFromURL;
  }, [sourceEntityType, sourceEntityTypeFromURL]);

  const isBulkEdit = useMemo(
    () => isBulkEditRoute(location.pathname),
    [location]
  );
  const bulkEditConfig = entityBulkEditConfigClassBase.getConfig(entityType);
  const isRichGridImport = useMemo(
    () => !isBulkEdit && Boolean(bulkEditConfig?.richGrid),
    [isBulkEdit, bulkEditConfig]
  );
  const shouldUseRichEditorGrid = useMemo(
    () => isBulkEdit || isRichGridImport,
    [isBulkEdit, isRichGridImport]
  );

  // The router carries the metric-flavored scope shape; the listing pipeline
  // consumes the generic registry shape.
  const effectiveBulkEditScope = useMemo<
    BulkEditListingScope | undefined
  >(() => {
    const supportsListing = Boolean(
      bulkEditConfig?.fetchBulkEditGridFromListing
    );
    if (!supportsListing || !isBulkEdit || fqn !== WILD_CARD_CHAR) {
      return undefined;
    }

    if (metricBulkEditScope) {
      return metricBulkEditScope.mode === 'selected'
        ? {
            mode: 'selected',
            ids: metricBulkEditScope.metricIds,
            names: metricBulkEditScope.metricNames,
            filters: metricBulkEditScope.filters,
          }
        : { mode: 'filtered', filters: metricBulkEditScope.filters };
    }

    return { mode: 'filtered', filters: {} };
  }, [bulkEditConfig, fqn, isBulkEdit, metricBulkEditScope]);

  const isListingBulkEdit = Boolean(effectiveBulkEditScope);
  const importUploadConfig = bulkEditConfig?.importUpload;

  const importedEntityType = useMemo(
    () => getImportedEntityType(entityType),
    [entityType]
  );

  const shouldShowCsvColumn = useCallback(
    (columnKey: string) =>
      !csvUtilsClassBase.hideImportsColumnList().includes(columnKey) &&
      !isMetricBulkEditHiddenColumn(
        columnKey,
        importedEntityType,
        shouldUseRichEditorGrid
      ),
    [importedEntityType, shouldUseRichEditorGrid]
  );

  const filterColumns = useMemo(
    () => columns?.filter((col) => shouldShowCsvColumn(col.key ?? '')),
    [columns, shouldShowCsvColumn]
  );

  const shouldRenderMetricImportEditor = useMemo(
    () => isRichGridImport && activeStep === VALIDATION_STEP.EDIT_VALIDATE,
    [isRichGridImport, activeStep]
  );

  const shouldRenderBulkEditView = useMemo(
    () => isBulkEdit || shouldRenderMetricImportEditor,
    [isBulkEdit, shouldRenderMetricImportEditor]
  );

  const [bulkEditSearchText, setBulkEditSearchText] = useState('');
  const bulkEditGridRows = useMemo(
    () =>
      shouldRenderBulkEditView
        ? filterBulkEditRows(dataSource, bulkEditSearchText)
        : dataSource,
    [bulkEditSearchText, dataSource, shouldRenderBulkEditView]
  );

  // The bulk edit grid renders an operation column and frozen columns first;
  // the controller maps aria-colindex to a column, so it needs that order.
  const gridEditColumns = useMemo(
    () =>
      shouldRenderBulkEditView
        ? getBulkEditRenderedColumns(filterColumns, {
            key: BULK_EDIT_OPERATION_KEY,
            name: '',
            editable: false,
          })
        : filterColumns,
    [filterColumns, shouldRenderBulkEditView]
  );

  const handleClipboardError = useCallback(
    () => showErrorToast(t('message.clipboard-not-available')),
    [t]
  );

  const {
    handleCopy,
    handlePaste: actualHandlePaste,
    pushToUndoStack,
    handleOnRowsChange,
    setGridContainer,
    handleAddRow,
  } = useGridEditController({
    dataSource,
    setDataSource,
    columns: gridEditColumns,
    rows: bulkEditGridRows,
    onClipboardError: handleClipboardError,
  });

  const bulkEditChangeSummary = useMemo(() => {
    const editableColumnKeys = filterColumns
      .filter((column) => column.editable)
      .map((column) => column.key);
    // Diff against the original row by its stable id, not its array index, so
    // adding/reordering rows can never misalign the changed-cell diff sent to
    // the server.
    const initialRowById = new Map(
      initialDataSource.map((row) => [row.id, row])
    );
    const changedCellKeysByRowId: Record<string, string[]> = {};
    const changedDataSource: Record<string, string>[] = [];
    let changedCellCount = 0;

    dataSource.forEach((row, index) => {
      const initialRow = initialRowById.get(row.id) ?? {};
      const changedKeys = editableColumnKeys.filter(
        (key) => String(row[key] ?? '') !== String(initialRow[key] ?? '')
      );

      if (changedKeys.length) {
        changedCellKeysByRowId[row.id ?? `${index}`] = changedKeys;
        changedCellCount += changedKeys.length;
        changedDataSource.push(row);
      }
    });

    return {
      changedCellCount,
      changedCellKeysByRowId,
      changedDataSource,
      changedRowCount: changedDataSource.length,
    };
  }, [dataSource, filterColumns, initialDataSource]);

  const handlePaste = actualHandlePaste as unknown as () => Record<
    string,
    string
  >;

  const fetchEntityData = useCallback(async () => {
    if (fqn === WILD_CARD_CHAR) {
      setEntity(undefined);
      setSourceEntityType(undefined);

      return;
    }

    if (entityType === EntityType.TEST_CASE) {
      if (sourceEntityTypeFromURL) {
        try {
          const response = await entityUtilClassBase.getEntityByFqn(
            sourceEntityTypeFromURL,
            fqn
          );
          setEntity(response as DataAssetsHeaderProps['dataAsset']);
          setSourceEntityType(sourceEntityTypeFromURL);
        } catch (error) {
          showErrorToast(
            error as AxiosError,
            t('server.entity-fetch-error', { entity: entityType })
          );
        }
      }
    } else {
      try {
        const response = await entityUtilClassBase.getEntityByFqn(
          entityType,
          fqn
        );
        setEntity(response as DataAssetsHeaderProps['dataAsset']);
        setSourceEntityType(entityType);
      } catch (error) {
        showErrorToast(
          error as AxiosError,
          t('server.entity-fetch-error', { entity: entityType })
        );
      }
    }
  }, [entityType, fqn, t, sourceEntityTypeFromURL]);

  const breadcrumbList: TitleBreadcrumbProps['titleLinks'] = useMemo(() => {
    if (fqn === WILD_CARD_CHAR) {
      if (entityType === EntityType.METRIC) {
        return [
          {
            name: t('label.metric-plural'),
            url: ROUTES.METRICS,
          },
        ];
      }

      return [
        {
          name: t('label.data-quality'),
          url: observabilityRouterClassBase.getDataQualityPagePath(
            DataQualityPageTabs.TEST_CASES
          ),
        },
      ];
    }

    if (!entity) {
      return [];
    }

    const breadcrumbEntityType = sourceEntityType ?? entityType;

    if (entityType === EntityType.TEST_CASE) {
      const testCaseBreadcrumb = getTestCaseBreadcrumbList(
        breadcrumbEntityType,
        entity,
        isBulkEdit,
        t
      );

      if (testCaseBreadcrumb) {
        return testCaseBreadcrumb;
      }
    }

    return getBulkEntityBreadcrumbList(
      breadcrumbEntityType,
      entity,
      isBulkEdit
    );
  }, [entityType, entity, isBulkEdit, fqn, sourceEntityType, t]);

  const entityDisplayName = useMemo(
    () =>
      t(`label.${entityType}`, {
        defaultValue: startCase(entityType),
      }),
    [entityType, t]
  );

  const entityPluralDisplayName = useMemo(
    () =>
      t(`label.${entityType}-plural`, {
        defaultValue: startCase(entityType),
      }),
    [entityType, t]
  );

  const requiredCsvHeaders = useMemo(
    () =>
      csvDocumentation?.headers
        ?.filter((header) => Boolean(header.required))
        .map((header) => header.name) ?? [],
    [csvDocumentation]
  );

  const csvUploadExpectations = useMemo(
    () => getCsvUploadExpectations(csvDocumentation, fqn),
    [csvDocumentation, fqn]
  );

  const activePersistedJob = useMemo(
    () => csvJobs.find((job) => job.jobId === activeAsyncImportJob?.jobId),
    [csvJobs, activeAsyncImportJob?.jobId]
  );

  const handleActiveStepChange = useCallback(
    (step: VALIDATION_STEP) => {
      setActiveStep(step);
      activeStepRef.current = step;
    },
    [setActiveStep, activeStepRef]
  );

  const handleResetImportJob = useCallback(() => {
    setActiveAsyncImportJob(undefined);
    activeAsyncImportJobRef.current = undefined;
    pendingImportWebsocketResponsesRef.current.clear();
    isBulkActionProcessingRef.current = {
      isProcessing: false,
      entityType: undefined,
    };
  }, [setActiveAsyncImportJob, activeAsyncImportJobRef]);

  const appendActiveImportLogLine = useCallback((message?: string) => {
    const trimmedMessage = message?.trim();

    if (!trimmedMessage) {
      return;
    }

    setActiveImportLogLines((logs) => {
      if (logs[0] === trimmedMessage) {
        return logs;
      }

      return [trimmedMessage, ...logs].slice(0, 200);
    });
  }, []);

  const activateRequestedImportJob = useCallback(
    (jobData: CSVImportJobType, response: CSVImportAsyncResponse) => {
      const activeJob = { ...jobData, ...response };

      setActiveAsyncImportJob(activeJob);
      activeAsyncImportJobRef.current = activeJob;
      isBulkActionProcessingRef.current = {
        isProcessing: false,
        entityType: undefined,
      };
      appendActiveImportLogLine(response.message);

      const pendingResponse = pendingImportWebsocketResponsesRef.current.get(
        response.jobId
      );
      pendingImportWebsocketResponsesRef.current.clear();
      if (pendingResponse) {
        handleImportWebsocketResponseRef.current?.(pendingResponse);
      }
    },
    [appendActiveImportLogLine]
  );

  const fetchCsvJobs = useCallback(async () => {
    try {
      const jobs = await getCsvAsyncJobs();
      setCsvJobs(jobs);
    } catch (error) {
      if ((error as AxiosError).response?.status !== 404) {
        showErrorToast(error as AxiosError);
      }
    }
  }, []);

  const hydrateBulkEditFromListing = useCallback(
    async (signal: AbortSignal) => {
      const fetchGrid = bulkEditConfig?.fetchBulkEditGridFromListing;
      if (
        !fetchGrid ||
        !effectiveBulkEditScope ||
        !csvDocumentation?.headers.length
      ) {
        return;
      }

      setBulkEditLoadState({
        isLoading: true,
        loadedCount: 0,
        matchedCount: 0,
      });

      const grid = await fetchGrid({
        scope: effectiveBulkEditScope,
        headers: csvDocumentation.headers,
        multipleOwner: {
          user: canAddMultipleUserOwners,
          team: canAddMultipleTeamOwner,
        },
        isBulkEdit,
        signal,
        onEditCellHeightChange: handleEditCellHeightChange,
        onProgress: (loadedCount, matchedCount) =>
          setBulkEditLoadState({
            isLoading: true,
            loadedCount,
            matchedCount,
          }),
      });

      if (signal.aborted) {
        return;
      }

      setColumns(grid.columns);
      setDataSource(grid.dataSource);
      setInitialDataSource(grid.dataSource.map((row) => ({ ...row })));
      setBulkEditLoadState({
        isLoading: false,
        loadedCount: grid.loadedCount,
        matchedCount: grid.matchedCount,
      });
      handleActiveStepChange(VALIDATION_STEP.EDIT_VALIDATE);
    },
    [
      bulkEditConfig,
      csvDocumentation,
      canAddMultipleTeamOwner,
      canAddMultipleUserOwners,
      handleActiveStepChange,
      handleEditCellHeightChange,
      isBulkEdit,
      effectiveBulkEditScope,
    ]
  );

  const handleDownloadTemplate = useCallback(() => {
    if (!csvDocumentation?.headers?.length) {
      return;
    }

    const fields = csvDocumentation.headers.map(getCsvHeaderKey);
    const exampleRow = csvDocumentation.headers.reduce<Record<string, string>>(
      (acc, header) => {
        acc[getCsvHeaderKey(header)] = header.examples?.[0] ?? '';

        return acc;
      },
      {}
    );

    downloadCsv(unparse({ fields, data: [exampleRow] }), `${entityType}.csv`);
  }, [csvDocumentation, entityType]);

  const handleRevertChanges = useCallback(() => {
    setDataSource(initialDataSource.map((row) => ({ ...row })));
  }, [initialDataSource]);

  const handleRunInBackground = useCallback(() => {
    navigate(
      getBulkEntityNavigationPath(entityType, fqn, effectiveSourceEntityType)
    );
  }, [entityType, fqn, effectiveSourceEntityType, navigate]);

  const handleCancelActiveJob = useCallback(async () => {
    if (!activeAsyncImportJobRef.current?.jobId) {
      return;
    }

    try {
      setIsCancellingJob(true);
      const job = await cancelCsvAsyncJob(
        activeAsyncImportJobRef.current.jobId
      );
      setCsvJobs((jobs) =>
        jobs.map((item) => (item.jobId === job.jobId ? job : item))
      );
      setActiveAsyncImportJob((currentJob) =>
        currentJob
          ? {
              ...currentJob,
              message: job.message,
              status: job.status === 'CANCELLING' ? 'IN_PROGRESS' : 'FAILED',
            }
          : currentJob
      );
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsCancellingJob(false);
    }
  }, []);

  const onCSVReadComplete = useCallback(
    (results: { data: string[][] }) => {
      // results.data is returning data with unknown type
      const cellEditable = true;
      const { columns, dataSource } = getEntityColumnsAndDataSourceFromCSV(
        (results.data as string[][]).map((row) => row.map(restoreFormula)),
        importedEntityType,
        {
          user: entityRules.canAddMultipleUserOwners,
          team: entityRules.canAddMultipleTeamOwner,
        },
        cellEditable,
        isBulkEdit,
        shouldUseRichEditorGrid,
        handleEditCellHeightChange
      );

      const filteredDataSource =
        isBulkEdit && selectedMetricNamesForBulkEdit.length
          ? dataSource.filter((row) =>
              selectedMetricNamesForBulkEdit.includes(row.name ?? row['name*'])
            )
          : dataSource;

      setDataSource(filteredDataSource);
      setInitialDataSource(filteredDataSource);
      setColumns(columns);

      handleActiveStepChange(VALIDATION_STEP.EDIT_VALIDATE);
    },
    [
      entityType,
      handleActiveStepChange,
      handleEditCellHeightChange,
      importedEntityType,
      isBulkEdit,
      entityRules,
      selectedMetricNamesForBulkEdit,
      setColumns,
      setDataSource,
      shouldUseRichEditorGrid,
    ]
  );

  const handleLoadData = useCallback(
    async (e: ProgressEvent<FileReader>, file?: File) => {
      const { content, rowCount, upload } = await readCsvUpload(
        String(e.target?.result ?? ''),
        file,
        csvUploadExpectations
      );

      setSelectedCsvFile({
        content,
        name: file?.name ?? t('label.csv'),
        rowCount,
        sizeLabel: getCsvFileSizeLabel(file?.size),
        upload,
      });
      setValidationData(undefined);
      setValidateCSVData(undefined);
      setActiveImportLogLines([]);
      handleResetImportJob();
    },
    [csvUploadExpectations, handleResetImportJob, t]
  );

  const handleStartPreview = useCallback(async () => {
    if (!selectedCsvFile) {
      return;
    }

    try {
      setIsValidating(true);
      setActiveImportLogLines([t('message.import-csv-reading-file')]);
      isBulkActionProcessingRef.current = {
        isProcessing: true,
        entityType,
      };

      // Grid row ids are the upload positions, so no id list is needed.
      setValidatedSubmission({ csv: selectedCsvFile.content });

      const initialLoadJobData: CSVImportJobType = {
        type: 'initialLoad',
        initialResult: selectedCsvFile.content,
        message: t('message.import-csv-reading-file'),
      };

      setActiveAsyncImportJob(initialLoadJobData);
      activeAsyncImportJobRef.current = initialLoadJobData;
      // Activate the lazily mounted background-jobs tray so import progress
      // surfaces there even if the user navigates away from this page.
      window.dispatchEvent(new Event(CSV_JOBS_REFRESH_EVENT));

      const response = await validateCsvString(
        selectedCsvFile.content,
        entityType,
        fqn,
        isBulkEdit,
        effectiveSourceEntityType
      );
      activateRequestedImportJob(initialLoadJobData, response);
    } catch (error) {
      showErrorToast(error as AxiosError);
      setIsValidating(false);
      handleResetImportJob();
    }
  }, [
    effectiveSourceEntityType,
    activateRequestedImportJob,
    entityType,
    fqn,
    handleResetImportJob,
    isBulkEdit,
    selectedCsvFile,
    t,
  ]);

  const handleBack = () => {
    if (activeStep === VALIDATION_STEP.UPDATE) {
      handleActiveStepChange(VALIDATION_STEP.EDIT_VALIDATE);
    } else {
      handleActiveStepChange(VALIDATION_STEP.UPLOAD);
    }
  };

  const isGridEdited =
    dataSource.length !== initialDataSource.length ||
    bulkEditChangeSummary.changedCellCount > 0;

  // The preview already validated exactly these rows, so moving on without edits reuses its
  // result instead of validating the whole file a second time.
  const isImportEditStep =
    activeStep === VALIDATION_STEP.EDIT_VALIDATE &&
    !isBulkEdit &&
    !isRichGridImport;
  const hasReusablePreview =
    Boolean(validationData?.importResultsCsv) &&
    !isAbortedOrEmptyFailureImport(validationData);
  const canReusePreviewResult =
    isImportEditStep && !isGridEdited && hasReusablePreview;

  const handleValidate = async () => {
    setIsValidating(true);
    setValidateCSVData(undefined);
    try {
      // Call the validate API
      if (isBulkEdit && bulkEditChangeSummary.changedCellCount === 0) {
        setIsValidating(false);

        return;
      }

      const submittedRows = isBulkEdit
        ? bulkEditChangeSummary.changedDataSource
        : dataSource;
      const csvData = getCSVStringFromColumnsAndDataSource(
        columns,
        submittedRows
      );
      setValidatedSubmission({
        csv: csvData,
        rowIds: submittedRows.map((row) => row.id),
      });
      const isMetricImportApply =
        isRichGridImport && activeStep === VALIDATION_STEP.EDIT_VALIDATE;

      const api = getImportValidateAPIEntityType(entityType);

      isBulkActionProcessingRef.current = {
        isProcessing: true,
        entityType,
      };

      const validateLoadData: CSVImportJobType = {
        type: 'onValidate',
      };

      setActiveAsyncImportJob(validateLoadData);
      activeAsyncImportJobRef.current = validateLoadData;
      setActiveImportLogLines([t('message.import-csv-connecting-service')]);

      if (isMetricImportApply) {
        handleActiveStepChange(VALIDATION_STEP.UPDATE);
      }

      const response = await api({
        entityType,
        name: fqn,
        data: csvData,
        dryRun:
          activeStep === VALIDATION_STEP.EDIT_VALIDATE && !isMetricImportApply,
        recursive: !isBulkEdit,
        targetEntityType: effectiveSourceEntityType,
      });
      activateRequestedImportJob(validateLoadData, response);
    } catch (error) {
      showErrorToast(error as AxiosError);
      setIsValidating(false);
      handleResetImportJob();
      if (isRichGridImport && activeStep === VALIDATION_STEP.EDIT_VALIDATE) {
        handleActiveStepChange(VALIDATION_STEP.EDIT_VALIDATE);
      }
    }
  };

  const handleRetryCsvUpload = () => {
    setValidationData(undefined);
    setSelectedCsvFile(undefined);
    setActiveImportLogLines([]);
    handleResetImportJob();

    handleActiveStepChange(VALIDATION_STEP.UPLOAD);
  };

  const getVisibleCsvGridData = useCallback(
    (csv: string[][]) => {
      const parsedCsvData = getEntityColumnsAndDataSourceFromCSV(
        csv,
        importedEntityType,
        {
          user: entityRules.canAddMultipleUserOwners,
          team: entityRules.canAddMultipleTeamOwner,
        },
        false,
        isBulkEdit,
        shouldUseRichEditorGrid
      );

      return {
        ...parsedCsvData,
        columns: parsedCsvData.columns.filter((column) =>
          shouldShowCsvColumn(column.key ?? '')
        ),
      };
    },
    [
      entityRules,
      importedEntityType,
      isBulkEdit,
      shouldShowCsvColumn,
      shouldUseRichEditorGrid,
    ]
  );

  // Moves to the import step with the validation result as its grid.
  const showValidationResults = useCallback(
    (importResults: CSVImportResult) => {
      setValidationData(importResults);
      handleActiveStepChange(VALIDATION_STEP.UPDATE);
      readString(importResults?.importResultsCsv ?? '', {
        worker: true,
        skipEmptyLines: true,
        complete: (results) => {
          // results.data is returning data with unknown type
          setValidateCSVData(getVisibleCsvGridData(results.data as string[][]));
        },
      });
      setIsValidating(false);
    },
    [getVisibleCsvGridData, handleActiveStepChange, readString]
  );

  const handleNext = () => {
    if (canReusePreviewResult && validationData) {
      showValidationResults(validationData);
    } else {
      void handleValidate();
    }
  };

  const handleImportWebsocketResponseWithActiveStep = useCallback(
    (importResults: CSVImportResult) => {
      const activeStep = activeStepRef.current;

      if (activeStep === VALIDATION_STEP.UPDATE) {
        if (importResults?.status === 'failure') {
          setValidationData(importResults);
          readString(importResults?.importResultsCsv ?? '', {
            worker: true,
            skipEmptyLines: true,
            complete: (results) => {
              // results.data is returning data with unknown type
              setValidateCSVData(
                getVisibleCsvGridData(results.data as string[][])
              );
            },
          });
          handleActiveStepChange(VALIDATION_STEP.UPDATE);
          setIsValidating(false);
        } else if (isRichGridImport) {
          setValidationData(importResults);
          readString(importResults?.importResultsCsv ?? '', {
            worker: true,
            skipEmptyLines: true,
            complete: (results) => {
              // results.data is returning data with unknown type
              setValidateCSVData(
                getVisibleCsvGridData(results.data as string[][])
              );
            },
          });
          handleResetImportJob();
          setIsValidating(false);
        } else {
          const pendingApproval =
            importResults?.numberOfRowsPendingApproval ?? 0;
          if (pendingApproval > 0) {
            showWarningToast(
              t('message.import-rows-pending-approval', {
                count: pendingApproval,
              })
            );
          } else {
            showSuccessToast(
              t('message.entity-details-updated', {
                entityType: capitalize(entityType),
                fqn,
              })
            );
          }

          navigate(
            getBulkEntityNavigationPath(
              entityType,
              fqn,
              effectiveSourceEntityType
            )
          );

          handleResetImportJob();
          setIsValidating(false);
        }
      } else if (activeStep === VALIDATION_STEP.EDIT_VALIDATE) {
        showValidationResults(importResults);
        handleResetImportJob();
      }
    },
    [
      activeStepRef,
      entityType,
      fqn,
      handleResetImportJob,
      handleActiveStepChange,
      isRichGridImport,
      effectiveSourceEntityType,
      getVisibleCsvGridData,
      navigate,
      readString,
      showValidationResults,
      t,
    ]
  );

  // Handles the `COMPLETED` branch of the websocket job response. Extracted
  // out of handleImportWebsocketResponse purely to keep that function's
  // cyclomatic complexity down; behavior/order is unchanged.
  const handleCompletedWebsocketJob = useCallback(
    async (
      activeImportJob: CSVImportJobType,
      importResults?: CSVImportResult
    ) => {
      // The completion frame is thin (id + status only); the result is persisted on the job
      // row and fetched here so a large result never travels through the websocket relay. A
      // frame that still carries an inline result (e.g. an aborted import) is used as-is.
      let resolvedResults = importResults;
      try {
        resolvedResults = await resolveCsvImportResult(
          activeImportJob.jobId,
          importResults
        );
      } catch (error) {
        showErrorToast(error as AxiosError);
      }

      if (!resolvedResults) {
        // The result could not be fetched; the error toast above already informed the user.
        // Unblock the UI instead of feeding an empty result downstream (the same hang this
        // PR fixes) — the validate/import buttons gate on isValidating.
        setIsValidating(false);
        handleResetImportJob();

        return;
      }

      appendActiveImportLogLine(t('message.import-csv-job-completed'));
      setValidationData(resolvedResults);
      fetchCsvJobs();

      // If the job is aborted, or failed before processing any rows (e.g. malformed CSV),
      // reset to upload step — but only in the import wizard, which has a step-0 upload
      // surface. Bulk-edit mode only renders steps 1/2, so resetting there blanks the page
      // with no recovery UI; stay on the grid and surface abortReason from validationData
      // instead. If rows were processed but all failed, fall through to show the
      // validation grid so the user can inspect and fix errors.
      if (isAbortedOrEmptyFailureImport(resolvedResults)) {
        setValidationData(resolvedResults);

        if (!isBulkEdit) {
          handleActiveStepChange(VALIDATION_STEP.UPLOAD);
        }

        // Bulk-edit keeps the grid mounted; unblock the footer buttons so the user
        // can re-validate or cancel. (The import wizard shows its abort card at step 0,
        // whose controls don't gate on isValidating.)
        setIsValidating(false);
        handleResetImportJob();

        return;
      }

      // If the job is complete and the status is success
      // and job was for initial load then check if the initial result is available
      // and then read the initial result
      if (
        activeImportJob.type === 'initialLoad' &&
        activeImportJob.initialResult
      ) {
        readString(activeImportJob.initialResult, {
          worker: true,
          skipEmptyLines: true,
          complete: (results) => {
            onCSVReadComplete(results as { data: string[][] });
            setIsValidating(false);
          },
        });

        handleResetImportJob();

        return;
      }

      handleImportWebsocketResponseWithActiveStep(
        resolvedResults as CSVImportResult
      );
    },
    [
      appendActiveImportLogLine,
      t,
      fetchCsvJobs,
      handleActiveStepChange,
      handleResetImportJob,
      readString,
      onCSVReadComplete,
      handleImportWebsocketResponseWithActiveStep,
      isBulkEdit,
    ]
  );

  // Returns false for a second report of a job's end; a first one is recorded.
  const claimImportJobUpdate = useCallback(
    (response: CSVImportAsyncWebsocketResponse) => {
      const isJobEnd = isImportJobEndStatus(response.status);
      const isEndAlreadyHandled =
        isJobEnd && endedImportJobIdRef.current === response.jobId;
      if (isJobEnd) {
        endedImportJobIdRef.current = response.jobId;
      }

      return !isEndAlreadyHandled;
    },
    []
  );

  const handleImportWebsocketResponse = useCallback(
    (websocketResponse: CSVImportAsyncWebsocketResponse) => {
      if (!websocketResponse.jobId) {
        return;
      }

      const activeImportJob = activeAsyncImportJobRef.current;
      if (!activeImportJob?.jobId) {
        if (isBulkActionProcessingRef.current.isProcessing) {
          pendingImportWebsocketResponsesRef.current.set(
            websocketResponse.jobId,
            websocketResponse
          );
        }

        return;
      }

      if (
        websocketResponse.jobId !== activeImportJob?.jobId ||
        !claimImportJobUpdate(websocketResponse)
      ) {
        return;
      }

      appendActiveImportLogLine(websocketResponse.message);
      setActiveAsyncImportJob((job) => {
        if (!job) {
          return;
        }

        return {
          ...job,
          ...websocketResponse,
        };
      });

      if (websocketResponse.status === 'COMPLETED') {
        void handleCompletedWebsocketJob(
          activeImportJob,
          websocketResponse.result
        );
      }

      if (websocketResponse.status === 'FAILED') {
        appendActiveImportLogLine(
          websocketResponse.error ?? t('message.import-csv-job-failed')
        );
        fetchCsvJobs();
        setIsValidating(false);
      }
    },
    [
      isBulkActionProcessingRef,
      activeAsyncImportJobRef,
      setActiveAsyncImportJob,
      handleCompletedWebsocketJob,
      fetchCsvJobs,
      appendActiveImportLogLine,
      claimImportJobUpdate,
      t,
    ]
  );
  handleImportWebsocketResponseRef.current = handleImportWebsocketResponse;

  const pollActiveImportJob = useCallback(async () => {
    const jobId = activeAsyncImportJobRef.current?.jobId;
    if (!jobId) {
      return;
    }

    try {
      const job = await getCsvAsyncJob(jobId);
      const update = getPolledImportJobUpdate(job, Boolean(socket?.connected));
      if (update) {
        handleImportWebsocketResponse(update);
      }
    } catch {
      // The next poll retries; the websocket may still deliver the result.
    }
  }, [socket, handleImportWebsocketResponse]);

  usePollingEffect(pollActiveImportJob, {
    enabled:
      isPollableCsvAsyncJobId(activeAsyncImportJob?.jobId ?? '') &&
      !isImportJobEndStatus(activeAsyncImportJob?.status),
    intervalMs: IMPORT_JOB_POLL_INTERVAL_MS,
  });

  useEffect(() => {
    fetchEntityData();
  }, [fetchEntityData]);

  useEffect(() => {
    if (!isListingBulkEdit || !csvDocumentation?.headers.length) {
      return;
    }

    const controller = new AbortController();

    hydrateBulkEditFromListing(controller.signal).catch((error) => {
      if (!controller.signal.aborted) {
        setBulkEditLoadState((state) => ({
          ...state,
          isLoading: false,
        }));
        showErrorToast(error as AxiosError);
      }
    });

    return () => controller.abort();
  }, [csvDocumentation, hydrateBulkEditFromListing, isListingBulkEdit]);

  useEffect(() => {
    const fetchDocumentation = async () => {
      try {
        const recursiveDocumentation =
          !isBulkEdit &&
          [
            EntityType.DATABASE_SERVICE,
            EntityType.DATABASE,
            EntityType.DATABASE_SCHEMA,
          ].includes(entityType);
        const documentation = await getCsvDocumentation(
          entityType,
          recursiveDocumentation
        );
        setCsvDocumentation(documentation);
      } catch {
        setCsvDocumentation(undefined);
      }
    };

    fetchDocumentation();
    fetchCsvJobs();
  }, [entityType, isBulkEdit, fetchCsvJobs]);

  useEffect(() => {
    if (socket) {
      socket.on(SOCKET_EVENTS.CSV_IMPORT_CHANNEL, (importResponse) => {
        if (importResponse) {
          const importResponseData = JSON.parse(
            importResponse
          ) as CSVImportAsyncWebsocketResponse;

          handleImportWebsocketResponse(importResponseData);
        }
      });
    }

    return () => {
      socket?.off(SOCKET_EVENTS.CSV_IMPORT_CHANNEL);
      handleResetImportJob();
    };
  }, [socket]);

  /*
    Owner dropdown uses <ProfilePicture /> which uses useUserProfile hook
    useUserProfile hook uses useApplicationStore hook
    Updating store will trigger re-render of the component
    This will cause the owner dropdown or full grid to re-render
  */
  // The grid holds the uploaded CSV, which has no status column.
  const failedRowIds = useMemo(
    () =>
      getFailedImportRowIds({
        importResultsCsv: validationData?.importResultsCsv,
        submittedCsv: validatedSubmission?.csv,
        submittedRowIds: validatedSubmission?.rowIds,
      }),
    [validationData?.importResultsCsv, validatedSubmission]
  );

  const editableDataSource = useMemo(() => {
    if (rowFilter === 'failed') {
      return dataSource.filter((row) => failedRowIds.has(row.id));
    }

    return dataSource;
  }, [dataSource, failedRowIds, rowFilter]);

  const hasFailedRows = useMemo(
    () => dataSource.some((row) => failedRowIds.has(row.id)),
    [dataSource, failedRowIds]
  );

  const editableRowIndexMap = useMemo(
    () => new Map(editableDataSource.map((row, index) => [row, index])),
    [editableDataSource]
  );

  // Content-based height per row, precomputed once per data/column change.
  // react-data-grid invokes the `rowHeight` function for every row (not just
  // visible ones) whenever its identity changes, and the identity changes on
  // every ResizeObserver tick while a multi-select cell is being edited. Keeping
  // the base heights in a map makes each of those ticks an O(1) lookup per row
  // instead of re-scanning every column/chip of every row.
  const contentRowHeights = useMemo(
    () =>
      new Map(
        editableDataSource.map((row) => [
          row,
          getCsvGridRowHeight(row, filterColumns),
        ])
      ),
    [editableDataSource, filterColumns]
  );

  const getEditableRowHeight = useCallback(
    (row: Record<string, string>) => {
      const baseHeight =
        contentRowHeights.get(row) ?? getCsvGridRowHeight(row, filterColumns);

      if (
        editingRowHeight &&
        editableRowIndexMap.get(row) === editingRowHeight.rowIdx
      ) {
        return Math.max(baseHeight, editingRowHeight.height);
      }

      return baseHeight;
    },
    [contentRowHeights, editableRowIndexMap, editingRowHeight, filterColumns]
  );

  const editDataGrid = useMemo(() => {
    return (
      <div className="om-rdg" ref={setGridContainer}>
        <LazyDataGrid
          className="rdg-light"
          columns={
            filterColumns as unknown as ColumnOrColumnGroup<
              NoInfer<Record<string, string>>,
              unknown
            >[]
          }
          rowHeight={getEditableRowHeight}
          rowTestId={(row) => (row.id ? `rdg-row-${row.id}` : undefined)}
          rows={editableDataSource}
          onCopy={handleCopy}
          onPaste={handlePaste}
          onRowsChange={handleOnRowsChange}
        />
      </div>
    );
  }, [
    columns,
    editableDataSource,
    getEditableRowHeight,
    handleCopy,
    handlePaste,
    handleOnRowsChange,
    setGridContainer,
  ]);

  const importResultColumns = useMemo(() => {
    if (!validateCSVData) {
      return [];
    }
    const operationColumn: Column<Record<string, string>> = {
      key: IMPORT_OPERATION_COLUMN_KEY,
      name: t('label.operation'),
      sortable: false,
      resizable: false,
      frozen: true,
      minWidth: COLUMNS_WIDTH.operation,
      width: COLUMNS_WIDTH.operation,
      cellClass: () => 'rdg-cell-operation',
      renderCell: ({ row }: RenderCellProps<Record<string, string>>) => (
        <OperationBadge operation={getImportOperation(row)} />
      ),
    };

    return [operationColumn, ...validateCSVData.columns];
  }, [validateCSVData, t]);

  const importOperationSummary = useMemo(
    () =>
      validateCSVData
        ? getImportOperationSummary(validateCSVData.dataSource)
        : undefined,
    [validateCSVData]
  );

  const activeJobProgress = useMemo(() => {
    const total = activeAsyncImportJob?.total ?? activePersistedJob?.total ?? 0;
    const progress =
      activeAsyncImportJob?.progress ?? activePersistedJob?.progress ?? 0;

    return total > 0 ? Math.round((progress / total) * 100) : 0;
  }, [activeAsyncImportJob, activePersistedJob]);

  const activeImportLogItems = useMemo(() => {
    if (activeImportLogLines.length) {
      return activeImportLogLines.map((message, index) => ({
        key: `${index}-${message}`,
        level: 'info',
        message,
      }));
    }

    return (
      activePersistedJob?.logs?.map((log) => ({
        key: log.logId,
        level: log.level.toLowerCase(),
        message: log.message,
      })) ?? []
    );
  }, [activeImportLogLines, activePersistedJob?.logs]);

  const isCsvPreviewProcessing = useMemo(
    () => activeAsyncImportJob?.type === 'initialLoad' && isValidating,
    [activeAsyncImportJob?.type, isValidating]
  );

  const previewProcessingProgress = useMemo(() => {
    if (activeJobProgress > 0) {
      return activeJobProgress;
    }

    if (!activeAsyncImportJob?.jobId) {
      return 45;
    }

    if (activeAsyncImportJob.status === 'IN_PROGRESS') {
      return 78;
    }

    return 62;
  }, [
    activeAsyncImportJob?.jobId,
    activeAsyncImportJob?.status,
    activeJobProgress,
  ]);

  const csvPreviewProcessingStages = useMemo<
    {
      key: string;
      label: string;
      state: CsvProcessingStage;
    }[]
  >(
    () => [
      {
        key: 'reading',
        label: t('message.import-csv-reading-file'),
        state: 'done',
      },
      {
        key: 'parsing',
        label: t('message.import-csv-parsing-rows'),
        state: activeAsyncImportJob?.jobId ? 'done' : 'active',
      },
      {
        key: 'validating',
        label: t('message.import-csv-validating-catalog'),
        state: activeAsyncImportJob?.jobId ? 'active' : 'pending',
      },
      {
        key: 'preview',
        label: t('message.import-csv-building-preview'),
        state:
          activeAsyncImportJob?.status === 'COMPLETED' ? 'active' : 'pending',
      },
    ],
    [activeAsyncImportJob?.jobId, activeAsyncImportJob?.status, t]
  );

  const getCsvRowCountLabel = (rowCount: number) =>
    `${rowCount} ${t(rowCount === 1 ? 'label.row' : 'label.row-plural')
      .toLowerCase()
      .trim()}`;

  const renderCsvProcessingStage = ({
    key,
    label,
    state,
  }: {
    key: string;
    label: string;
    state: CsvProcessingStage;
  }) => {
    const stageIcon =
      state === 'active' ? (
        <RefreshCw01 className="csv-import-spin" size={16} />
      ) : (
        <span className="csv-processing-stage-dot" />
      );

    return (
      <div
        className={`csv-processing-stage csv-processing-stage-${state}`}
        key={key}>
        <span className="csv-processing-stage-icon">
          {state === 'done' ? <CheckCircle size={16} /> : stageIcon}
        </span>
        <span>{label}</span>
      </div>
    );
  };

  const renderSelectedCsvFile = () => {
    if (!selectedCsvFile) {
      return (
        <UploadFile
          acceptedFileDescription={t('message.accepts-csv-any-delimiter')}
          disabled={Boolean(
            activeAsyncImportJob?.jobId && isEmpty(activeAsyncImportJob.error)
          )}
          fileType=".csv"
          variant={importUploadConfig?.variant ?? 'default'}
          onCSVUploaded={handleLoadData}
        />
      );
    }

    return (
      <div className="csv-selected-file-card">
        <div className="csv-selected-file-icon">
          <File06 size={22} />
        </div>
        <div className="csv-selected-file-body">
          <span className="csv-selected-file-name">{selectedCsvFile.name}</span>
          <span className="csv-selected-file-meta">
            {`${selectedCsvFile.sizeLabel} · ${getCsvRowCountLabel(
              selectedCsvFile.rowCount
            )}`}
          </span>
        </div>
        <ButtonUtility
          className="tw:shrink-0"
          icon={XClose}
          size="lg"
          tooltip={t('label.remove')}
          onClick={() => setSelectedCsvFile(undefined)}
        />
      </div>
    );
  };

  const renderProcessingCsvPreview = () => (
    <div className="csv-import-processing-wrap">
      <div className="csv-import-processing-card">
        <div className="csv-import-progress-icon">
          <RefreshCw01 className="csv-import-spin" />
        </div>
        <div className="csv-import-copy text-center">
          <h2>{t('message.import-csv-processing-title')}</h2>
          <Box
            align="center"
            className="tw:text-tertiary tw:text-sm tw:leading-5"
            gap={2}
            justify="center">
            <File06 className="tw:shrink-0" size={14} />
            <Box className="tw:min-w-0">
              <Typography
                as="span"
                className="csv-import-processing-file-name"
                ellipsis={{ tooltip: selectedCsvFile?.name }}>
                {selectedCsvFile?.name ?? t('label.csv')}
              </Typography>
            </Box>
            <span className="tw:shrink-0">
              {getCsvRowCountLabel(selectedCsvFile?.rowCount ?? 0)}
            </span>
          </Box>
        </div>
        <ProgressBar value={previewProcessingProgress} />
        <div className="csv-processing-stage-list">
          {csvPreviewProcessingStages.map(renderCsvProcessingStage)}
        </div>
      </div>
    </div>
  );

  const renderUploadFooter = () => (
    <div className="csv-import-wizard-footer csv-import-wizard-footer-end import-footer tw:mt-auto tw:-mx-6 tw:in-[.assistant-content]:-mx-10">
      <div className="csv-import-wizard-footer-actions">
        <Button
          color="secondary"
          isDisabled={isCsvPreviewProcessing && !activeAsyncImportJob?.jobId}
          isLoading={isCsvPreviewProcessing && isCancellingJob}
          onPress={
            isCsvPreviewProcessing
              ? handleCancelActiveJob
              : handleRunInBackground
          }>
          {t('label.cancel')}
        </Button>
        <Button
          color="primary"
          iconTrailing={isCsvPreviewProcessing ? undefined : ChevronRight}
          isDisabled={!selectedCsvFile || isCsvPreviewProcessing}
          onPress={handleStartPreview}>
          {isCsvPreviewProcessing
            ? t('message.import-csv-parsing')
            : `${t('label.next')}: ${t('label.preview')}`}
        </Button>
      </div>
    </div>
  );

  const renderUploadStep = () => (
    <Card className="csv-import-card csv-import-upload-card tw:p-6">
      <div className="csv-import-stack">
        <div className="csv-import-copy">
          <h2>
            {importUploadConfig
              ? t(importUploadConfig.headingKey)
              : t('label.import-entity', {
                  entity: entityDisplayName,
                })}
          </h2>
          <p>
            {importUploadConfig
              ? t(importUploadConfig.descriptionKey)
              : t('message.import-entity-help', {
                  entity: entityDisplayName,
                })}
          </p>
        </div>

        {!importUploadConfig?.hideRequiredHeaders &&
          !isEmpty(requiredCsvHeaders) && (
            <div className="csv-import-required">
              <span>{`${t('label.required')}:`}</span>
              {requiredCsvHeaders.map((header) => (
                <code key={header}>{header}</code>
              ))}
            </div>
          )}

        <div className="csv-import-action-row">
          <Button
            color="secondary"
            iconLeading={Download01}
            isDisabled={!csvDocumentation?.headers?.length}
            onPress={handleDownloadTemplate}>
            {`${t('label.download')} ${t('label.csv')} ${t('label.template')}`}
          </Button>
          <Button
            color="secondary"
            iconLeading={File06}
            onPress={() => setIsColumnReferenceOpen(true)}>
            {`${t('label.view')} ${t('label.column')} ${t(
              'label.reference-plural'
            )}`}
          </Button>
        </div>

        {renderSelectedCsvFile()}
        <CsvUploadChecks upload={selectedCsvFile?.upload} />

        <Alert title={t('label.tip')} variant="brand">
          {t('message.import-entity-csv-tip', { entity: entityDisplayName })}
        </Alert>
      </div>
    </Card>
  );

  const renderColumnReference = () => (
    <div className="csv-column-reference-table">
      {csvDocumentation?.headers?.length ? (
        <table>
          <thead>
            <tr>
              <th>{t('label.name')}</th>
              <th>{t('label.description')}</th>
              <th>{t('label.example-plural')}</th>
            </tr>
          </thead>
          <tbody>
            {csvDocumentation.headers.map((header) => (
              <tr key={header.name}>
                <td>
                  <div className="csv-column-name">
                    <code>{header.name}</code>
                    {header.required && (
                      <Badge color="blue" size="sm" type="color">
                        {t('label.required')}
                      </Badge>
                    )}
                  </div>
                </td>
                <td>{header.description}</td>
                <td>{header.examples?.join(', ') ?? ''}</td>
              </tr>
            ))}
          </tbody>
        </table>
      ) : (
        <p className="csv-column-reference-empty">
          {t('message.no-data-available')}
        </p>
      )}
    </div>
  );

  const renderProgressMessage = () => (
    <div className="csv-import-progress-bar">
      <ProgressBar value={activeJobProgress} />
      <div className="csv-import-progress-labels">
        <span>
          {`${
            activeAsyncImportJob?.progress ?? activePersistedJob?.progress ?? 0
          } ${t('label.of-lowercase')} ${
            activeAsyncImportJob?.total ?? activePersistedJob?.total ?? 0
          }`}
        </span>
        <span>{`${activeJobProgress}%`}</span>
      </div>
    </div>
  );

  const renderImportProgress = () => (
    <Card className="csv-import-card csv-import-progress-card tw:p-6">
      <div className="csv-import-progress-content">
        <div className="csv-import-progress-icon">
          <RefreshCw01 className="csv-import-spin" />
        </div>
        <div className="csv-import-copy text-center">
          <h2>
            {t('message.importing-entity', {
              entity: entityPluralDisplayName,
            })}
          </h2>
          <p>
            {activeAsyncImportJob?.message ??
              activePersistedJob?.message ??
              t('message.import-data-in-progress')}
          </p>
        </div>

        {renderProgressMessage()}

        <div className="csv-import-action-row justify-center">
          <Button isDisabled color="secondary">
            {t('label.pause')}
          </Button>
          <Button color="secondary" onPress={handleRunInBackground}>
            {t('label.run-in-background')}
          </Button>
        </div>

        {!isEmpty(activeImportLogItems) && (
          <div className="csv-import-log">
            {activeImportLogItems.map((log) => (
              <span
                className={`csv-import-log-line csv-import-log-line-${log.level}`}
                key={log.key}>
                {log.message}
              </span>
            ))}
          </div>
        )}
      </div>
      <div className="csv-import-progress-footer">
        <Button
          color="secondary-destructive"
          iconLeading={StopCircle}
          isDisabled={!activeAsyncImportJob?.jobId}
          isLoading={isCancellingJob}
          onPress={handleCancelActiveJob}>
          {t('label.cancel-entity', { entity: t('label.import') })}
        </Button>
      </div>
    </Card>
  );

  const isAsyncValidationInProgress = useMemo(
    () => isValidating && activeAsyncImportJob,
    [isValidating, activeAsyncImportJob]
  );
  const isRichGridUpdateStep = useMemo(
    () => isRichGridImport && activeStep === VALIDATION_STEP.UPDATE,
    [isRichGridImport, activeStep]
  );

  const metricImportWorkflowHeaderConfig = useMemo(
    () => ({
      currentLabel: t('label.import'),
      description: t('message.import-entity-workflow-help'),
      steps: translatedSteps,
      title: t('label.import-entity', {
        entity: entityPluralDisplayName.toLowerCase(),
      }),
    }),
    [entityPluralDisplayName, t, translatedSteps]
  );

  const bulkEditIsExportHydrationRequired = useMemo(
    () => (isBulkEdit ? !isListingBulkEdit : false),
    [isBulkEdit, isListingBulkEdit]
  );

  const bulkEditIsNextDisabled = useMemo(
    () =>
      isBulkEdit
        ? bulkEditChangeSummary.changedCellCount === 0
        : dataSource.length === 0,
    [isBulkEdit, bulkEditChangeSummary.changedCellCount, dataSource.length]
  );

  const bulkEditWorkflowProps = useMemo(
    () =>
      shouldRenderMetricImportEditor
        ? {
            workflowHeaderConfig: metricImportWorkflowHeaderConfig,
            workflowMode: 'import' as const,
          }
        : {
            workflowHeaderConfig: undefined,
            workflowMode: 'bulkEdit' as const,
          },
    [shouldRenderMetricImportEditor, metricImportWorkflowHeaderConfig]
  );

  // Each of these render* helpers is its own function scope, so the
  // conditions inside it don't add to the enclosing component's cyclomatic
  // complexity. They are pure extractions of the JSX below them — same
  // conditions, same order, same output.
  const renderActiveJobBanner = () => {
    if (
      !activeAsyncImportJob?.jobId ||
      isCsvPreviewProcessing ||
      activeStep === VALIDATION_STEP.UPDATE
    ) {
      return null;
    }

    return (
      <div className="csv-import-banner-stack">
        <Banner
          className="border-radius"
          isLoading={isActiveJobBannerLoading(activeAsyncImportJob)}
          message={getActiveJobBannerMessage(activeAsyncImportJob)}
          type={getActiveJobBannerType(activeAsyncImportJob)}
        />
        {shouldShowActiveJobProgress(activeAsyncImportJob) && (
          <ProgressBar
            value={getActiveJobProgressValue(activeAsyncImportJob)}
          />
        )}
      </div>
    );
  };

  const renderStepZeroContent = () => {
    if (isCsvPreviewProcessing) {
      return renderProcessingCsvPreview();
    }

    if (validationData?.abortReason) {
      return (
        <Card className="csv-import-card m-t-lg tw:p-6">
          <div className="csv-import-abort-state">
            <p className="text-center" data-testid="abort-reason">
              <strong className="d-block">{t('label.aborted')}</strong>{' '}
              {validationData.abortReason}
            </p>
            <Button
              color="secondary"
              data-testid="cancel-button"
              onPress={handleRetryCsvUpload}>
              {t('label.back')}
            </Button>
          </div>
        </Card>
      );
    }

    return renderUploadStep();
  };

  const renderStepOneContent = () => (
    <Card className="csv-import-card tw:p-6">
      <div className="csv-import-stack">
        <div className="csv-import-grid-toolbar">
          <div>
            {validationData && (
              <ImportStatus csvImportResult={validationData} />
            )}
          </div>
          <div className="csv-import-action-row">
            <Button
              color="secondary"
              data-testid="add-row-btn"
              iconLeading={Plus}
              onPress={handleAddRow}>
              {t('label.add-row')}
            </Button>
            <Button
              color="secondary"
              data-testid="row-filter-btn"
              iconLeading={FilterLines}
              isDisabled={rowFilter === 'all' && !hasFailedRows}
              onPress={() =>
                setRowFilter((filter) => (filter === 'all' ? 'failed' : 'all'))
              }>
              {rowFilter === 'failed'
                ? t('label.show-all')
                : t('label.failed-rows')}
            </Button>
            <Button
              color="secondary"
              iconLeading={RefreshCcw01}
              onPress={handleRevertChanges}>
              {t('label.revert-changes')}
            </Button>
          </div>
        </div>
        {editDataGrid}
      </div>
    </Card>
  );

  const renderStepTwoContent = () => {
    if (!validationData) {
      return null;
    }

    if (isValidating && activeAsyncImportJob) {
      return renderImportProgress();
    }

    return (
      <Card className="csv-import-card tw:p-6">
        <div className="csv-import-stack">
          <div className="csv-import-results-header">
            {importOperationSummary && (
              <OperationSummary
                operations={IMPORT_OPERATIONS}
                summary={importOperationSummary}
              />
            )}
            <ImportStatus csvImportResult={validationData} />
          </div>

          <div>
            {validateCSVData && (
              <Box className="om-rdg csv-import-results-rdg">
                <LazyDataGrid
                  className="rdg-light"
                  columns={importResultColumns}
                  rowClass={getImportOperationRowClass}
                  rowHeight={(row: Record<string, string>) =>
                    getCsvGridRowHeight(row, importResultColumns)
                  }
                  rows={validateCSVData.dataSource}
                />
              </Box>
            )}
          </div>
        </div>
      </Card>
    );
  };

  const renderStepContent = () => {
    if (activeStep === 0) {
      return renderStepZeroContent();
    }

    if (activeStep === 1) {
      return renderStepOneContent();
    }

    if (activeStep === 2) {
      return renderStepTwoContent();
    }

    return null;
  };

  const renderUploadStepFooter = () =>
    activeStep === 0 && !validationData?.abortReason
      ? renderUploadFooter()
      : null;

  const renderRichGridUpdateFooter = () => {
    if (
      !isRichGridImport ||
      activeStep !== VALIDATION_STEP.UPDATE ||
      isValidating
    ) {
      return null;
    }

    return (
      <div className="csv-import-wizard-footer import-footer tw:mt-auto tw:-mx-6 tw:in-[.assistant-content]:-mx-10">
        <Button color="secondary" onPress={handleRetryCsvUpload}>
          {t('label.import-more')}
        </Button>
        <Button color="primary" onPress={handleRunInBackground}>
          {t('label.done')}
        </Button>
      </div>
    );
  };

  const renderStepNavigationFooter = () => {
    if (
      activeStep <= 0 ||
      isAsyncValidationInProgress ||
      isRichGridUpdateStep
    ) {
      return null;
    }

    return (
      <div className="csv-import-wizard-footer import-footer tw:mt-auto tw:-mx-6 tw:in-[.assistant-content]:-mx-10">
        {activeStep > 0 && (
          <Button
            color="secondary"
            isDisabled={isValidating}
            onPress={handleBack}>
            {t('label.previous')}
          </Button>
        )}
        <div className="csv-import-wizard-footer-actions">
          <Button
            color="secondary"
            isDisabled={isValidating}
            onPress={handleRunInBackground}>
            {t('label.cancel')}
          </Button>
          <Button
            color="primary"
            isDisabled={isValidating}
            onPress={handleNext}>
            {getImportNextButtonLabel(activeStep, isRichGridImport, t)}
          </Button>
        </div>
      </div>
    );
  };

  const renderWizardFooter = () => (
    <>
      {renderUploadStepFooter()}
      {renderRichGridUpdateFooter()}
      {renderStepNavigationFooter()}
    </>
  );

  const renderColumnReferenceModal = () => {
    if (!isColumnReferenceOpen) {
      return null;
    }

    return (
      <ModalOverlay
        isOpen={isColumnReferenceOpen}
        onOpenChange={setIsColumnReferenceOpen}>
        <Modal>
          <Dialog
            showCloseButton
            title={`${t('label.csv')} ${t('label.column')} ${t(
              'label.reference-plural'
            )}`}
            width={900}
            onClose={() => setIsColumnReferenceOpen(false)}>
            <Dialog.Content className="csv-column-reference-modal">
              {renderColumnReference()}
            </Dialog.Content>
          </Dialog>
        </Modal>
      </ModalOverlay>
    );
  };

  return (
    <PageLayoutV1
      pageTitle={t('label.import-entity', {
        entity: entityType,
      })}>
      <div className="p-x-lg csv-import-page-stack">
        {shouldRenderBulkEditView ? (
          <BulkEditEntity
            activeAsyncImportJob={activeAsyncImportJob}
            activeStep={activeStep}
            breadcrumbList={breadcrumbList}
            changedCellCount={bulkEditChangeSummary.changedCellCount}
            changedCellKeysByRowId={
              bulkEditChangeSummary.changedCellKeysByRowId
            }
            changedRowCount={bulkEditChangeSummary.changedRowCount}
            columns={filterColumns}
            dataSource={dataSource}
            editingRowHeight={editingRowHeight}
            handleBack={handleBack}
            handleCopy={handleCopy}
            handleOnRowsChange={handleOnRowsChange}
            handlePaste={handlePaste}
            handleRevertChanges={handleRevertChanges}
            handleValidate={handleValidate}
            initialDataSource={initialDataSource}
            isExportHydrationRequired={bulkEditIsExportHydrationRequired}
            isLoadingSourceData={bulkEditLoadState.isLoading}
            isNextDisabled={bulkEditIsNextDisabled}
            isValidating={isValidating}
            pushToUndoStack={pushToUndoStack}
            searchText={bulkEditSearchText}
            setGridContainer={setGridContainer}
            sourceEntityType={effectiveSourceEntityType}
            validateCSVData={validateCSVData}
            validationData={validationData}
            visibleRows={bulkEditGridRows}
            workflowHeaderConfig={bulkEditWorkflowProps.workflowHeaderConfig}
            workflowMode={bulkEditWorkflowProps.workflowMode}
            onCSVReadComplete={onCSVReadComplete}
            onSearchTextChange={setBulkEditSearchText}
          />
        ) : (
          <Fragment>
            <CsvWorkflowHeader
              activeStep={activeStep}
              breadcrumbList={breadcrumbList}
              currentLabel={t('label.import')}
              description={t('message.import-entity-workflow-help')}
              steps={translatedSteps}
              title={t('label.import-entity', {
                entity: entityPluralDisplayName.toLowerCase(),
              })}
            />
            <div>{renderActiveJobBanner()}</div>
            <div>{renderStepContent()}</div>
            {renderWizardFooter()}
            {renderColumnReferenceModal()}
          </Fragment>
        )}
      </div>
    </PageLayoutV1>
  );
};

export default BulkEntityImportPage;
