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
import '@testing-library/jest-dom';
import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { AxiosError } from 'axios';
// DataContractTabMode imported but used in component implementation
import { EntityType } from '../../../enums/entity.enum';
import {
  ContractExecutionStatus,
  DataContract,
} from '../../../generated/entity/data/dataContract';
import { EntityReference } from '../../../generated/entity/type';
import { getEntityDataContractQueryKey } from '../../../hooks/governance/dataContract/useEntityDataContract';
import {
  deleteContractById,
  getContractByEntityId,
  getContractById,
} from '../../../rest/contractAPI';
import {
  renderWithQueryClient,
  runQueryNotificationsSynchronously,
} from '../../../test/unit/test-utils';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import { ContractTab } from './ContractTab';

jest.mock('../../../context/PermissionProvider/PermissionProvider', () => ({
  usePermissionProvider: jest.fn(() => ({
    getEntityPermission: jest.fn().mockResolvedValue({}),
    getResourcePermission: jest.fn().mockResolvedValue({}),
  })),
}));

jest.mock('../../../rest/contractAPI', () => ({
  getContractByEntityId: jest.fn(),
  getContractById: jest.fn(),
  deleteContractById: jest.fn(),
}));

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock('../../Customization/GenericProvider/GenericContext', () => ({
  useGenericContext: jest.fn(() => ({
    data: {
      id: 'table-1',
      name: 'test-table',
    },
  })),
}));

jest.mock('../../../utils/useRequiredParams', () => ({
  useRequiredParams: jest.fn().mockImplementation(() => ({
    entityType: 'table',
  })),
}));

jest.mock('../../common/Loader/Loader', () => {
  return function MockLoader() {
    return <div data-testid="loader">Loading...</div>;
  };
});

jest.mock('../../common/DeleteModal/DeleteModal', () => ({
  __esModule: true,
  default: function MockDeleteModal({
    open,
    onCancel,
    onDelete,
    entityTitle,
  }: {
    open?: boolean;
    onCancel?: () => void;
    onDelete?: () => void;
    entityTitle?: string;
  }) {
    if (!open) {
      return null;
    }

    return (
      <div data-testid="delete-modal">
        <div data-testid="modal-header">{entityTitle}</div>
        <button data-testid="cancel-delete" onClick={onCancel}>
          Cancel
        </button>
        <button data-testid="confirm-delete" onClick={onDelete}>
          Delete
        </button>
      </div>
    );
  },
}));

jest.mock('../AddDataContract/AddDataContract', () => {
  return function MockAddDataContract({
    onCancel,
    onSave,
    contract,
  }: {
    onCancel?: () => void;
    onSave?: () => void;
    contract?: { name?: string };
  }) {
    return (
      <div data-testid="add-data-contract">
        <div>Contract: {contract?.name || 'New Contract'}</div>
        <button data-testid="cancel-contract" onClick={onCancel}>
          Cancel
        </button>
        <button data-testid="save-contract" onClick={onSave}>
          Save
        </button>
      </div>
    );
  };
});

jest.mock('../ContractDetailTab/ContractDetail', () => ({
  ContractDetail: ({
    contract,
    hasEditPermission,
    onEdit,
    onDelete,
  }: {
    contract: DataContract | null | undefined;
    hasEditPermission: boolean;
    onEdit: () => void;
    onDelete: () => void;
  }) => (
    <div data-testid="contract-detail">
      <div>Contract: {contract?.name || 'No Contract'}</div>
      <div data-testid="has-edit-permission">
        {hasEditPermission ? 'true' : 'false'}
      </div>
      <button data-testid="edit-contract" onClick={onEdit}>
        Edit
      </button>
      <button data-testid="delete-contract" onClick={onDelete}>
        Delete
      </button>
    </div>
  ),
}));

jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string, options?: Record<string, unknown>) => {
      const translations: Record<string, string> = {
        'server.entity-deleted-successfully': `${options?.entity} deleted successfully`,
        'label.contract': 'Contract',
      };

      return translations[key] || key;
    },
  }),
}));

const mockContract: DataContract = {
  id: 'contract-1',
  name: 'Test Contract',
  description: 'Test Description',
  owners: [] as EntityReference[],
  entity: { id: 'table-1', type: EntityType.TABLE } as EntityReference,
};

describe('ContractTab', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (getContractByEntityId as jest.Mock).mockResolvedValue(mockContract);
    (getContractById as jest.Mock).mockResolvedValue(mockContract);
    jest
      .requireMock('../../Customization/GenericProvider/GenericContext')
      .useGenericContext.mockReturnValue({
        data: { id: 'table-1', name: 'test-table' },
      });
    jest
      .requireMock('../../../context/PermissionProvider/PermissionProvider')
      .usePermissionProvider.mockReturnValue({
        getEntityPermission: jest.fn().mockResolvedValue({}),
        getResourcePermission: jest.fn().mockResolvedValue({}),
      });
  });

  describe('Basic Rendering', () => {
    it('should render loading state initially', async () => {
      (getContractByEntityId as jest.Mock).mockImplementation(
        () => new Promise((resolve) => setTimeout(resolve, 100))
      );

      renderWithQueryClient(<ContractTab />);

      expect(screen.getByTestId('loader')).toBeInTheDocument();
    });

    it('should render contract detail after loading', async () => {
      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      expect(screen.getByText('Contract: Test Contract')).toBeInTheDocument();
    });

    it('should render no contract state when contract not found', async () => {
      (getContractByEntityId as jest.Mock).mockRejectedValue(
        new AxiosError('Not found', '404', undefined, undefined, {
          status: 404,
        } as AxiosError['response'])
      );

      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      expect(screen.getByText('Contract: No Contract')).toBeInTheDocument();
    });
  });

  describe('Data Fetching', () => {
    it('should fetch contract on component mount', async () => {
      renderWithQueryClient(<ContractTab />);

      expect(getContractByEntityId).toHaveBeenCalledWith(
        'table-1',
        EntityType.TABLE,
        ['owners', 'reviewers']
      );

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });
    });

    it('shows access denied, not a reload, when the user may not read the contract', async () => {
      (getContractByEntityId as jest.Mock).mockRejectedValue(
        new AxiosError('Forbidden', '403', undefined, undefined, {
          status: 403,
        } as AxiosError['response'])
      );

      renderWithQueryClient(<ContractTab />);

      expect(
        await screen.findByTestId('permission-error-placeholder')
      ).toBeInTheDocument();
      expect(screen.queryByTestId('contract-detail')).not.toBeInTheDocument();
    });

    it('shows a load error, not the add-contract state, when the contract fails to load', async () => {
      (getContractByEntityId as jest.Mock).mockRejectedValue(
        new AxiosError('Server error', '500', undefined, undefined, {
          status: 500,
        } as AxiosError['response'])
      );

      renderWithQueryClient(<ContractTab />);

      expect(
        await screen.findByTestId('contract-load-error')
      ).toBeInTheDocument();
      expect(screen.queryByTestId('contract-detail')).not.toBeInTheDocument();
    });
  });

  describe('Tab Mode Management', () => {
    it('should edit the stored contract rather than the effective one shown', async () => {
      (getContractByEntityId as jest.Mock).mockResolvedValue({
        ...mockContract,
        name: 'Effective Contract',
      });
      (getContractById as jest.Mock).mockResolvedValue({
        ...mockContract,
        name: 'Stored Contract',
      });
      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('edit-contract'));
      });

      expect(getContractById).toHaveBeenCalledWith('contract-1', [
        'owners',
        'reviewers',
      ]);
      expect(screen.getByText('Contract: Stored Contract')).toBeInTheDocument();
    });

    it('should open an empty form for an inherited contract without loading it', async () => {
      (getContractByEntityId as jest.Mock).mockResolvedValue({
        ...mockContract,
        inherited: true,
      });
      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('edit-contract'));
      });

      expect(getContractById).not.toHaveBeenCalled();
      expect(screen.getByText('Contract: New Contract')).toBeInTheDocument();
    });

    it('should stay in view mode and show an error when the stored contract fails to load', async () => {
      const error = new Error('load failed') as AxiosError;
      (getContractById as jest.Mock).mockRejectedValue(error);
      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('edit-contract'));
      });

      expect(showErrorToast).toHaveBeenCalledWith(error);
      expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
    });

    it('should not open the edit form on another asset when the stored contract loads late', async () => {
      const mockUseGenericContext = jest.requireMock(
        '../../Customization/GenericProvider/GenericContext'
      ).useGenericContext;
      mockUseGenericContext.mockReturnValue({
        data: { id: 'table-1', name: 'test-table' },
      });
      let resolveStored: (contract: DataContract) => void = jest.fn();
      (getContractById as jest.Mock).mockReturnValue(
        new Promise<DataContract>((resolve) => {
          resolveStored = resolve;
        })
      );
      const { rerender } = renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('edit-contract'));
      });

      try {
        mockUseGenericContext.mockReturnValue({
          data: { id: 'table-2', name: 'different-table' },
        });
        rerender(<ContractTab />);

        await act(async () => {
          resolveStored(mockContract);
        });

        await waitFor(() => {
          expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
        });

        expect(
          screen.queryByTestId('add-data-contract')
        ).not.toBeInTheDocument();
      } finally {
        mockUseGenericContext.mockReturnValue({
          data: { id: 'table-1', name: 'test-table' },
        });
      }
    });

    it('should switch to add mode when edit is clicked', async () => {
      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      const editButton = screen.getByTestId('edit-contract');

      await act(async () => {
        fireEvent.click(editButton);
      });

      expect(screen.getByTestId('add-data-contract')).toBeInTheDocument();
    });

    it('should switch back to view mode when add contract is cancelled', async () => {
      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      const editButton = screen.getByTestId('edit-contract');

      await act(async () => {
        fireEvent.click(editButton);
      });

      expect(screen.getByTestId('add-data-contract')).toBeInTheDocument();

      const cancelButton = screen.getByTestId('cancel-contract');

      await act(async () => {
        fireEvent.click(cancelButton);
      });

      expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
    });

    it('should refetch contract and switch to view mode after save', async () => {
      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      const editButton = screen.getByTestId('edit-contract');

      await act(async () => {
        fireEvent.click(editButton);
      });

      const saveButton = screen.getByTestId('save-contract');

      await act(async () => {
        fireEvent.click(saveButton);
      });

      expect(getContractByEntityId).toHaveBeenCalledTimes(2); // Initial + refetch
      expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
    });
  });

  describe('Contract Deletion', () => {
    it('should show delete modal when delete is clicked', async () => {
      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      const deleteButton = screen.getByTestId('delete-contract');

      await act(async () => {
        fireEvent.click(deleteButton);
      });

      expect(screen.getByTestId('delete-modal')).toBeInTheDocument();
      expect(screen.getByTestId('modal-header')).toHaveTextContent(
        'Test Contract'
      );
    });

    it('should cancel delete operation', async () => {
      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      const deleteButton = screen.getByTestId('delete-contract');

      await act(async () => {
        fireEvent.click(deleteButton);
      });

      const cancelButton = screen.getByTestId('cancel-delete');

      await act(async () => {
        fireEvent.click(cancelButton);
      });

      expect(screen.queryByTestId('delete-modal')).not.toBeInTheDocument();
    });

    it('should delete contract successfully', async () => {
      (deleteContractById as jest.Mock).mockResolvedValue({});

      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      const deleteButton = screen.getByTestId('delete-contract');

      await act(async () => {
        fireEvent.click(deleteButton);
      });

      const confirmButton = screen.getByTestId('confirm-delete');

      await act(async () => {
        fireEvent.click(confirmButton);
      });

      expect(deleteContractById).toHaveBeenCalledWith('contract-1');
      expect(showSuccessToast).toHaveBeenCalledWith(
        'Contract deleted successfully'
      );
      expect(getContractByEntityId).toHaveBeenCalledTimes(2); // Initial + refetch
    });

    it('should handle delete errors', async () => {
      const mockError = new AxiosError('Delete failed');
      (deleteContractById as jest.Mock).mockRejectedValue(mockError);

      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      const deleteButton = screen.getByTestId('delete-contract');

      await act(async () => {
        fireEvent.click(deleteButton);
      });

      const confirmButton = screen.getByTestId('confirm-delete');

      await act(async () => {
        fireEvent.click(confirmButton);
      });

      expect(showErrorToast).toHaveBeenCalledWith(mockError);
    });

    it('should not show delete modal when contract has no ID', async () => {
      const contractWithoutId = { ...mockContract, id: undefined };
      (getContractByEntityId as jest.Mock).mockResolvedValue(contractWithoutId);

      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      const deleteButton = screen.getByTestId('delete-contract');

      await act(async () => {
        fireEvent.click(deleteButton);
      });

      expect(screen.queryByTestId('delete-modal')).not.toBeInTheDocument();
    });
  });

  describe('Context Dependency', () => {
    it('should use entity ID from context', async () => {
      renderWithQueryClient(<ContractTab />);

      expect(getContractByEntityId).toHaveBeenCalledWith(
        'table-1',
        EntityType.TABLE,
        ['owners', 'reviewers']
      );
    });

    it('should refetch contract when entity ID changes', async () => {
      const mockUseGenericContext = jest.requireMock(
        '../../Customization/GenericProvider/GenericContext'
      ).useGenericContext;

      const { rerender } = renderWithQueryClient(<ContractTab />);

      mockUseGenericContext.mockReturnValue({
        data: { id: 'table-2', name: 'different-table' },
      });

      rerender(<ContractTab />);

      expect(getContractByEntityId).toHaveBeenCalledWith(
        'table-2',
        EntityType.TABLE,
        ['owners', 'reviewers']
      );
    });
  });

  describe('Error Handling', () => {
    it('should handle missing entity context', () => {
      const mockUseGenericContext = jest.requireMock(
        '../../Customization/GenericProvider/GenericContext'
      ).useGenericContext;
      mockUseGenericContext.mockReturnValue({
        data: undefined,
      });

      expect(() => {
        renderWithQueryClient(<ContractTab />);
      }).not.toThrow();
    });
  });

  describe('Loading States', () => {
    it('should show loading during initial data fetch', () => {
      (getContractByEntityId as jest.Mock).mockImplementation(
        () => new Promise((resolve) => setTimeout(resolve, 100))
      );

      renderWithQueryClient(<ContractTab />);

      expect(screen.getByTestId('loader')).toBeInTheDocument();
    });

    it('should hide loading after data is fetched', async () => {
      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.queryByTestId('loader')).not.toBeInTheDocument();
      });

      expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
    });
  });

  describe('While a run is polled', () => {
    runQueryNotificationsSynchronously();

    const contractQueryKey = getEntityDataContractQueryKey(
      'table-1',
      EntityType.TABLE
    );

    it('keeps the contract the editor opened with when a poll brings a newer one', async () => {
      const { queryClient } = renderWithQueryClient(<ContractTab />);
      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      await act(async () => {
        fireEvent.click(screen.getByTestId('edit-contract'));
      });
      act(() => {
        queryClient.setQueryData(contractQueryKey, {
          ...mockContract,
          name: 'Contract after the run',
        });
      });

      expect(screen.getByTestId('add-data-contract')).toHaveTextContent(
        'Contract: Test Contract'
      );
    });

    it('does not fetch permissions again when a poll updates the same contract', async () => {
      const getEntityPermission = jest.fn().mockResolvedValue({});
      jest
        .requireMock('../../../context/PermissionProvider/PermissionProvider')
        .usePermissionProvider.mockReturnValue({
          getEntityPermission,
          getResourcePermission: jest.fn().mockResolvedValue({}),
        });
      const { queryClient } = renderWithQueryClient(<ContractTab />);
      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      await act(async () => {
        queryClient.setQueryData(contractQueryKey, {
          ...mockContract,
          latestResult: {
            resultId: 'result-2',
            status: ContractExecutionStatus.Success,
          },
        });
      });

      expect(getEntityPermission).toHaveBeenCalledTimes(1);
      expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
    });
  });

  describe('After a save creates the contract', () => {
    it("keeps the tab on screen while the new contract's permissions load", async () => {
      (getContractByEntityId as jest.Mock)
        .mockRejectedValueOnce(
          new AxiosError('Not found', '404', undefined, undefined, {
            status: 404,
          } as AxiosError['response'])
        )
        .mockResolvedValue(mockContract);
      const getEntityPermission = jest.fn(
        () => new Promise<Record<string, boolean>>(() => undefined)
      );
      jest
        .requireMock('../../../context/PermissionProvider/PermissionProvider')
        .usePermissionProvider.mockReturnValue({
          getEntityPermission,
          getResourcePermission: jest.fn().mockResolvedValue({ Create: true }),
        });
      renderWithQueryClient(<ContractTab />);
      await screen.findByText('Contract: No Contract');

      await act(async () => {
        fireEvent.click(screen.getByTestId('edit-contract'));
      });
      await act(async () => {
        fireEvent.click(screen.getByTestId('save-contract'));
      });

      await waitFor(() =>
        expect(getEntityPermission).toHaveBeenCalledWith(
          'dataContract',
          'contract-1'
        )
      );

      expect(screen.queryByTestId('loader')).not.toBeInTheDocument();
      expect(screen.getByText('Contract: Test Contract')).toBeInTheDocument();
    });
  });

  describe('When the contract changes', () => {
    it("does not keep the previous contract's edit permission while the new one loads", async () => {
      (getContractByEntityId as jest.Mock)
        .mockResolvedValueOnce(mockContract)
        .mockResolvedValue({ ...mockContract, id: 'contract-2' });
      const getEntityPermission = jest.fn((_resource: string, id: string) =>
        id === 'contract-1'
          ? Promise.resolve({ EditAll: true })
          : new Promise<Record<string, boolean>>(() => undefined)
      );
      jest
        .requireMock('../../../context/PermissionProvider/PermissionProvider')
        .usePermissionProvider.mockReturnValue({
          getEntityPermission,
          getResourcePermission: jest.fn().mockResolvedValue({}),
        });
      renderWithQueryClient(<ContractTab />);
      await waitFor(() =>
        expect(screen.getByTestId('has-edit-permission')).toHaveTextContent(
          'true'
        )
      );

      await act(async () => {
        fireEvent.click(screen.getByTestId('edit-contract'));
      });
      await act(async () => {
        fireEvent.click(screen.getByTestId('save-contract'));
      });
      await waitFor(() =>
        expect(getEntityPermission).toHaveBeenCalledWith(
          'dataContract',
          'contract-2'
        )
      );

      expect(screen.getByTestId('has-edit-permission')).toHaveTextContent(
        'false'
      );
    });
  });

  describe('Component Integration', () => {
    it('should pass contract data to ContractDetail component', async () => {
      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByText('Contract: Test Contract')).toBeInTheDocument();
      });
    });

    it('should pass contract data to AddDataContract component in edit mode', async () => {
      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      const editButton = screen.getByTestId('edit-contract');

      await act(async () => {
        fireEvent.click(editButton);
      });

      expect(screen.getByText('Contract: Test Contract')).toBeInTheDocument();
    });
  });

  describe('Permissions', () => {
    it('should pass hasEditPermission=false when no contract and dataContract resource lacks Create', async () => {
      (getContractByEntityId as jest.Mock).mockRejectedValue(
        new AxiosError('Not found', '404', undefined, undefined, {
          status: 404,
        } as AxiosError['response'])
      );
      jest
        .requireMock('../../../context/PermissionProvider/PermissionProvider')
        .usePermissionProvider.mockReturnValue({
          getEntityPermission: jest.fn().mockResolvedValue({}),
          getResourcePermission: jest.fn().mockResolvedValue({ Create: false }),
        });

      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      expect(screen.getByTestId('has-edit-permission')).toHaveTextContent(
        'false'
      );
    });

    it('should pass hasEditPermission=true when no contract and dataContract resource has Create', async () => {
      (getContractByEntityId as jest.Mock).mockRejectedValue(
        new AxiosError('Not found', '404', undefined, undefined, {
          status: 404,
        } as AxiosError['response'])
      );
      jest
        .requireMock('../../../context/PermissionProvider/PermissionProvider')
        .usePermissionProvider.mockReturnValue({
          getEntityPermission: jest.fn().mockResolvedValue({}),
          getResourcePermission: jest.fn().mockResolvedValue({ Create: true }),
        });

      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      expect(screen.getByTestId('has-edit-permission')).toHaveTextContent(
        'true'
      );
    });

    it('should pass hasEditPermission=true when contract exists and contract has EditAll', async () => {
      const mockGetEntityPermission = jest.fn().mockResolvedValue({
        EditAll: true,
      });
      jest
        .requireMock('../../../context/PermissionProvider/PermissionProvider')
        .usePermissionProvider.mockReturnValue({
          getEntityPermission: mockGetEntityPermission,
          getResourcePermission: jest.fn().mockResolvedValue({}),
        });

      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      expect(screen.getByTestId('has-edit-permission')).toHaveTextContent(
        'true'
      );
    });

    it('should pass hasEditPermission=false when contract exists but lacks EditAll', async () => {
      const mockGetEntityPermission = jest.fn().mockResolvedValue({
        EditAll: false,
      });
      jest
        .requireMock('../../../context/PermissionProvider/PermissionProvider')
        .usePermissionProvider.mockReturnValue({
          getEntityPermission: mockGetEntityPermission,
          getResourcePermission: jest.fn().mockResolvedValue({}),
        });

      renderWithQueryClient(<ContractTab />);

      await waitFor(() => {
        expect(screen.getByTestId('contract-detail')).toBeInTheDocument();
      });

      expect(screen.getByTestId('has-edit-permission')).toHaveTextContent(
        'false'
      );
    });
  });
});
