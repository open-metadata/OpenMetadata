/*
 *  Copyright 2024 Collate.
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
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { act } from 'react';
import ResizablePanels from '../../components/common/ResizablePanels/ResizablePanels';
import {
  deployIngestionPipelineById,
  getAllIngestionPipelines,
  updateIngestionPipeline,
} from '../../rest/ingestionPipelineAPI';
import { getServiceByFQN, patchService } from '../../rest/serviceAPI';
import EditConnectionFormPage from './EditConnectionFormPage.component';

const mockServiceData = {
  id: 'a831deb9-143e-4832-9eb2-82f635b6964b',
  name: 'mySQL',
  fullyQualifiedName: 'mySQL',
  serviceType: 'Mysql',
  connection: {
    config: {
      type: 'Mysql',
      scheme: 'mysql+pymysql',
      username: 'openmetadata_user',
      authType: {
        password: '*********',
      },
      hostPort: 'host.docker.internal:3306',
      supportsMetadataExtraction: true,
      supportsDBTExtraction: true,
      supportsProfiler: true,
      supportsQueryComment: true,
    },
  },
};

const ERROR = 'Error';

const mockPipelines = [
  {
    id: 'metadata-pipeline-id',
    name: 'metadata_pipeline',
    pipelineType: 'metadata',
    deployed: true,
    sourceConfig: {
      config: {
        type: 'DatabaseMetadata',
        tableFilterPattern: { includes: [], excludes: [] },
      },
    },
  },
  {
    id: 'other-metadata-pipeline-id',
    name: 'other_metadata_pipeline',
    pipelineType: 'metadata',
    sourceConfig: { config: { type: 'DatabaseMetadata' } },
  },
];

const mockTableFilterPayload = {
  tableFilterPattern: { includes: [], excludes: ['.*big_ctas_data.*'] },
};

const mockNavigate = jest.fn();

jest.mock('@openmetadata/ui-core-components', () => ({
  ...jest.requireActual('@openmetadata/ui-core-components'),
  EmptyPlaceholder: jest.fn(() => <div>ErrorPlaceHolder</div>),
}));

jest.mock('../../hoc/withPageLayout', () => ({
  withPageLayout: jest.fn().mockImplementation((Component) => Component),
}));

jest.mock('../../components/common/ResizablePanels/ResizablePanels', () =>
  jest.fn().mockImplementation(({ firstPanel, secondPanel }) => (
    <>
      <div>{firstPanel.children}</div>
      <div>{secondPanel.children}</div>
    </>
  ))
);

jest.mock('../../components/common/ServiceDocPanel/ServiceDocPanel', () =>
  jest.fn().mockImplementation(({ activeField }) => (
    <div data-testid="service-doc-panel">
      <div>ServiceDocPanel</div>
      <div data-testid="active-field">{activeField}</div>
    </div>
  ))
);

jest.mock('../../components/common/Loader/Loader', () =>
  jest.fn().mockImplementation(() => <div>Loader</div>)
);

jest.mock(
  '../../components/Settings/Services/ServiceConfig/ConnectionConfigForm',
  () => {
    const { forwardRef } = require('react');

    type Props = {
      onFocus: (field: string) => void;
      onSave: (e: { formData: unknown }) => void;
    };
    type Handle = { submit: () => void; isSubmitDisabled: boolean };

    return forwardRef(
      ({ onFocus, onSave }: Props, ref: React.MutableRefObject<Handle>) => {
        if (ref) {
          ref.current = {
            submit: () => onSave({ formData: {} }),
            isSubmitDisabled: false,
          };
        }

        return (
          <div>
            <div>ConnectionConfigForm</div>
            <input
              data-testid="connection-field"
              type="text"
              onFocus={() => onFocus('testField')}
            />
          </div>
        );
      }
    );
  }
);

// Mutable so a test can submit an unchanged payload and reach the
// nothing-to-patch branch.
let mockFiltersSavePayload: Record<string, unknown> = { testData: 'test' };

jest.mock(
  '../../components/Settings/Services/ServiceConfig/FiltersConfigForm',
  () =>
    jest.fn().mockImplementation(({ onSave }) => (
      <div>
        <div>FiltersConfigForm</div>
        <button
          data-testid="filters-save-button"
          onClick={() => onSave({ formData: mockFiltersSavePayload })}>
          label.save
        </button>
      </div>
    ))
);

jest.mock(
  '../../components/Settings/Services/ServiceConfig/ApplyFiltersToPipelines',
  () =>
    jest.fn().mockImplementation(
      ({
        isEnabled,
        pipelines,
        onEnabledChange,
        onSelectedPipelineIdsChange,
      }) =>
        pipelines.length > 0 && (
          <div data-testid="apply-filters-to-pipelines">
            <button
              data-testid="opt-in-apply-filters"
              onClick={() => onEnabledChange(!isEnabled)}>
              opt-in
            </button>
            {pipelines.map(({ id, name }: { id: string; name: string }) => (
              <button
                data-testid={`select-${name.replaceAll('_', '-')}`}
                key={id}
                onClick={() => onSelectedPipelineIdsChange([id])}>
                select
              </button>
            ))}
          </div>
        )
    )
);

jest.mock('../../rest/ingestionPipelineAPI', () => ({
  deployIngestionPipelineById: jest.fn().mockResolvedValue({}),
  getAllIngestionPipelines: jest.fn().mockResolvedValue([]),
  updateIngestionPipeline: jest.fn().mockResolvedValue({}),
}));

jest.mock('../../utils/ServiceConnectionUtils', () => ({
  ...jest.requireActual('../../utils/ServiceConnectionUtils'),
  loadConnectionSchema: jest.fn().mockResolvedValue({
    schema: {
      properties: {
        hostPort: { type: 'string' },
        databaseFilterPattern: { type: 'object' },
        schemaFilterPattern: { type: 'object' },
        tableFilterPattern: { type: 'object' },
      },
    },
    uiSchema: {},
  }),
}));

jest.mock(
  '../../components/Settings/Services/Ingestion/IngestionStepper/IngestionStepper.component',
  () => jest.fn().mockImplementation(() => <div>IngestionStepper</div>)
);

jest.mock(
  '../../components/common/NavigationGuardModal/NavigationGuardModal',
  () => ({
    NavigationGuardModal: jest.fn().mockImplementation(({ isOpen, onLeave }) =>
      isOpen ? (
        <button data-testid="modal-leave" onClick={onLeave}>
          Leave
        </button>
      ) : null
    ),
  })
);

jest.mock('../../utils/ConnectionsRouterClassBase', () => ({
  __esModule: true,
  default: {
    getPathByServiceFQN: jest.fn().mockReturnValue('/service/path'),
  },
}));

jest.mock('../../hooks/useFqn', () => ({
  useFqn: jest.fn().mockImplementation(() => ({ fqn: '' })),
}));

jest.mock('../../rest/serviceAPI', () => ({
  getServiceByFQN: jest
    .fn()
    .mockImplementation(() => Promise.resolve(mockServiceData)),
  patchService: jest
    .fn()
    .mockImplementation(() => Promise.resolve(mockServiceData)),
}));

jest.mock('../../utils/EntityDisplayUtils', () => ({
  getServiceLogo: jest.fn().mockReturnValue(''),
}));

jest.mock('../../utils/EntityDisplayPureUtils', () => ({
  getEntityMissingError: jest.fn(),
}));

jest.mock('../../utils/EntityNameUtils', () => ({
  getEntityName: jest.fn(),
}));

jest.mock('../../utils/RouterUtils', () => ({
  getPathByServiceFQN: jest.fn(),
  getSettingPath: jest.fn(),
}));

jest.mock('../../utils/ServiceUtilClassBase', () => ({
  getEditConfigData: jest.fn().mockReturnValue({}),
  setEditServiceDetails: jest.fn(),
}));

const mockGetServiceType = jest.fn().mockReturnValue('database');

jest.mock('../../utils/ServicePureUtils', () => ({
  getServiceCategoryLabel: jest.requireActual('../../utils/ServicePureUtils')
    .getServiceCategoryLabel,
  getServiceRouteFromServiceType: jest.fn(),
  getServiceType: jest.fn((category) => mockGetServiceType(category)),
}));

const mockShowErrorToast = jest.fn();

jest.mock('../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn((...args) => mockShowErrorToast(...args)),
}));

jest.mock('react-router-dom', () => ({
  useParams: jest.fn().mockReturnValue({ serviceCategory: 'databaseServices' }),
  useNavigate: jest.fn().mockImplementation(() => mockNavigate),
}));

const mockProps = {
  pageTitle: 'edit-connection',
};

describe('EditConnectionFormPage component', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockFiltersSavePayload = { testData: 'test' };
  });

  it('should leave the form when saving with nothing changed', async () => {
    const mockPatchService = patchService as jest.Mock;
    // Submitting the config unchanged makes the JSON patch empty.
    mockFiltersSavePayload = {};

    await act(async () => {
      render(<EditConnectionFormPage {...mockProps} />);
    });

    await act(async () => {
      fireEvent.click(screen.getByTestId('next-button'));
    });

    await act(async () => {
      fireEvent.click(screen.getByTestId('filters-save-button'));
    });

    expect(mockPatchService).not.toHaveBeenCalled();
    expect(mockNavigate).toHaveBeenCalled();
  });

  it('should render all necessary elements', async () => {
    const mockGetServiceByFQN = getServiceByFQN as jest.Mock;
    await act(async () => {
      render(<EditConnectionFormPage {...mockProps} />);
    });

    expect(mockGetServiceByFQN).toHaveBeenCalled();
    expect(screen.getByText('label.database-plural')).toBeInTheDocument();
    expect(
      screen.getByText('message.edit-service-entity-connection')
    ).toBeInTheDocument();
    expect(screen.getByText('ServiceDocPanel')).toBeInTheDocument();
  });

  it('should show ErrorPlaceHolder if get 404 error during service fetch', async () => {
    (getServiceByFQN as jest.Mock).mockRejectedValueOnce({
      response: {
        status: 404,
      },
    });

    await act(async () => {
      render(<EditConnectionFormPage {...mockProps} />);
    });

    expect(screen.getByText('ErrorPlaceHolder')).toBeInTheDocument();
  });

  it('showErrorTost should be call when GetServiceByFQN fails', async () => {
    (getServiceByFQN as jest.Mock).mockRejectedValueOnce(ERROR);

    await act(async () => {
      render(<EditConnectionFormPage {...mockProps} />);
    });

    expect(mockShowErrorToast).toHaveBeenCalledTimes(1);
  });

  it('should handle form submission in step 1', async () => {
    await act(async () => {
      render(<EditConnectionFormPage {...mockProps} />);
    });

    const nextButton = screen.getByTestId('next-button');
    await act(async () => {
      fireEvent.click(nextButton);
    });

    expect(screen.getByText('FiltersConfigForm')).toBeInTheDocument();
  });

  it('should handle back navigation from step 2 to step 1', async () => {
    await act(async () => {
      render(<EditConnectionFormPage {...mockProps} />);
    });

    // Move to step 2
    await act(async () => {
      fireEvent.click(screen.getByTestId('next-button'));
    });

    // Click footer back button → confirmation modal appears
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'label.back' }));
    });

    // Confirm leaving step 2
    await act(async () => {
      fireEvent.click(screen.getByTestId('modal-leave'));
    });

    expect(screen.getByText('ConnectionConfigForm')).toBeInTheDocument();
  });

  it('should handle service update in step 2', async () => {
    const mockPatchService = patchService as jest.Mock;

    await act(async () => {
      render(<EditConnectionFormPage {...mockProps} />);
    });

    // Move to step 2
    await act(async () => {
      fireEvent.click(screen.getByTestId('next-button'));
    });

    // Submit filters form in step 2
    await act(async () => {
      fireEvent.click(screen.getByTestId('filters-save-button'));
    });

    expect(mockPatchService).toHaveBeenCalled();
  });

  it('should handle service update error in step 2', async () => {
    const mockPatchService = patchService as jest.Mock;
    mockPatchService.mockRejectedValueOnce(new Error('Update failed'));

    await act(async () => {
      render(<EditConnectionFormPage {...mockProps} />);
    });

    // Move to step 2
    await act(async () => {
      fireEvent.click(screen.getByTestId('next-button'));
    });

    // Submit filters form in step 2
    await act(async () => {
      fireEvent.click(screen.getByTestId('filters-save-button'));
    });

    expect(mockShowErrorToast).toHaveBeenCalled();
  });

  it('should handle field focus', async () => {
    render(<EditConnectionFormPage {...mockProps} />);

    await waitFor(() => {
      expect(screen.getByTestId('connection-field')).toBeInTheDocument();
    });

    const inputField = screen.getByTestId('connection-field');
    fireEvent.focus(inputField);

    await waitFor(() => {
      const activeFieldElement = screen.getByTestId('active-field');

      expect(activeFieldElement).toHaveTextContent('testField');
    });
  });

  it('should handle cancel button click', async () => {
    await act(async () => {
      render(<EditConnectionFormPage {...mockProps} />);
    });

    // Footer back button at step 1 calls onCancel → navigate(-1)
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'label.back' }));
    });

    expect(mockNavigate).toHaveBeenCalled();
  });

  it('should hand the scroll to the full-width panel, not the centred form body', async () => {
    // Otherwise the blank margins beside the form belong to an overflow:hidden ancestor and the
    // wheel does nothing there.
    await act(async () => {
      render(<EditConnectionFormPage {...mockProps} />);
    });

    const { firstPanel } = (ResizablePanels as jest.Mock).mock.calls[0][0];

    expect(firstPanel.allowScroll).toBe(true);
  });

  it('should show loader while fetching service details', async () => {
    const mockGetServiceByFQN = getServiceByFQN as jest.Mock;
    mockGetServiceByFQN.mockImplementationOnce(
      () =>
        new Promise((resolve) =>
          setTimeout(() => resolve(mockServiceData), 100)
        )
    );

    render(<EditConnectionFormPage {...mockProps} />);

    expect(screen.getByText('Loader')).toBeInTheDocument();
  });

  describe('applying the filters to ingestion pipelines', () => {
    const goToFiltersStep = async () => {
      await act(async () => {
        render(<EditConnectionFormPage {...mockProps} />);
      });
      await act(async () => {
        fireEvent.click(screen.getByTestId('next-button'));
      });
    };

    const saveFilters = async () => {
      await act(async () => {
        fireEvent.click(screen.getByTestId('filters-save-button'));
      });
    };

    beforeEach(() => {
      (getAllIngestionPipelines as jest.Mock).mockResolvedValue(mockPipelines);
      mockFiltersSavePayload = mockTableFilterPayload;
    });

    afterEach(() => {
      (getAllIngestionPipelines as jest.Mock).mockResolvedValue([]);
    });

    it('should not offer the option when the service has no pipeline with filters', async () => {
      (getAllIngestionPipelines as jest.Mock).mockResolvedValue([]);

      await goToFiltersStep();

      expect(
        screen.queryByTestId('apply-filters-to-pipelines')
      ).not.toBeInTheDocument();
    });

    it('should leave every pipeline alone unless the user opts in', async () => {
      await goToFiltersStep();

      expect(
        screen.getByTestId('apply-filters-to-pipelines')
      ).toBeInTheDocument();

      await saveFilters();

      expect(patchService).toHaveBeenCalled();
      expect(updateIngestionPipeline).not.toHaveBeenCalled();
    });

    it('should replace the filters of the selected pipeline only', async () => {
      await goToFiltersStep();
      fireEvent.click(screen.getByTestId('opt-in-apply-filters'));
      fireEvent.click(screen.getByTestId('select-metadata-pipeline'));

      await saveFilters();

      expect(patchService).toHaveBeenCalled();
      expect(updateIngestionPipeline).toHaveBeenCalledTimes(1);
      expect(updateIngestionPipeline).toHaveBeenCalledWith(
        'metadata-pipeline-id',
        [
          {
            op: 'add',
            path: '/sourceConfig/config/tableFilterPattern',
            value: mockTableFilterPayload.tableFilterPattern,
          },
        ]
      );
      expect(deployIngestionPipelineById).toHaveBeenCalledWith(
        'metadata-pipeline-id'
      );
      expect(mockNavigate).toHaveBeenCalledWith('/service/path');
    });

    it('should not deploy a selected pipeline that was never deployed', async () => {
      await goToFiltersStep();
      fireEvent.click(screen.getByTestId('opt-in-apply-filters'));
      fireEvent.click(screen.getByTestId('select-other-metadata-pipeline'));

      await saveFilters();

      expect(updateIngestionPipeline).toHaveBeenCalledWith(
        'other-metadata-pipeline-id',
        expect.any(Array)
      );
      expect(deployIngestionPipelineById).not.toHaveBeenCalled();
    });

    it('should report a failed redeploy apart from the saved filters', async () => {
      (deployIngestionPipelineById as jest.Mock).mockRejectedValueOnce(
        new Error(ERROR)
      );

      await goToFiltersStep();
      fireEvent.click(screen.getByTestId('opt-in-apply-filters'));
      fireEvent.click(screen.getByTestId('select-metadata-pipeline'));

      await saveFilters();

      expect(updateIngestionPipeline).toHaveBeenCalledTimes(1);
      expect(mockShowErrorToast).toHaveBeenCalledWith(
        new Error(ERROR),
        'server.ingestion-workflow-operation-error'
      );
      expect(mockNavigate).toHaveBeenCalledWith('/service/path');
    });

    it('should update the selected pipeline even when the connection is unchanged', async () => {
      // Nothing new for the service, so only the pipeline patch is sent.
      mockFiltersSavePayload = {};
      (getServiceByFQN as jest.Mock).mockResolvedValueOnce({
        ...mockServiceData,
        connection: {
          config: {
            ...mockServiceData.connection.config,
            ...mockTableFilterPayload,
          },
        },
      });

      await goToFiltersStep();
      fireEvent.click(screen.getByTestId('opt-in-apply-filters'));
      fireEvent.click(screen.getByTestId('select-metadata-pipeline'));

      await saveFilters();

      expect(patchService).not.toHaveBeenCalled();
      expect(updateIngestionPipeline).toHaveBeenCalledTimes(1);
      expect(mockNavigate).toHaveBeenCalledWith('/service/path');
    });

    it('should name the pipeline that failed to update and still leave the form', async () => {
      (updateIngestionPipeline as jest.Mock).mockRejectedValueOnce(
        new Error(ERROR)
      );

      await goToFiltersStep();
      fireEvent.click(screen.getByTestId('opt-in-apply-filters'));
      fireEvent.click(screen.getByTestId('select-metadata-pipeline'));

      await saveFilters();

      expect(mockShowErrorToast).toHaveBeenCalledWith(
        new Error(ERROR),
        'server.entity-updating-error'
      );
      expect(mockNavigate).toHaveBeenCalledWith('/service/path');
    });
  });
});
