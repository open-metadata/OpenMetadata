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
} from '@testing-library/react';
import React from 'react';
import { TestSuite } from '../../../generated/tests/testSuite';
import {
  addIngestionPipeline,
  deployIngestionPipelineById,
} from '../../../rest/ingestionPipelineAPI';
import { deleteEntity } from '../../../rest/miscAPI';
import {
  addTestCasesToLogicalTestSuiteBulk,
  createTestSuites,
} from '../../../rest/testAPI';
import * as ToastUtils from '../../../utils/ToastUtils';
import BundleSuiteFormDrawer from './BundleSuiteFormDrawer';

// ---------------------------------------------------------------------------
// Module mocks
// ---------------------------------------------------------------------------

jest.mock('../../../rest/testAPI', () => ({
  createTestSuites: jest.fn(),
  addTestCasesToLogicalTestSuiteBulk: jest.fn(),
}));

jest.mock('../../../rest/miscAPI', () => ({
  deleteEntity: jest.fn(),
}));

jest.mock('../../../rest/ingestionPipelineAPI', () => ({
  addIngestionPipeline: jest.fn(),
  deployIngestionPipelineById: jest.fn(),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showSuccessToast: jest.fn(),
  showErrorToast: jest.fn(),
}));

jest.mock('../../../hooks/useApplicationStore', () => ({
  useApplicationStore: jest.fn().mockReturnValue({
    currentUser: { id: 'user-1', name: 'tester' },
  }),
}));

jest.mock(
  '../../../context/AirflowStatusProvider/AirflowStatusProvider',
  () => ({
    useAirflowStatus: jest.fn().mockReturnValue({ isAirflowAvailable: true }),
  })
);

jest.mock('../../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: jest.fn().mockReturnValue({
    permissions: {
      ingestionPipeline: { Create: true },
    },
  }),
}));

// Mock BundleSuiteFormBody so tests can drive form values directly
jest.mock('./BundleSuiteFormBody', () => ({
  __esModule: true,
  default: jest.fn(({ errorMessage }: { errorMessage?: string }) => (
    <div data-testid="bundle-suite-form-body">
      {errorMessage && <div data-testid="error-message">{errorMessage}</div>}
    </div>
  )),
}));

// Minimal useFormDrawerWithHook mock: renders form content and exposes a submit
// trigger so tests can exercise the submit path without real Drawer chrome.
let capturedOnSubmit: ((data: unknown) => Promise<void>) | undefined;
let capturedOnClose: (() => void) | undefined;

jest.mock('../../common/atoms/drawer/useFormDrawer', () => ({
  useFormDrawerWithHook: jest.fn(
    ({
      form: formNode,
      onSubmit,
      onClose,
    }: {
      form: React.ReactNode;
      onSubmit: (data: unknown) => Promise<void>;
      onClose?: () => void;
    }) => {
      capturedOnSubmit = onSubmit;
      capturedOnClose = onClose;

      return {
        formDrawer: (
          <div data-testid="form-drawer">
            {formNode}
            <button
              data-testid="trigger-submit"
              onClick={() => capturedOnSubmit?.({})}>
              submit
            </button>
            <button
              data-testid="trigger-cancel"
              onClick={() => capturedOnClose?.()}>
              cancel
            </button>
          </div>
        ),
        openDrawer: jest.fn(),
        // Mirror the drawer atoms: every close path ends in the base drawer's
        // onClose (the drawer config's dismissal funnel).
        closeDrawer: jest.fn(() => onClose?.()),
        isOpen: false,
        isSubmitting: false,
        toggleDrawer: jest.fn(),
      };
    }
  ),
}));

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

const mockTestSuite: TestSuite = {
  id: 'ts-1',
  name: 'my-suite',
  fullyQualifiedName: 'my-suite',
};

const mockCreateTestSuites = createTestSuites as jest.Mock;
const mockAddBulk = addTestCasesToLogicalTestSuiteBulk as jest.Mock;
const mockDeleteEntity = deleteEntity as jest.Mock;
const mockAddIngestionPipeline = addIngestionPipeline as jest.Mock;
const mockDeployPipeline = deployIngestionPipelineById as jest.Mock;
const mockShowSuccessToast = ToastUtils.showSuccessToast as jest.Mock;

const defaultProps = {
  open: true,
  onClose: jest.fn(),
  onSuccess: jest.fn(),
};

const renderDrawer = (
  props: Partial<React.ComponentProps<typeof BundleSuiteFormDrawer>> = {}
) => render(<BundleSuiteFormDrawer {...defaultProps} {...props} />);

// ---------------------------------------------------------------------------
// Tests
// ---------------------------------------------------------------------------

describe('BundleSuiteFormDrawer', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    capturedOnSubmit = undefined;
    capturedOnClose = undefined;
    mockCreateTestSuites.mockReset().mockResolvedValue(mockTestSuite);
    mockAddBulk.mockReset().mockResolvedValue({});
    mockDeleteEntity.mockResolvedValue({});
    mockAddIngestionPipeline.mockResolvedValue({ id: 'pipe-1' });
    mockDeployPipeline.mockResolvedValue({});
  });

  it('funnels every dismissal through onClose so the parent is notified exactly once', async () => {
    const onClose = jest.fn();
    await act(async () => {
      renderDrawer({ onClose });
    });

    expect(capturedOnClose).toBeDefined();

    await act(async () => {
      capturedOnClose?.();
    });

    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('calls onClose exactly once on a successful submit', async () => {
    const onClose = jest.fn();
    await act(async () => {
      renderDrawer({ onClose });
    });

    await act(async () => {
      await capturedOnSubmit?.({
        name: 'my-suite',
        testCaseSelection: { selectAll: true, includeIds: [], excludeIds: [] },
        enableScheduler: false,
      });
    });

    await waitFor(() => {
      expect(onClose).toHaveBeenCalledTimes(1);
    });
  });

  it('renders the form drawer and body when open is true', async () => {
    await act(async () => {
      renderDrawer();
    });

    expect(screen.getByTestId('form-drawer')).toBeInTheDocument();
    expect(screen.getByTestId('bundle-suite-form-body')).toBeInTheDocument();
  });

  it('seeds preselected test cases into the form value so submit includes them', async () => {
    await act(async () => {
      renderDrawer({
        initialValues: {
          name: 'suite-from-selection',
          testCases: [
            { id: 'tc-1', name: 'test-1' },
            { id: 'tc-2', name: 'test-2' },
          ] as never,
        },
      });
    });

    // Submit through the real HookForm so react-hook-form resolves the
    // seeded default values (not a hand-built payload).
    const formElement = document.querySelector('form');
    await act(async () => {
      fireEvent.submit(formElement as HTMLFormElement);
    });

    await waitFor(() => {
      expect(mockCreateTestSuites).toHaveBeenCalledTimes(1);
    });

    expect(mockAddBulk).toHaveBeenCalledWith('ts-1', {
      selectAll: false,
      includeIds: ['tc-1', 'tc-2'],
      excludeIds: [],
    });
  });

  it('re-seeds test cases provided after mount when the drawer opens (always-mounted host)', async () => {
    // Production topology (DataQualityTab): the drawer mounts closed with no
    // selection; the user bulk-selects and THEN opens it with initialValues.
    let rerender: ReturnType<typeof renderDrawer>['rerender'];
    await act(async () => {
      ({ rerender } = renderDrawer({
        open: false,
        initialValues: { testCases: [] as never },
      }));
    });

    await act(async () => {
      rerender(
        <BundleSuiteFormDrawer
          {...defaultProps}
          open
          initialValues={{
            name: 'suite-from-late-selection',
            testCases: [{ id: 'tc-9', name: 'test-9' }] as never,
          }}
        />
      );
    });

    const formElement = document.querySelector('form');
    await act(async () => {
      fireEvent.submit(formElement as HTMLFormElement);
    });

    await waitFor(() => {
      expect(mockCreateTestSuites).toHaveBeenCalledTimes(1);
    });

    expect(mockAddBulk).toHaveBeenCalledWith('ts-1', {
      selectAll: false,
      includeIds: ['tc-9'],
      excludeIds: [],
    });
  });

  it('calls createTestSuites then addTestCasesToLogicalTestSuiteBulk on submit', async () => {
    await act(async () => {
      renderDrawer();
    });

    const formValues = {
      name: 'my-suite',
      testCaseSelection: {
        selectAll: false,
        includeIds: ['tc-1'],
        excludeIds: [],
      },
      enableScheduler: false,
    };

    await act(async () => {
      await capturedOnSubmit?.(formValues);
    });

    await waitFor(() => {
      expect(mockCreateTestSuites).toHaveBeenCalledTimes(1);
      expect(mockAddBulk).toHaveBeenCalledWith('ts-1', {
        selectAll: false,
        includeIds: ['tc-1'],
        excludeIds: [],
      });
    });
  });

  it('calls onSuccess and shows success toast after successful submit', async () => {
    const onSuccess = jest.fn();
    await act(async () => {
      renderDrawer({ onSuccess });
    });

    const formValues = {
      name: 'my-suite',
      testCaseSelection: {
        selectAll: false,
        includeIds: ['tc-1'],
        excludeIds: [],
      },
      enableScheduler: false,
    };

    await act(async () => {
      await capturedOnSubmit?.(formValues);
    });

    await waitFor(() => {
      expect(onSuccess).toHaveBeenCalledWith(mockTestSuite);
      expect(mockShowSuccessToast).toHaveBeenCalled();
    });
  });

  it('calls addIngestionPipeline and deployIngestionPipelineById when enableScheduler is true and Create permission exists', async () => {
    await act(async () => {
      renderDrawer();
    });

    const formValues = {
      name: 'my-suite',
      testCaseSelection: {
        selectAll: true,
        includeIds: [],
        excludeIds: [],
      },
      enableScheduler: true,
      cron: '0 0 * * *',
      enableDebugLog: false,
      raiseOnError: true,
    };

    await act(async () => {
      await capturedOnSubmit?.(formValues);
    });

    await waitFor(() => {
      expect(mockAddIngestionPipeline).toHaveBeenCalledTimes(1);
      expect(mockDeployPipeline).toHaveBeenCalledWith('pipe-1');
    });
  });

  it('does not call addIngestionPipeline when enableScheduler is false', async () => {
    await act(async () => {
      renderDrawer();
    });

    const formValues = {
      name: 'my-suite',
      testCaseSelection: {
        selectAll: true,
        includeIds: [],
        excludeIds: [],
      },
      enableScheduler: false,
    };

    await act(async () => {
      await capturedOnSubmit?.(formValues);
    });

    await waitFor(() => {
      expect(mockAddIngestionPipeline).not.toHaveBeenCalled();
      expect(mockDeployPipeline).not.toHaveBeenCalled();
    });
  });

  it('does not deploy pipeline when airflow is not available', async () => {
    const { useAirflowStatus } = jest.requireMock(
      '../../../context/AirflowStatusProvider/AirflowStatusProvider'
    );
    (useAirflowStatus as jest.Mock).mockReturnValue({
      isAirflowAvailable: false,
    });

    await act(async () => {
      renderDrawer();
    });

    const formValues = {
      name: 'my-suite',
      testCaseSelection: { selectAll: true, includeIds: [], excludeIds: [] },
      enableScheduler: true,
      cron: '0 0 * * *',
    };

    await act(async () => {
      await capturedOnSubmit?.(formValues);
    });

    await waitFor(() => {
      expect(mockAddIngestionPipeline).toHaveBeenCalledTimes(1);
      expect(mockDeployPipeline).not.toHaveBeenCalled();
    });
  });

  it('keeps drawer open and shows error message when createTestSuites rejects', async () => {
    mockCreateTestSuites.mockRejectedValue({
      response: { data: { message: 'Suite already exists' } },
    });
    const onClose = jest.fn();
    const onSuccess = jest.fn();

    await act(async () => {
      renderDrawer({ onClose, onSuccess });
    });

    const formValues = {
      name: 'my-suite',
      testCaseSelection: { selectAll: true, includeIds: [], excludeIds: [] },
      enableScheduler: false,
    };

    let threw = false;
    await act(async () => {
      try {
        await capturedOnSubmit?.(formValues);
      } catch {
        threw = true;
      }
    });

    await waitFor(() => {
      expect(threw).toBe(true);
      expect(onClose).not.toHaveBeenCalled();
      expect(onSuccess).not.toHaveBeenCalled();
      expect(screen.getByTestId('error-message')).toHaveTextContent(
        'Suite already exists'
      );
    });
  });

  describe('when adding the test cases fails after the suite was created', () => {
    const formValues = {
      name: 'my-suite',
      testCaseSelection: {
        selectAll: false,
        includeIds: ['tc-1'],
        excludeIds: [],
      },
      enableScheduler: false,
    };
    const submit = (values = formValues) =>
      act(async () => {
        await capturedOnSubmit?.(values).catch(() => undefined);
      });

    beforeEach(() => {
      mockAddBulk.mockRejectedValueOnce({
        response: { data: { message: 'Test case does not exist' } },
      });
    });

    it('deletes the created suite and shows why the test cases were not added', async () => {
      const onClose = jest.fn();
      const onSuccess = jest.fn();
      renderDrawer({ onClose, onSuccess });

      await submit();

      expect(mockDeleteEntity).toHaveBeenCalledTimes(1);
      expect(mockDeleteEntity).toHaveBeenCalledWith(
        'dataQuality/testSuites',
        'ts-1',
        true
      );
      expect(screen.getByTestId('error-message')).toHaveTextContent(
        /^Test case does not exist$/
      );
      expect(onClose).not.toHaveBeenCalled();
      expect(onSuccess).not.toHaveBeenCalled();
    });

    describe('and the created suite cannot be deleted either', () => {
      const nameTaken = {
        response: { status: 409, data: { message: 'Entity already exists' } },
      };

      beforeEach(() => {
        mockDeleteEntity.mockRejectedValue(new Error('Network Error'));
        mockCreateTestSuites
          .mockResolvedValueOnce(mockTestSuite)
          .mockRejectedValue(nameTaken);
      });

      it('says so, and the next submit adds the test cases to that suite', async () => {
        const onSuccess = jest.fn();
        renderDrawer({ onSuccess });

        await submit();

        expect(screen.getByTestId('error-message')).toHaveTextContent(
          'Test case does not exist message.test-suite-created-without-test-cases'
        );

        await submit();

        expect(mockAddBulk).toHaveBeenCalledTimes(2);
        expect(mockAddBulk).toHaveBeenLastCalledWith(
          'ts-1',
          formValues.testCaseSelection
        );
        expect(onSuccess).toHaveBeenCalledWith(mockTestSuite);
      });

      it('never deletes that suite on a later failure, since it may have been filled since', async () => {
        mockAddBulk.mockRejectedValueOnce(new Error('Network Error'));
        renderDrawer();

        await submit();
        await submit();

        expect(mockAddBulk).toHaveBeenCalledTimes(2);
        expect(mockDeleteEntity).toHaveBeenCalledTimes(1);
      });

      it('creates a new suite, and rolls that one back, when that suite turns out to be gone', async () => {
        mockCreateTestSuites
          .mockReset()
          .mockResolvedValueOnce(mockTestSuite)
          .mockResolvedValue({ ...mockTestSuite, id: 'ts-2' });
        mockAddBulk.mockRejectedValueOnce(new Error('Network Error'));
        mockDeleteEntity
          .mockReset()
          .mockRejectedValueOnce(new Error('Network Error'))
          .mockResolvedValue({});
        renderDrawer();

        await submit();
        await submit();

        expect(mockDeleteEntity).toHaveBeenLastCalledWith(
          'dataQuality/testSuites',
          'ts-2',
          true
        );
        expect(screen.getByTestId('error-message')).toHaveTextContent(
          /^server.create-entity-error$/
        );
      });

      it('reports any other create error instead of adding to that suite', async () => {
        mockCreateTestSuites
          .mockReset()
          .mockResolvedValueOnce(mockTestSuite)
          .mockRejectedValue({
            response: { status: 500, data: { message: 'Server error' } },
          });
        renderDrawer();

        await submit();
        await submit();

        expect(mockAddBulk).toHaveBeenCalledTimes(1);
        expect(screen.getByTestId('error-message')).toHaveTextContent(
          'Server error'
        );
      });

      it('reports a taken name for any other suite', async () => {
        renderDrawer();

        await submit();
        await submit({ ...formValues, name: 'other-suite' });

        expect(mockAddBulk).toHaveBeenCalledTimes(1);
        expect(screen.getByTestId('error-message')).toHaveTextContent(
          /^Entity already exists$/
        );
      });

      it('forgets that suite and its error when the drawer is opened again', async () => {
        const { rerender } = renderDrawer();

        await submit();

        rerender(<BundleSuiteFormDrawer {...defaultProps} open={false} />);
        rerender(<BundleSuiteFormDrawer {...defaultProps} open />);

        expect(screen.queryByTestId('error-message')).not.toBeInTheDocument();

        await submit();

        expect(mockAddBulk).toHaveBeenCalledTimes(1);
        expect(screen.getByTestId('error-message')).toHaveTextContent(
          /^Entity already exists$/
        );
      });
    });
  });

  it('shows a pipeline error toast but still calls onSuccess when pipeline creation fails', async () => {
    mockAddIngestionPipeline.mockRejectedValue(new Error('pipe error'));
    const onSuccess = jest.fn();

    await act(async () => {
      renderDrawer({ onSuccess });
    });

    const formValues = {
      name: 'my-suite',
      testCaseSelection: { selectAll: true, includeIds: [], excludeIds: [] },
      enableScheduler: true,
      cron: '0 0 * * *',
    };

    await act(async () => {
      await capturedOnSubmit?.(formValues);
    });

    await waitFor(() => {
      expect(ToastUtils.showErrorToast).toHaveBeenCalled();
      expect(onSuccess).toHaveBeenCalledWith(mockTestSuite);
    });
  });

  it('does not call addIngestionPipeline when ingestionPipeline.Create is false', async () => {
    const { usePermissionProvider } = jest.requireMock(
      '../../../context/PermissionProvider/PermissionProvider'
    );
    (usePermissionProvider as jest.Mock).mockReturnValue({
      permissions: { ingestionPipeline: { Create: false } },
    });

    await act(async () => {
      renderDrawer();
    });

    const formValues = {
      name: 'my-suite',
      testCaseSelection: { selectAll: true, includeIds: [], excludeIds: [] },
      enableScheduler: true,
    };

    await act(async () => {
      await capturedOnSubmit?.(formValues);
    });

    await waitFor(() => {
      expect(mockAddIngestionPipeline).not.toHaveBeenCalled();
    });
  });
});
