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
  act,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import BulkEditEntity from '../../../components/BulkEditEntity/BulkEditEntity.component';
import { CSV_JOBS_REFRESH_EVENT } from '../../../components/common/EntityImport/CsvJobsTray/CsvJobsTray.constants';
import { ROUTES } from '../../../constants/constants';
import { EntityType } from '../../../enums/entity.enum';
import { Include } from '../../../generated/type/include';
import { getCsvHeaderKey } from '../../../utils/CSV/CSV.utils';
import BulkEntityImportPage from './BulkEntityImportPage';
import { IMPORT_JOB_POLL_INTERVAL_MS } from './BulkEntityImportPage.utils';

// Mock data
const mockEntity = {
  id: 'test-id',
  name: 'test-table',
  displayName: 'Test Table',
  fullyQualifiedName: 'test.table',
};

const mockCSVImportResult = {
  status: 'success',
  numberOfRowsProcessed: 10,
  numberOfRowsPassed: 8,
  numberOfRowsFailed: 2,
  importResultsCsv: 'name,status\nrow1,success\nrow2,failed',
};

const mockCSVImportResultFailure = {
  status: 'failure',
  numberOfRowsProcessed: 10,
  numberOfRowsPassed: 0,
  numberOfRowsFailed: 10,
  importResultsCsv: 'name,status\nrow1,failed\nrow2,failed',
};

const mockCSVImportResultAborted = {
  status: 'aborted',
  abortReason: 'CSV file contains invalid data',
};

const mockWebSocketResponse = {
  jobId: 'test-job-id',
  status: 'COMPLETED' as const,
  result: mockCSVImportResult,
  error: null,
};

// Mock navigation
const mockNavigate = jest.fn();
const mockLocation = {
  pathname: '/table/test-table/import',
  search: '',
  hash: '',
  state: null as unknown,
};

// Mock hooks
jest.mock('react-router-dom', () => ({
  ...jest.requireActual('react-router-dom'),
  useNavigate: () => mockNavigate,
  useLocation: () => mockLocation,
}));

jest.mock('../../../utils/useRequiredParams', () => ({
  useRequiredParams: jest.fn(() => ({ entityType: EntityType.TABLE })),
}));

jest.mock('../../../hooks/useFqn', () => ({
  useFqn: jest.fn(() => ({ fqn: 'test.table' })),
}));

jest.mock('../../../hooks/useEntityRules', () => ({
  useEntityRules: jest.fn(() => ({
    entityRules: {
      canAddMultipleUserOwners: true,
      canAddMultipleTeamOwner: true,
    },
  })),
}));

jest.mock('../../../hooks/useGridEditController', () => ({
  useGridEditController: jest.fn(() => ({
    handleCopy: jest.fn(),
    handlePaste: jest.fn(),
    pushToUndoStack: jest.fn(),
    handleOnRowsChange: jest.fn(),
    setGridContainer: jest.fn(),
    handleAddRow: jest.fn(),
  })),
}));

// DuckDB-wasm cannot start in jsdom, so by default the upload is read the way the real reader
// falls back: the text as read, with its line breaks normalized.
const mockReadCsvUpload = jest.fn();
jest.mock('../../../utils/CSV/CsvUploadReader', () => ({
  readCsvUpload: (...args: unknown[]) => mockReadCsvUpload(...args),
}));
const readAsUploaded = async (text: string) => {
  const { normalizeCsvLineBreaks } = jest.requireActual(
    '../../../utils/CSV/CSVPureUtils'
  );
  const content: string = normalizeCsvLineBreaks(text);

  return {
    content,
    rowCount: content
      .split(/\r\n|\n|\r/)
      .filter((line, index) => index > 0 && line.trim()).length,
  };
};

// Mock WebSocket context
const mockSocket = {
  on: jest.fn(),
  off: jest.fn(),
  emit: jest.fn(),
};

jest.mock('../../../context/WebSocketProvider/WebSocketProvider', () => ({
  useWebSocketConnector: jest.fn(() => ({ socket: mockSocket })),
}));

// Mock Papa Parse
const mockReadString = jest.fn();
jest.mock('react-papaparse', () => ({
  usePapaParse: jest.fn(() => ({
    readString: mockReadString,
  })),
}));

// Mock entity util
jest.mock('../../../utils/EntityUtilClassBase', () => ({
  __esModule: true,
  default: {
    getEntityByFqn: jest.fn(),
  },
}));

// Mock CSV utils - use factory function to avoid hoisting issues
jest.mock('../../../utils/CSV/CSV.utils');
jest.mock('../../../utils/CSV/CSVUtilsClassBase', () => ({
  __esModule: true,
  default: {
    hideImportsColumnList: jest.fn(() => []),
  },
}));

// Mock entity import utils
jest.mock('../../../utils/EntityImport/EntityImportUtils');

// Mock entity bulk edit utils
jest.mock('../../../utils/EntityBulkEdit/EntityBulkEditUtils');

jest.mock('../../../rest/csvAPI', () => ({
  cancelCsvAsyncJob: jest.fn(),
  getCsvAsyncJob: jest.fn(),
  getCsvAsyncJobs: jest.fn().mockResolvedValue([]),
  isPollableCsvAsyncJobId: (jobId: string) => /^\d+$/.test(jobId),
  // Mirror the real helper: return the inline result when present, else "fetch".
  resolveCsvImportResult: jest.fn((_jobId, inlineResult) =>
    Promise.resolve(inlineResult)
  ),
  getCsvDocumentation: jest.fn().mockResolvedValue({
    headers: [
      {
        name: 'name',
        required: true,
      },
      {
        name: 'description',
      },
    ],
  }),
}));

jest.mock('../../../rest/metricsAPI', () => ({
  getMetrics: jest.fn(),
}));

// Mock toast utils
const mockShowErrorToast = jest.fn();
const mockShowSuccessToast = jest.fn();

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: (...args: unknown[]) => mockShowErrorToast(...args),
  showSuccessToast: (...args: unknown[]) => mockShowSuccessToast(...args),
}));

// Mock components
jest.mock(
  '../../../components/BulkEditEntity/BulkEditEntity.component',
  () => ({
    __esModule: true,
    default: jest.fn(() => (
      <div data-testid="bulk-edit-entity">Bulk Edit Entity</div>
    )),
  })
);

jest.mock('../../../components/common/Banner/Banner', () => ({
  __esModule: true,
  default: jest.fn(({ message }) => <div data-testid="banner">{message}</div>),
}));

jest.mock(
  '../../../components/common/EntityImport/ImportStatus/ImportStatus.component',
  () => ({
    ImportStatus: jest.fn(() => (
      <div data-testid="import-status">Import Status</div>
    )),
  })
);

// CsvJobsTray has its own test suite and subscribes to the same socket channels;
// mock it here so the page is the only csvImportChannel listener under test.
jest.mock(
  '../../../components/common/EntityImport/CsvJobsTray/CsvJobsTray.component',
  () => ({
    CsvJobsTray: jest.fn(() => <div data-testid="csv-jobs-tray" />),
  })
);

jest.mock('../../../components/PageLayoutV1/PageLayoutV1', () => ({
  __esModule: true,
  default: jest.fn(({ children }) => (
    <div data-testid="page-layout">{children}</div>
  )),
}));

jest.mock(
  '../../../components/Settings/Services/Ingestion/IngestionStepper/IngestionStepper.component',
  () => ({
    __esModule: true,
    default: jest.fn(() => <div data-testid="stepper">Stepper</div>),
  })
);

const DEFAULT_UPLOADED_CSV = 'name,description\nrow1,desc1\nrow2,desc2';
let mockUploadedCsv = DEFAULT_UPLOADED_CSV;

jest.mock('../../../components/UploadFile/UploadFile', () => ({
  __esModule: true,
  default: jest.fn(({ onCSVUploaded, disabled }) => (
    <div data-testid="upload-file">
      <button
        data-testid="upload-csv-button"
        disabled={disabled}
        onClick={() => {
          const mockEvent = {
            target: {
              result: mockUploadedCsv,
            },
          } as ProgressEvent<FileReader>;
          onCSVUploaded(mockEvent, { name: 'metrics.csv', size: 48 });
        }}>
        Upload CSV
      </button>
    </div>
  )),
}));

jest.mock('react-data-grid', () => ({
  __esModule: true,
  default: jest.fn(({ rows, columns }) => (
    <div data-testid="data-grid">
      <div>Rows: {rows.length}</div>
      <div>Columns: {columns.length}</div>
    </div>
  )),
}));

const renderComponent = (initialPath = '/table/test.table/import') => {
  return render(
    <MemoryRouter initialEntries={[initialPath]}>
      <Routes>
        <Route
          element={<BulkEntityImportPage />}
          path="/:entityType/:fqn/import"
        />
        <Route
          element={<BulkEntityImportPage />}
          path="/bulk/edit/:entityType/:fqn"
        />
      </Routes>
    </MemoryRouter>
  );
};

const uploadCsv = async () => {
  await waitFor(() => {
    expect(screen.getByTestId('upload-csv-button')).toBeInTheDocument();
  });

  await act(async () => {
    fireEvent.click(screen.getByTestId('upload-csv-button'));
  });
};

const startPreview = async () => {
  await act(async () => {
    fireEvent.click(screen.getByText('label.next: label.preview'));
  });
};

describe('BulkEntityImportPage', () => {
  let mockGetEntityByFqn: jest.Mock;
  let mockValidateCsvString: jest.Mock;
  let mockIsBulkEditRoute: jest.Mock;
  let mockGetEntityColumnsAndDataSourceFromCSV: jest.Mock;
  let mockGetMetricColumnsAndDataSourceFromMetrics: jest.Mock;
  let mockGetImportedEntityType: jest.Mock;
  let mockGetImportValidateAPIEntityType: jest.Mock;
  let mockGetMetrics: jest.Mock;

  beforeEach(() => {
    mockReadCsvUpload.mockImplementation(readAsUploaded);
    // Get mocked functions from modules
    const EntityUtilClassBase =
      require('../../../utils/EntityUtilClassBase').default;
    mockGetEntityByFqn = EntityUtilClassBase.getEntityByFqn as jest.Mock;

    const FqnHook = require('../../../hooks/useFqn');
    FqnHook.useFqn.mockReturnValue({ fqn: 'test.table' });

    const RequiredParamsUtils = require('../../../utils/useRequiredParams');
    RequiredParamsUtils.useRequiredParams.mockReturnValue({
      entityType: EntityType.TABLE,
    });

    const CSVUtils = require('../../../utils/CSV/CSV.utils');
    mockGetEntityColumnsAndDataSourceFromCSV =
      CSVUtils.getEntityColumnsAndDataSourceFromCSV as jest.Mock;
    mockGetMetricColumnsAndDataSourceFromMetrics =
      CSVUtils.getMetricColumnsAndDataSourceFromMetrics as jest.Mock;

    const MetricsAPI = require('../../../rest/metricsAPI');
    mockGetMetrics = MetricsAPI.getMetrics as jest.Mock;

    const EntityImportUtils = require('../../../utils/EntityImport/EntityImportUtils');
    mockValidateCsvString = EntityImportUtils.validateCsvString as jest.Mock;
    mockGetImportedEntityType =
      EntityImportUtils.getImportedEntityType as jest.Mock;
    mockGetImportValidateAPIEntityType =
      EntityImportUtils.getImportValidateAPIEntityType as jest.Mock;

    const EntityBulkEditUtils = require('../../../utils/EntityBulkEdit/EntityBulkEditUtils');
    mockIsBulkEditRoute = EntityBulkEditUtils.isBulkEditRoute as jest.Mock;

    jest.clearAllMocks();
    mockUploadedCsv = DEFAULT_UPLOADED_CSV;
    mockGetEntityByFqn.mockResolvedValue(mockEntity);
    mockValidateCsvString.mockResolvedValue({
      jobId: 'test-job-id',
      message: 'Import is in progress.',
    });
    mockGetImportValidateAPIEntityType.mockReturnValue(
      jest.fn().mockResolvedValue({
        jobId: 'test-job-id',
        message: 'Import is in progress.',
      })
    );
    mockGetImportedEntityType.mockImplementation(
      (entityType: EntityType) => entityType
    );
    mockIsBulkEditRoute.mockReturnValue(false);
    mockGetEntityColumnsAndDataSourceFromCSV.mockReturnValue({
      columns: [
        { key: 'name', name: 'Name' },
        { key: 'description', name: 'Description' },
      ],
      dataSource: [
        { name: 'row1', description: 'desc1' },
        { name: 'row2', description: 'desc2' },
      ],
    });
    mockGetMetricColumnsAndDataSourceFromMetrics.mockReturnValue({
      columns: [
        { key: 'name*', name: 'Name' },
        { key: 'description', name: 'Description' },
      ],
      dataSource: [{ id: 'metric-1', 'name*': 'net_sales' }],
    });
    mockGetMetrics.mockResolvedValue({
      data: [],
      paging: {},
    });
    mockLocation.pathname = '/table/test.table/import';
    mockLocation.search = '';
    mockLocation.state = null;
  });

  describe('Render & Initial State', () => {
    it('should render without crashing', async () => {
      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('page-layout')).toBeInTheDocument();
      });
    });

    it('should render all required UI elements on initial load', async () => {
      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('title-breadcrumb')).toBeInTheDocument();
        expect(screen.getByTestId('stepper')).toBeInTheDocument();
        expect(screen.getByTestId('upload-file')).toBeInTheDocument();
      });
    });

    it('should start at UPLOAD step by default', async () => {
      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('upload-file')).toBeInTheDocument();
      });

      // Data grid should not be visible initially
      expect(screen.queryByTestId('data-grid')).not.toBeInTheDocument();
    });

    it('should fetch entity data on mount', async () => {
      renderComponent();

      await waitFor(() => {
        expect(mockGetEntityByFqn).toHaveBeenCalledWith(
          EntityType.TABLE,
          'test.table'
        );
      });
    });

    it('should not fetch entity when fqn is wildcard', async () => {
      const { useFqn } = require('../../../hooks/useFqn');
      useFqn.mockReturnValue({ fqn: '*' });

      renderComponent();

      await waitFor(() => {
        expect(mockGetEntityByFqn).not.toHaveBeenCalled();
      });
    });

    it('should render metrics breadcrumb for wildcard metric import', async () => {
      const { useFqn } = require('../../../hooks/useFqn');
      const { useRequiredParams } = require('../../../utils/useRequiredParams');
      useFqn.mockReturnValue({ fqn: '*' });
      useRequiredParams.mockReturnValue({ entityType: EntityType.METRIC });

      renderComponent('/metric/*/import');

      await waitFor(() => {
        expect(screen.getByTestId('title-breadcrumb')).toBeInTheDocument();
      });

      const breadcrumbItems = within(
        screen.getByTestId('title-breadcrumb')
      ).getAllByRole('listitem');

      expect(breadcrumbItems).toHaveLength(3);
      expect(breadcrumbItems[0]).toHaveTextContent('label.governance');
      expect(breadcrumbItems[1]).toHaveTextContent('label.metric-plural');
      expect(breadcrumbItems[2]).toHaveTextContent('label.import');
    });

    it('should render metrics breadcrumb for wildcard metric bulk edit', async () => {
      const { useFqn } = require('../../../hooks/useFqn');
      const { useRequiredParams } = require('../../../utils/useRequiredParams');
      useFqn.mockReturnValue({ fqn: '*' });
      useRequiredParams.mockReturnValue({ entityType: EntityType.METRIC });
      mockIsBulkEditRoute.mockReturnValue(true);

      renderComponent('/bulk/edit/metric/*');

      await waitFor(() => {
        expect(BulkEditEntity).toHaveBeenCalled();
      });

      const bulkEditEntityMock = BulkEditEntity as jest.Mock;
      const breadcrumbList =
        bulkEditEntityMock.mock.calls.at(-1)[0].breadcrumbList;

      expect(breadcrumbList).toEqual([
        {
          name: 'label.metric-plural',
          url: ROUTES.METRICS,
        },
      ]);
    });

    it('dispatches the CSV jobs refresh event to activate the tray when a preview starts', async () => {
      const { useFqn } = require('../../../hooks/useFqn');
      const { useRequiredParams } = require('../../../utils/useRequiredParams');
      useFqn.mockReturnValue({ fqn: '*' });
      useRequiredParams.mockReturnValue({ entityType: EntityType.METRIC });
      mockLocation.pathname = '/metric/*/import';
      const dispatchEventSpy = jest.spyOn(window, 'dispatchEvent');

      renderComponent('/metric/*/import');

      await uploadCsv();
      await startPreview();

      expect(dispatchEventSpy).toHaveBeenCalledWith(
        expect.objectContaining({ type: CSV_JOBS_REFRESH_EVENT })
      );

      dispatchEventSpy.mockRestore();
    });

    it('should render uploaded metric CSV preview with the shared bulk edit view', async () => {
      const { useFqn } = require('../../../hooks/useFqn');
      const { useRequiredParams } = require('../../../utils/useRequiredParams');
      const uploadedCsvData = [
        ['name', 'description'],
        ['row1', 'desc1'],
      ];
      useFqn.mockReturnValue({ fqn: '*' });
      useRequiredParams.mockReturnValue({ entityType: EntityType.METRIC });
      mockLocation.pathname = '/metric/*/import';

      renderComponent('/metric/*/import');

      await uploadCsv();
      await startPreview();

      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        socketCallback?.(
          JSON.stringify({
            jobId: 'test-job-id',
            status: 'STARTED',
            error: null,
          })
        );
        socketCallback?.(JSON.stringify(mockWebSocketResponse));
      });

      await act(async () => {
        const readStringCall = mockReadString.mock.calls[0];
        readStringCall?.[1]?.complete({
          data: uploadedCsvData,
        });
      });

      await waitFor(() => {
        expect(screen.getByTestId('bulk-edit-entity')).toBeInTheDocument();
      });

      expect(mockGetEntityColumnsAndDataSourceFromCSV).toHaveBeenCalledWith(
        uploadedCsvData,
        EntityType.METRIC,
        { user: true, team: true },
        true,
        false,
        true,
        expect.any(Function)
      );

      const bulkEditEntityMock = BulkEditEntity as jest.Mock;
      const latestProps = bulkEditEntityMock.mock.calls.at(-1)[0];

      expect(latestProps.workflowMode).toBe('import');
      expect(latestProps.isExportHydrationRequired).toBe(false);
      expect(latestProps.isNextDisabled).toBe(false);
      expect(latestProps.workflowHeaderConfig.currentLabel).toBe(
        'label.import'
      );
    });

    it('shows exported formula cells in the grid without the escape quote', async () => {
      const { useFqn } = require('../../../hooks/useFqn');
      const { useRequiredParams } = require('../../../utils/useRequiredParams');
      useFqn.mockReturnValue({ fqn: '*' });
      useRequiredParams.mockReturnValue({ entityType: EntityType.METRIC });
      mockLocation.pathname = '/metric/*/import';

      renderComponent('/metric/*/import');

      await uploadCsv();
      await startPreview();

      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        socketCallback?.(
          JSON.stringify({
            jobId: 'test-job-id',
            status: 'STARTED',
            error: null,
          })
        );
        socketCallback?.(JSON.stringify(mockWebSocketResponse));
      });

      await act(async () => {
        mockReadString.mock.calls[0]?.[1]?.complete({
          data: [
            ['name', 'description'],
            ['row1', `'=HYPERLINK("x")`],
            ['row2', "'- bullet"],
            ['row3', "''=kept quote"],
          ],
        });
      });

      await waitFor(() => {
        expect(screen.getByTestId('bulk-edit-entity')).toBeInTheDocument();
      });

      expect(mockGetEntityColumnsAndDataSourceFromCSV.mock.calls[0][0]).toEqual(
        [
          ['name', 'description'],
          ['row1', '=HYPERLINK("x")'],
          ['row2', '- bullet'],
          ['row3', "'=kept quote"],
        ]
      );
    });

    it('should hydrate wildcard metric bulk edit from listing API route scope', async () => {
      const { useFqn } = require('../../../hooks/useFqn');
      const { useRequiredParams } = require('../../../utils/useRequiredParams');
      const matchingMetric = {
        id: 'metric-1',
        name: 'net_sales',
        displayName: 'Net Sales',
      };
      const skippedMetric = {
        id: 'metric-2',
        name: 'gross_profit',
        displayName: 'Gross Profit',
      };
      useFqn.mockReturnValue({ fqn: '*' });
      useRequiredParams.mockReturnValue({ entityType: EntityType.METRIC });
      mockIsBulkEditRoute.mockReturnValue(true);
      mockLocation.pathname = '/bulk/edit/metric/*';
      mockLocation.state = {
        metricBulkEditScope: {
          mode: 'filtered',
          filters: {
            searchText: 'sales',
          },
        },
      };
      mockGetMetrics
        .mockResolvedValueOnce({
          data: [matchingMetric, skippedMetric],
          paging: { after: 'next-page' },
        })
        .mockResolvedValueOnce({
          data: [],
          paging: {},
        });

      renderComponent('/bulk/edit/metric/*');

      await waitFor(() => {
        expect(mockGetMetrics).toHaveBeenCalledTimes(2);
      });

      expect(mockGetMetrics).toHaveBeenCalledWith(
        expect.objectContaining({
          fields: '*',
          limit: 1000,
          include: Include.NonDeleted,
        }),
        expect.objectContaining({
          signal: expect.any(AbortSignal),
        })
      );
      expect(mockGetMetricColumnsAndDataSourceFromMetrics).toHaveBeenCalledWith(
        [matchingMetric],
        expect.any(Array),
        { user: true, team: true },
        true,
        true,
        expect.any(Function)
      );

      const bulkEditEntityMock = BulkEditEntity as jest.Mock;
      const latestProps = bulkEditEntityMock.mock.calls.at(-1)[0];

      expect(latestProps.isExportHydrationRequired).toBe(false);
    });

    it('should hydrate wildcard metric bulk edit from listing API without route state', async () => {
      const { useFqn } = require('../../../hooks/useFqn');
      const { useRequiredParams } = require('../../../utils/useRequiredParams');
      const metric = {
        id: 'metric-1',
        name: 'net_sales',
        displayName: 'Net Sales',
      };
      useFqn.mockReturnValue({ fqn: '*' });
      useRequiredParams.mockReturnValue({ entityType: EntityType.METRIC });
      mockIsBulkEditRoute.mockReturnValue(true);
      mockLocation.pathname = '/bulk/edit/metric/*';
      mockLocation.state = null;
      mockGetMetrics.mockResolvedValueOnce({
        data: [metric],
        paging: {},
      });

      renderComponent('/bulk/edit/metric/*');

      await waitFor(() => {
        expect(mockGetMetrics).toHaveBeenCalledWith(
          expect.objectContaining({
            fields: '*',
            limit: 1000,
            include: Include.NonDeleted,
          }),
          expect.objectContaining({
            signal: expect.any(AbortSignal),
          })
        );
      });

      expect(mockGetMetricColumnsAndDataSourceFromMetrics).toHaveBeenCalledWith(
        [metric],
        expect.any(Array),
        { user: true, team: true },
        true,
        true,
        expect.any(Function)
      );

      const bulkEditEntityMock = BulkEditEntity as jest.Mock;
      const latestProps = bulkEditEntityMock.mock.calls.at(-1)[0];

      expect(latestProps.isExportHydrationRequired).toBe(false);
    });
  });

  describe('Props Validation', () => {
    it('should handle missing entity gracefully', async () => {
      mockGetEntityByFqn.mockResolvedValue(null);

      renderComponent();

      await waitFor(() => {
        expect(screen.getByTestId('page-layout')).toBeInTheDocument();
      });

      // Should not crash
      expect(screen.queryByTestId('title-breadcrumb')).toBeInTheDocument();
    });

    it('should handle entity fetch error gracefully', async () => {
      const mockError = new Error('Failed to fetch entity');
      mockGetEntityByFqn.mockRejectedValue(mockError);

      renderComponent();

      // Component should still render even if entity fetch fails
      await waitFor(() => {
        expect(screen.getByTestId('page-layout')).toBeInTheDocument();
      });

      expect(screen.getByTestId('title-breadcrumb')).toBeInTheDocument();
      expect(screen.getByTestId('upload-file')).toBeInTheDocument();
    });

    it('should handle sourceEntityType from URL for test cases', async () => {
      const { useRequiredParams } = require('../../../utils/useRequiredParams');
      useRequiredParams.mockReturnValue({ entityType: EntityType.TEST_CASE });

      mockLocation.search = '?sourceEntityType=table';

      renderComponent('/testCase/test.table/import?sourceEntityType=table');

      // Component should render without crashing
      await waitFor(() => {
        expect(screen.getByTestId('page-layout')).toBeInTheDocument();
      });

      expect(screen.getByTestId('upload-file')).toBeInTheDocument();
    });
  });

  describe('User Interactions - CSV Upload', () => {
    it('downloads the CSV template as a BOM-prefixed UTF-8 file with the documented headers', async () => {
      (getCsvHeaderKey as jest.Mock).mockImplementation(
        jest.requireActual('../../../utils/CSV/CSV.utils').getCsvHeaderKey
      );
      const createObjectURL = jest.fn().mockReturnValue('blob:template');
      Object.defineProperty(URL, 'createObjectURL', {
        configurable: true,
        value: createObjectURL,
      });
      Object.defineProperty(URL, 'revokeObjectURL', {
        configurable: true,
        value: jest.fn(),
      });

      renderComponent();

      const templateButton = await screen.findByRole('button', {
        name: 'label.download label.csv label.template',
      });
      await waitFor(() => expect(templateButton).toBeEnabled());

      fireEvent.click(templateButton);

      const template = createObjectURL.mock.calls[0][0] as Blob;
      const bytes = await new Promise<Uint8Array>((resolve) => {
        const reader = new FileReader();
        reader.onload = () =>
          resolve(new Uint8Array(reader.result as ArrayBuffer));
        reader.readAsArrayBuffer(template);
      });

      expect(template.type).toBe('text/csv;charset=utf-8');
      expect([...bytes.slice(0, 3)]).toEqual([0xef, 0xbb, 0xbf]);
      expect(new TextDecoder().decode(bytes.slice(3)).split(/\r?\n/)[0]).toBe(
        'name*,description'
      );

      (getCsvHeaderKey as jest.Mock).mockReset();
    });

    it('should handle CSV file upload successfully', async () => {
      renderComponent();

      await uploadCsv();
      await startPreview();

      await waitFor(() => {
        expect(mockValidateCsvString).toHaveBeenCalled();
      });
    });

    it('should validate an upload that mixes line endings with one row per line', async () => {
      mockUploadedCsv =
        'name,description\r\nrow1,desc1\r\nrow2,desc2\nrow3,desc3\n';
      renderComponent();

      await uploadCsv();
      await startPreview();

      await waitFor(() => {
        expect(mockValidateCsvString).toHaveBeenCalled();
      });

      expect(mockValidateCsvString.mock.calls[0][0]).toBe(
        'name,description\nrow1,desc1\nrow2,desc2\nrow3,desc3\n'
      );
    });

    it('should disable upload when async job is in progress', async () => {
      renderComponent();

      await uploadCsv();
      await startPreview();

      // Simulate websocket response with job started
      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        if (socketCallback) {
          socketCallback(
            JSON.stringify({
              jobId: 'test-job-id',
              status: 'STARTED',
              error: null,
            })
          );
        }
      });

      await waitFor(() => {
        expect(
          screen.getByRole('button', {
            name: 'message.import-csv-parsing',
          })
        ).toBeDisabled();
      });
    });

    it('should show error toast on CSV upload failure', async () => {
      const mockError = new Error('Invalid CSV format');
      mockValidateCsvString.mockRejectedValue(mockError);

      renderComponent();

      await uploadCsv();
      await startPreview();

      await waitFor(() => {
        expect(mockShowErrorToast).toHaveBeenCalledWith(mockError);
      });
    });
  });

  describe('Async Behavior & WebSocket Integration', () => {
    it('should register websocket listener on mount', async () => {
      renderComponent();

      await waitFor(() => {
        expect(mockSocket.on).toHaveBeenCalledWith(
          'csvImportChannel',
          expect.any(Function)
        );
      });
    });

    it('should cleanup websocket listener on unmount', async () => {
      const { unmount } = renderComponent();

      await waitFor(() => {
        expect(mockSocket.on).toHaveBeenCalled();
      });

      unmount();

      expect(mockSocket.off).toHaveBeenCalledWith('csvImportChannel');
    });

    it('should handle websocket STARTED status', async () => {
      renderComponent();

      await uploadCsv();
      await startPreview();

      // Simulate websocket STARTED response
      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        if (socketCallback) {
          socketCallback(
            JSON.stringify({
              jobId: 'test-job-id',
              status: 'STARTED',
              error: null,
            })
          );
        }
      });

      await waitFor(() => {
        expect(
          screen.getByText('message.import-csv-processing-title')
        ).toBeInTheDocument();
      });
    });

    it('should handle websocket COMPLETED status with success', async () => {
      renderComponent();

      await uploadCsv();
      await startPreview();

      // Simulate STARTED
      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        if (socketCallback) {
          socketCallback(
            JSON.stringify({
              jobId: 'test-job-id',
              status: 'STARTED',
              error: null,
            })
          );
        }
      });

      // Simulate COMPLETED with success
      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        if (socketCallback) {
          socketCallback(JSON.stringify(mockWebSocketResponse));
        }
      });

      await waitFor(() => {
        expect(mockReadString).toHaveBeenCalled();
      });
    });

    describe('when the websocket misses the end of the job', () => {
      const POLLED_JOB_ID = '42';
      let setIntervalSpy: jest.SpyInstance;

      const runStatusPoll = async () => {
        const poll = setIntervalSpy.mock.calls
          .filter(
            ([, intervalMs]) => intervalMs === IMPORT_JOB_POLL_INTERVAL_MS
          )
          .at(-1)?.[0] as () => void;

        await act(async () => {
          poll();
        });
      };

      const sendSocketMessage = async (message: object) => {
        await act(async () => {
          mockSocket.on.mock.calls.find(
            (call) => call[0] === 'csvImportChannel'
          )?.[1](JSON.stringify(message));
        });
      };

      beforeEach(() => {
        setIntervalSpy = jest.spyOn(global, 'setInterval');
        mockValidateCsvString.mockResolvedValue({
          jobId: POLLED_JOB_ID,
          message: 'Import is in progress.',
        });
        const csvAPI = require('../../../rest/csvAPI');
        (csvAPI.getCsvAsyncJob as jest.Mock).mockResolvedValueOnce({
          jobId: POLLED_JOB_ID,
          operation: 'IMPORT',
          entityType: 'table',
          createdBy: 'admin',
          status: 'COMPLETED',
          message: 'Import completed.',
        });
      });

      afterEach(() => {
        setIntervalSpy.mockRestore();
      });

      it('learns that the job ended from the status poll', async () => {
        const csvAPI = require('../../../rest/csvAPI');
        (csvAPI.resolveCsvImportResult as jest.Mock).mockResolvedValueOnce(
          mockCSVImportResult
        );
        renderComponent();

        await uploadCsv();
        await startPreview();
        await runStatusPoll();

        await waitFor(() => {
          expect(mockReadString).toHaveBeenCalled();
        });

        expect(csvAPI.getCsvAsyncJob).toHaveBeenCalledWith(POLLED_JOB_ID);
        expect(csvAPI.resolveCsvImportResult).toHaveBeenCalledWith(
          POLLED_JOB_ID,
          undefined
        );
      });

      it('handles the end once when the socket and the poll both report it', async () => {
        const csvAPI = require('../../../rest/csvAPI');
        // Hold the result fetch open so the poll lands while the first end is still in hand.
        let releaseResult: (result: typeof mockCSVImportResult) => void =
          jest.fn();
        (csvAPI.resolveCsvImportResult as jest.Mock).mockImplementationOnce(
          () =>
            new Promise((resolve) => {
              releaseResult = resolve;
            })
        );
        renderComponent();

        await uploadCsv();
        await startPreview();
        await sendSocketMessage({
          jobId: POLLED_JOB_ID,
          status: 'COMPLETED',
          error: null,
        });
        await runStatusPoll();
        await act(async () => {
          releaseResult(mockCSVImportResult);
        });

        await waitFor(() => {
          expect(mockReadString).toHaveBeenCalled();
        });

        expect(csvAPI.getCsvAsyncJob).toHaveBeenCalledWith(POLLED_JOB_ID);
        expect(csvAPI.resolveCsvImportResult).toHaveBeenCalledTimes(1);
      });
    });

    it('should handle websocket COMPLETED status with failure', async () => {
      renderComponent();

      await uploadCsv();
      await startPreview();

      // Simulate STARTED
      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        if (socketCallback) {
          socketCallback(
            JSON.stringify({
              jobId: 'test-job-id',
              status: 'STARTED',
              error: null,
            })
          );
        }
      });

      // Simulate COMPLETED with failure
      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        if (socketCallback) {
          socketCallback(
            JSON.stringify({
              jobId: 'test-job-id',
              status: 'COMPLETED',
              result: {
                ...mockCSVImportResultFailure,
                numberOfRowsProcessed: 0,
              },
              error: null,
            })
          );
        }
      });

      // Should reset to upload step
      await waitFor(() => {
        expect(screen.getByText('metrics.csv')).toBeInTheDocument();
      });
    });

    it('should handle websocket COMPLETED status with aborted', async () => {
      renderComponent();

      await uploadCsv();
      await startPreview();

      // Simulate STARTED
      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        if (socketCallback) {
          socketCallback(
            JSON.stringify({
              jobId: 'test-job-id',
              status: 'STARTED',
              error: null,
            })
          );
        }
      });

      // Simulate COMPLETED with aborted
      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        if (socketCallback) {
          socketCallback(
            JSON.stringify({
              jobId: 'test-job-id',
              status: 'COMPLETED',
              result: mockCSVImportResultAborted,
              error: null,
            })
          );
        }
      });

      // Should show abort reason
      await waitFor(() => {
        expect(screen.getByTestId('abort-reason')).toBeInTheDocument();
        expect(
          screen.getByText(mockCSVImportResultAborted.abortReason)
        ).toBeInTheDocument();
      });
    });

    it('should handle websocket FAILED status', async () => {
      renderComponent();

      await uploadCsv();
      await startPreview();

      // Simulate STARTED
      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        if (socketCallback) {
          socketCallback(
            JSON.stringify({
              jobId: 'test-job-id',
              status: 'STARTED',
              error: null,
            })
          );
        }
      });

      // Simulate FAILED
      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        if (socketCallback) {
          socketCallback(
            JSON.stringify({
              jobId: 'test-job-id',
              status: 'FAILED',
              error: 'Processing failed',
            })
          );
        }
      });

      await waitFor(() => {
        expect(screen.getByTestId('banner')).toBeInTheDocument();
      });
    });

    it('should ignore websocket messages without jobId', async () => {
      renderComponent();

      await waitFor(() => {
        expect(mockSocket.on).toHaveBeenCalled();
      });

      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        if (socketCallback) {
          socketCallback(
            JSON.stringify({
              status: 'COMPLETED',
              result: mockCSVImportResult,
              error: null,
            })
          );
        }
      });

      // Should not process the message
      expect(mockReadString).not.toHaveBeenCalled();
    });

    it('should correlate websocket messages with the requested job', async () => {
      renderComponent();

      await uploadCsv();
      await startPreview();

      // Simulate STARTED with job-1
      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        if (socketCallback) {
          socketCallback(
            JSON.stringify({
              jobId: 'job-1',
              status: 'STARTED',
              error: null,
            })
          );
        }
      });

      // Clear mock calls
      mockReadString.mockClear();

      // Simulate COMPLETED for different job (job-2)
      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        if (socketCallback) {
          socketCallback(
            JSON.stringify({
              jobId: 'job-2',
              status: 'COMPLETED',
              result: mockCSVImportResult,
              error: null,
            })
          );
        }
      });

      // Should not process the message
      expect(mockReadString).not.toHaveBeenCalled();

      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        socketCallback?.(JSON.stringify(mockWebSocketResponse));
      });

      expect(mockReadString).toHaveBeenCalled();
    });
  });

  describe('Conditional & Edge Logic', () => {
    it('should show abort reason when validation is aborted', async () => {
      renderComponent();

      await uploadCsv();
      await startPreview();

      // Simulate aborted result
      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        if (socketCallback) {
          socketCallback(
            JSON.stringify({
              jobId: 'test-job-id',
              status: 'STARTED',
              error: null,
            })
          );
          socketCallback(
            JSON.stringify({
              jobId: 'test-job-id',
              status: 'COMPLETED',
              result: mockCSVImportResultAborted,
              error: null,
            })
          );
        }
      });

      await waitFor(() => {
        expect(screen.getByTestId('abort-reason')).toBeInTheDocument();
        expect(
          screen.getByText('CSV file contains invalid data')
        ).toBeInTheDocument();
      });
    });

    it('should handle retry after abort', async () => {
      renderComponent();

      await uploadCsv();
      await startPreview();

      // Simulate aborted result
      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        if (socketCallback) {
          socketCallback(
            JSON.stringify({
              jobId: 'test-job-id',
              status: 'STARTED',
              error: null,
            })
          );
          socketCallback(
            JSON.stringify({
              jobId: 'test-job-id',
              status: 'COMPLETED',
              result: mockCSVImportResultAborted,
              error: null,
            })
          );
        }
      });

      await waitFor(() => {
        expect(screen.getByTestId('cancel-button')).toBeInTheDocument();
      });

      const cancelButton = screen.getByTestId('cancel-button');
      await act(async () => {
        fireEvent.click(cancelButton);
      });

      // Should return to upload step
      await waitFor(() => {
        expect(screen.getByTestId('upload-file')).toBeInTheDocument();
      });
    });

    it('should call isBulkEditRoute to determine route type', async () => {
      renderComponent();

      await waitFor(() => {
        expect(mockIsBulkEditRoute).toHaveBeenCalled();
      });

      // Should show regular import UI when not bulk edit
      expect(screen.getByTestId('stepper')).toBeInTheDocument();
    });
  });

  describe('Browser-side CSV checks', () => {
    beforeEach(() => {
      mockReadCsvUpload.mockImplementation(readAsUploaded);
    });

    it('sends the normalized file and lists what was fixed and which rows will be skipped', async () => {
      mockReadCsvUpload.mockResolvedValueOnce({
        content: 'name*,description\nrow1,desc1\n',
        rowCount: 1,
        upload: {
          csv: 'name*,description\nrow1,desc1\n',
          rowCount: 1,
          notes: [{ kind: 'delimiter', delimiter: ';' }],
          issues: [{ kind: 'required', row: 2, column: 'name*' }],
          issueRowCount: 1,
        },
      });
      renderComponent();

      await uploadCsv();

      expect(await screen.findByTestId('csv-upload-notes')).toHaveTextContent(
        'message.csv-upload-converted-delimiter'
      );
      expect(screen.getByTestId('csv-upload-issues')).toHaveTextContent(
        'message.csv-upload-issue-required'
      );
      expect(mockReadCsvUpload).toHaveBeenCalledWith(
        expect.any(String),
        expect.anything(),
        expect.objectContaining({ targetFqn: 'test.table' })
      );
    });

    it('falls back to the file as read when the browser cannot parse it', async () => {
      renderComponent();

      await uploadCsv();

      expect(screen.queryByTestId('csv-upload-notes')).not.toBeInTheDocument();
      expect(screen.queryByTestId('csv-upload-issues')).not.toBeInTheDocument();
    });
  });

  describe('Negative & Failure Scenarios', () => {
    it('should handle network error during entity fetch', async () => {
      const networkError = new Error('Network request failed');
      mockGetEntityByFqn.mockRejectedValue(networkError);

      renderComponent();

      // Component should render without crashing despite network error
      await waitFor(() => {
        expect(screen.getByTestId('page-layout')).toBeInTheDocument();
      });

      expect(screen.getByTestId('upload-file')).toBeInTheDocument();
    });

    it('should handle invalid CSV data', async () => {
      const invalidCSVError = new Error('Invalid CSV format');
      mockValidateCsvString.mockRejectedValue(invalidCSVError);

      renderComponent();

      await uploadCsv();
      await startPreview();

      await waitFor(() => {
        expect(mockShowErrorToast).toHaveBeenCalledWith(invalidCSVError);
      });
    });

    it('should handle malformed websocket response', async () => {
      renderComponent();

      await waitFor(() => {
        expect(mockSocket.on).toHaveBeenCalled();
      });

      // Send invalid JSON
      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        if (socketCallback) {
          expect(() => {
            socketCallback('invalid json {');
          }).toThrow();
        }
      });

      // Component should not crash
      expect(screen.getByTestId('page-layout')).toBeInTheDocument();
    });

    it('should handle empty CSV file', async () => {
      mockGetEntityColumnsAndDataSourceFromCSV.mockReturnValue({
        columns: [],
        dataSource: [],
      });

      renderComponent();

      await uploadCsv();

      // Should handle gracefully
      expect(screen.getByTestId('page-layout')).toBeInTheDocument();
    });

    it('reuses the preview result when the grid was not edited', async () => {
      const mockValidateAPI = jest.fn();
      mockGetImportValidateAPIEntityType.mockReturnValue(mockValidateAPI);

      renderComponent();

      // First upload CSV to move to edit step
      await uploadCsv();
      await startPreview();

      // Simulate successful initial load
      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        if (socketCallback) {
          socketCallback(
            JSON.stringify({
              jobId: 'test-job-id',
              status: 'STARTED',
              error: null,
            })
          );
          socketCallback(JSON.stringify(mockWebSocketResponse));
        }
      });

      // Trigger CSV read completion
      await act(async () => {
        const readStringCall = mockReadString.mock.calls[0];
        if (readStringCall && readStringCall[1]?.complete) {
          readStringCall[1].complete({
            data: [
              ['name', 'description'],
              ['row1', 'desc1'],
            ],
          });
        }
      });

      // Should show data grid
      await waitFor(() => {
        expect(screen.getByTestId('data-grid')).toBeInTheDocument();
      });

      await act(async () => {
        fireEvent.click(screen.getByText('label.next'));
      });

      expect(mockValidateAPI).not.toHaveBeenCalled();
      expect(await screen.findByText('label.update')).toBeInTheDocument();
    });

    it('validates again when the grid was edited, and surfaces an API error', async () => {
      const apiError = new Error('Validation API failed');
      const mockValidateAPI = jest.fn().mockRejectedValue(apiError);
      mockGetImportValidateAPIEntityType.mockReturnValue(mockValidateAPI);
      const {
        useGridEditController,
      } = require('../../../hooks/useGridEditController');
      const defaultController = useGridEditController.getMockImplementation();
      let setRows: ((rows: Record<string, string>[]) => void) | undefined;
      let currentRows: Record<string, string>[] = [];
      useGridEditController.mockImplementation(
        ({
          dataSource,
          setDataSource,
        }: {
          dataSource: Record<string, string>[];
          setDataSource: (rows: Record<string, string>[]) => void;
        }) => {
          setRows = setDataSource;
          currentRows = dataSource;

          return defaultController?.({});
        }
      );

      try {
        renderComponent();

        // First upload CSV to move to edit step
        await uploadCsv();
        await startPreview();

        // Simulate successful initial load
        await act(async () => {
          const socketCallback = mockSocket.on.mock.calls.find(
            (call) => call[0] === 'csvImportChannel'
          )?.[1];

          if (socketCallback) {
            socketCallback(
              JSON.stringify({
                jobId: 'test-job-id',
                status: 'STARTED',
                error: null,
              })
            );
            socketCallback(JSON.stringify(mockWebSocketResponse));
          }
        });

        // Trigger CSV read completion
        await act(async () => {
          const readStringCall = mockReadString.mock.calls[0];
          if (readStringCall && readStringCall[1]?.complete) {
            readStringCall[1].complete({
              data: [
                ['name', 'description'],
                ['row1', 'desc1'],
              ],
            });
          }
        });

        // Should show data grid
        await waitFor(() => {
          expect(screen.getByTestId('data-grid')).toBeInTheDocument();
        });

        await act(async () => {
          setRows?.([...currentRows, { id: 'added', name: 'row2' }]);
        });
        await act(async () => {
          fireEvent.click(screen.getByText('label.next'));
        });

        await waitFor(() => {
          expect(mockShowErrorToast).toHaveBeenCalledWith(apiError);
        });
      } finally {
        useGridEditController.mockImplementation(defaultController);
      }
    });
  });

  describe('Accessibility', () => {
    it('should have accessible upload button', async () => {
      renderComponent();

      await waitFor(() => {
        const uploadButton = screen.getByTestId('upload-csv-button');

        expect(uploadButton).toBeInTheDocument();
        expect(uploadButton).toHaveTextContent('Upload CSV');
      });
    });

    it('should have navigation buttons in edit step', async () => {
      renderComponent();

      await uploadCsv();
      await startPreview();

      // Simulate move to edit step
      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        if (socketCallback) {
          socketCallback(
            JSON.stringify({
              jobId: 'test-job-id',
              status: 'STARTED',
              error: null,
            })
          );
          socketCallback(JSON.stringify(mockWebSocketResponse));
        }
      });

      await act(async () => {
        const readStringCall = mockReadString.mock.calls[0];
        if (readStringCall && readStringCall[1]?.complete) {
          readStringCall[1].complete({
            data: [
              ['name', 'description'],
              ['row1', 'desc1'],
            ],
          });
        }
      });

      await waitFor(() => {
        expect(screen.getByTestId('data-grid')).toBeInTheDocument();
      });

      // Should have navigation buttons
      expect(screen.getByText('label.previous')).toBeInTheDocument();
      expect(screen.getByText('label.next')).toBeInTheDocument();
    });
  });

  describe('Bulk Edit aborted websocket', () => {
    const abortedResult = {
      status: 'aborted',
      abortReason: 'CSV file contains invalid data',
      numberOfRowsProcessed: 0,
    };
    const bulkEditEntityMock = BulkEditEntity as jest.Mock;

    const restoreBulkEditEntityMock = () =>
      bulkEditEntityMock.mockImplementation(() => (
        <div data-testid="bulk-edit-entity">Bulk Edit Entity</div>
      ));

    afterEach(() => {
      restoreBulkEditEntityMock();
      const {
        useGridEditController,
      } = require('../../../hooks/useGridEditController');
      useGridEditController.mockImplementation(() => ({
        handleCopy: jest.fn(),
        handlePaste: jest.fn(),
        pushToUndoStack: jest.fn(),
        handleOnRowsChange: jest.fn(),
        setGridContainer: jest.fn(),
        handleAddRow: jest.fn(),
      }));
    });

    const emitSocket = async (response: Record<string, unknown>) => {
      await act(async () => {
        const socketCallback = mockSocket.on.mock.calls.find(
          (call) => call[0] === 'csvImportChannel'
        )?.[1];

        socketCallback?.(JSON.stringify(response));
      });
    };

    // Drives the page into a state where an async validation job is active in
    // bulk-edit mode, so a following COMPLETED frame is processed by the real
    // completion handler. Uses a functional BulkEditEntity mock to edit a cell
    // and trigger validate, plus a useGridEditController override that actually
    // persists row edits into page state.
    const setupActiveBulkEditValidationJob = async () => {
      const { useFqn } = require('../../../hooks/useFqn');
      const { useRequiredParams } = require('../../../utils/useRequiredParams');
      const {
        useGridEditController,
      } = require('../../../hooks/useGridEditController');
      const CSVUtils = require('../../../utils/CSV/CSV.utils');

      useFqn.mockReturnValue({ fqn: '*' });
      useRequiredParams.mockReturnValue({ entityType: EntityType.METRIC });
      mockIsBulkEditRoute.mockReturnValue(true);
      mockLocation.pathname = '/bulk/edit/metric/*';
      mockLocation.state = null;
      mockGetMetrics.mockResolvedValueOnce({
        data: [{ id: 'metric-1', name: 'net_sales', displayName: 'Net Sales' }],
        paging: {},
      });
      CSVUtils.getMetricColumnsAndDataSourceFromMetrics.mockReturnValue({
        columns: [
          { key: 'name*', name: 'Name', editable: true },
          { key: 'description', name: 'Description', editable: true },
        ],
        dataSource: [
          { id: 'metric-1', 'name*': 'net_sales', description: 'old' },
        ],
      });

      useGridEditController.mockImplementation(
        ({
          setDataSource,
        }: {
          setDataSource: (rows: Record<string, string>[]) => void;
        }) => ({
          handleCopy: jest.fn(),
          handlePaste: jest.fn(),
          pushToUndoStack: jest.fn(),
          handleOnRowsChange: (rows: Record<string, string>[]) =>
            setDataSource(rows),
          setGridContainer: jest.fn(),
          handleAddRow: jest.fn(),
        })
      );

      bulkEditEntityMock.mockImplementation(
        (props: Record<string, unknown>) => (
          <div data-testid="bulk-edit-entity">
            <span data-testid="active-step-prop">
              {props.activeStep as number}
            </span>
            <span data-testid="is-validating-prop">
              {props.isValidating ? 'true' : 'false'}
            </span>
            {(props.validationData as { abortReason?: string })
              ?.abortReason && (
              <span data-testid="abort-reason-prop">
                {(props.validationData as { abortReason?: string }).abortReason}
              </span>
            )}
            <button
              aria-label="Edit cell"
              data-testid="bulk-edit-edit-cell"
              onClick={() => {
                const rows = [
                  ...(props.dataSource as Record<string, string>[]),
                ];
                rows[0] = { ...rows[0], description: 'changed-value' };
                (
                  props.handleOnRowsChange as (
                    rows: Record<string, string>[]
                  ) => void
                )(rows);
              }}
            />
            <button
              aria-label="Validate"
              data-testid="bulk-edit-validate"
              onClick={() => {
                void (props.handleValidate as () => Promise<void>)();
              }}
            />
          </div>
        )
      );

      renderComponent('/bulk/edit/metric/*');

      // Wait for listing hydration to settle the grid at the edit step.
      await waitFor(() => {
        expect(bulkEditEntityMock).toHaveBeenCalled();
        expect(
          CSVUtils.getMetricColumnsAndDataSourceFromMetrics
        ).toHaveBeenCalled();
      });
      await waitFor(() => {
        expect(screen.getByTestId('active-step-prop')).toHaveTextContent('1');
      });

      // Record an edit so handleValidate doesn't early-return on no changes.
      await act(async () => {
        fireEvent.click(screen.getByTestId('bulk-edit-edit-cell'));
      });

      // Kick off the async validation. The mocked validate API resolves with
      // jobId 'test-job-id', which activateRequestedImportJob stores as the
      // active job — the precondition for a COMPLETED frame to be processed.
      await act(async () => {
        fireEvent.click(screen.getByTestId('bulk-edit-validate'));
      });

      // Wait for handleValidate's async API to resolve and for
      // activateRequestedImportJob to store the active job before emitting a
      // COMPLETED frame; otherwise the websocket handler drops it.
      await waitFor(() => {
        const lastCall = bulkEditEntityMock.mock.calls.at(-1);

        expect(lastCall?.[0].activeAsyncImportJob?.jobId).toBe('test-job-id');
      });

      // The footer buttons gate on `isValidating`, so it must be true while the
      // async validation job is in flight (i.e. before the COMPLETED frame).
      await waitFor(() => {
        expect(screen.getByTestId('is-validating-prop')).toHaveTextContent(
          'true'
        );
      });
    };

    it('keeps the grid mounted on EDIT_VALIDATE and surfaces the abort reason when a bulk-edit validation is aborted', async () => {
      await setupActiveBulkEditValidationJob();

      // Emit the COMPLETED/aborted frame the way the background-jobs tray
      // cancellation would: jobId matches the active job.
      await emitSocket({
        jobId: 'test-job-id',
        status: 'COMPLETED',
        result: abortedResult,
        error: null,
      });

      // The grid stays mounted on the edit step — not reset to step 0.
      await waitFor(() => {
        expect(screen.getByTestId('bulk-edit-entity')).toBeInTheDocument();
      });

      expect(screen.getByTestId('active-step-prop')).toHaveTextContent('1');
      expect(screen.queryByTestId('active-step-prop')).not.toHaveTextContent(
        '0'
      );

      // The abort reason is forwarded to the grid so the user can see why the
      // validation stopped (BulkEditEntity renders it as an error banner).
      expect(screen.getByTestId('abort-reason-prop')).toHaveTextContent(
        abortedResult.abortReason
      );

      // The completion handler must clear `isValidating` so the footer cancel/
      // validate buttons are reusable after an abort.
      expect(screen.getByTestId('is-validating-prop')).toHaveTextContent(
        'false'
      );
    });

    it('keeps the grid mounted when a bulk-edit validation fails before processing any rows', async () => {
      await setupActiveBulkEditValidationJob();

      await emitSocket({
        jobId: 'test-job-id',
        status: 'COMPLETED',
        result: {
          status: 'failure',
          numberOfRowsProcessed: 0,
          numberOfRowsFailed: 0,
        },
        error: null,
      });

      await waitFor(() => {
        expect(screen.getByTestId('bulk-edit-entity')).toBeInTheDocument();
      });

      expect(screen.getByTestId('active-step-prop')).toHaveTextContent('1');

      // Empty-failure also clears `isValidating` so the footer recovers.
      expect(screen.getByTestId('is-validating-prop')).toHaveTextContent(
        'false'
      );
    });

    it('still resets to the upload step when the import wizard (non-bulk-edit) validation is aborted', async () => {
      // Control: the import wizard keeps the old reset-to-upload behavior, which
      // is correct there because it has a step-0 abort/upload surface.
      mockLocation.pathname = '/table/test.table/import';
      mockGetEntityColumnsAndDataSourceFromCSV.mockReturnValue({
        columns: [
          { key: 'name', name: 'Name' },
          { key: 'description', name: 'Description' },
        ],
        dataSource: [
          { name: 'row1', description: 'desc1' },
          { name: 'row2', description: 'desc2' },
        ],
      });

      renderComponent();

      await uploadCsv();
      await startPreview();

      // STARTED + COMPLETED/aborted — mirrors the existing aborted-path test.
      await emitSocket({
        jobId: 'test-job-id',
        status: 'STARTED',
        error: null,
      });
      await emitSocket({
        jobId: 'test-job-id',
        status: 'COMPLETED',
        result: mockCSVImportResultAborted,
        error: null,
      });

      // Import wizard shows its abort-reason card at the upload step.
      await waitFor(() => {
        expect(screen.getByTestId('abort-reason')).toBeInTheDocument();
      });
    });
  });
});
