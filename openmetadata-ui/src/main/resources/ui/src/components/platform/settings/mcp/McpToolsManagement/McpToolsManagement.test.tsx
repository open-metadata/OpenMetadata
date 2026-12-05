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
  act,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { AxiosError } from 'axios';
import { MCPToolStatus } from '../../../../../generated/api/mcp/mcpToolStatus';
import { MCPToolPolicy } from '../../../../../generated/api/mcp/mcpToolPolicy';
import {
  getMcpToolPolicyState,
  McpToolPolicyState,
  updateMcpToolPolicy,
  Versioned,
} from '../../../../../rest/mcpConfigAPI';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../utils/ToastUtils';
import McpToolsManagement, {
  McpToolsManagementProps,
} from './McpToolsManagement';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

jest.mock('../../../../../rest/mcpConfigAPI', () => ({
  getMcpToolPolicyState: jest.fn(),
  updateMcpToolPolicy: jest.fn(),
}));

jest.mock('../../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock('../../../../common/Loader/Loader', () =>
  jest.fn().mockImplementation(() => <div data-testid="loader" />)
);

const mockGetMcpToolPolicyState = getMcpToolPolicyState as jest.Mock;
const mockUpdateMcpToolPolicy = updateMcpToolPolicy as jest.Mock;

const catalogTools: MCPToolStatus[] = [
  {
    description: 'Search OpenMetadata',
    destructive: false,
    enabled: true,
    name: 'search_metadata',
    readOnly: true,
    title: 'Search Metadata',
  },
  {
    description: 'Patch an entity',
    destructive: true,
    enabled: false,
    name: 'patch_entity',
    readOnly: false,
    title: 'Patch Entity',
  },
];

const TOOL_VERSION = '"v1"';
const SAVED_VERSION = '"v2"';

const versioned = <T,>(data: T, version = TOOL_VERSION): Versioned<T> => ({
  data,
  version,
});

const CATALOG_POLICY: MCPToolPolicy = {
  disabledTools: ['patch_entity'],
  readOnly: false,
};

const policyState = (
  statuses: MCPToolStatus[],
  version = TOOL_VERSION,
  policy: MCPToolPolicy = CATALOG_POLICY
): McpToolPolicyState => ({ policy, statuses, version });

const allToolsEnabled = catalogTools.map((tool) => ({
  ...tool,
  enabled: true,
}));

const allToolsDisabled = catalogTools.map((tool) => ({
  ...tool,
  enabled: false,
}));

const deferred = <T,>() => {
  let resolve!: (value: T) => void;
  let reject!: (reason: AxiosError) => void;
  const promise = new Promise<T>((complete, fail) => {
    resolve = complete;
    reject = fail;
  });

  return { promise, reject, resolve };
};

const renderComponent = async (props: McpToolsManagementProps = {}) => {
  await act(async () => {
    render(<McpToolsManagement {...props} />);
  });
};

const openConfirmModal = async () => {
  await act(async () => {
    fireEvent.click(screen.getByTestId('mcp-tools-save'));
  });
  await screen.findByTestId('mcp-tools-confirm-modal');
};

const confirmSave = async () => {
  await act(async () => {
    fireEvent.click(screen.getByTestId('mcp-tools-confirm-save'));
  });
};

describe('McpToolsManagement', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockGetMcpToolPolicyState.mockResolvedValue(policyState(catalogTools));
    mockUpdateMcpToolPolicy.mockImplementation((policy) =>
      Promise.resolve(versioned(policy, SAVED_VERSION))
    );
  });

  it('renders read-only, write, and destructive badges and disables controls while locked', async () => {
    await renderComponent({ disabled: true });

    expect(await screen.findByText('Search Metadata')).toBeInTheDocument();
    expect(screen.getByText('label.destructive')).toBeInTheDocument();

    [
      'mcp-tools-enable-all',
      'mcp-tools-read-only',
      'mcp-tools-disable-all',
      'mcp-tools-save',
    ].forEach((testId) => expect(screen.getByTestId(testId)).toBeDisabled());

    catalogTools.forEach((tool) =>
      expect(screen.getByRole('switch', { name: tool.title })).toBeDisabled()
    );
  });

  it('shows a loader until the initial tool statuses resolve', async () => {
    const request = deferred<McpToolPolicyState>();
    mockGetMcpToolPolicyState.mockReturnValueOnce(request.promise);
    await renderComponent();

    expect(screen.getByTestId('loader')).toBeInTheDocument();
    expect(screen.getByTestId('mcp-tools-enable-all')).toBeDisabled();

    await act(async () => request.resolve(policyState(catalogTools)));

    expect(screen.queryByTestId('loader')).toBeNull();
    expect(screen.getByTestId('mcp-tools-enable-all')).toBeEnabled();
  });

  it('shows an error alert and retry button when initial fetch fails, then recovers on retry', async () => {
    const error = { response: { status: 500 } } as AxiosError;
    mockGetMcpToolPolicyState
      .mockRejectedValueOnce(error)
      .mockResolvedValueOnce(policyState(catalogTools));

    await renderComponent();

    expect(showErrorToast).toHaveBeenCalledWith(error);
    expect(screen.getByRole('alert')).toHaveTextContent(
      'message.mcp-tools-load-error'
    );
    expect(screen.getByTestId('mcp-tools-enable-all')).toBeDisabled();

    await act(async () => {
      fireEvent.click(screen.getByTestId('mcp-tools-retry'));
    });

    expect(await screen.findByText('Search Metadata')).toBeInTheDocument();
    expect(screen.getByTestId('mcp-tools-enable-all')).toBeEnabled();
  });

  it('toggles locally without persisting, then writes once confirmed', async () => {
    await renderComponent();

    expect(await screen.findByText('Patch Entity')).toBeInTheDocument();
    expect(screen.getByTestId('mcp-tools-save')).toBeDisabled();

    fireEvent.click(screen.getByRole('switch', { name: 'Patch Entity' }));

    expect(mockUpdateMcpToolPolicy).not.toHaveBeenCalled();
    expect(screen.getByTestId('mcp-tools-save')).toBeEnabled();

    mockGetMcpToolPolicyState.mockResolvedValueOnce(
      policyState(allToolsEnabled)
    );
    await openConfirmModal();
    await confirmSave();

    await waitFor(() =>
      expect(mockUpdateMcpToolPolicy).toHaveBeenCalledWith(
        {
          disabledTools: [],
          readOnly: false,
        },
        TOOL_VERSION
      )
    );

    expect(showSuccessToast).toHaveBeenCalled();
  });

  it('keeps controls active and avoids a contradictory error toast if post-save status refresh fails', async () => {
    await renderComponent();

    fireEvent.click(screen.getByRole('switch', { name: 'Patch Entity' }));
    mockGetMcpToolPolicyState.mockRejectedValueOnce({
      response: { status: 500 },
    } as AxiosError);

    await openConfirmModal();
    await confirmSave();

    await waitFor(() => expect(showSuccessToast).toHaveBeenCalledTimes(1));

    expect(showErrorToast).not.toHaveBeenCalled();
    expect(screen.getByTestId('mcp-tools-enable-all')).toBeEnabled();
    expect(screen.getByTestId('mcp-tools-save')).toBeDisabled();
  });

  it.each([
    {
      buttonTestId: 'mcp-tools-enable-all',
      expectedPolicy: { disabledTools: [], readOnly: false },
      nextServerState: allToolsEnabled,
    },
    {
      buttonTestId: 'mcp-tools-read-only',
      expectedPolicy: { disabledTools: [], readOnly: true },
      initialState: allToolsEnabled,
      nextServerState: catalogTools,
    },
    {
      buttonTestId: 'mcp-tools-disable-all',
      expectedPolicy: {
        disabledTools: ['patch_entity', 'search_metadata'],
        readOnly: true,
      },
      nextServerState: allToolsDisabled,
    },
  ])(
    'prefills toggles for $buttonTestId locally and persists only on confirmation',
    async ({ buttonTestId, expectedPolicy, initialState, nextServerState }) => {
      if (initialState) {
        mockGetMcpToolPolicyState.mockResolvedValueOnce(
          policyState(initialState)
        );
      }
      await renderComponent();

      await act(async () => {
        fireEvent.click(screen.getByTestId(buttonTestId));
      });

      expect(mockUpdateMcpToolPolicy).not.toHaveBeenCalled();

      mockGetMcpToolPolicyState.mockResolvedValueOnce(
        policyState(nextServerState)
      );
      await openConfirmModal();
      await confirmSave();

      await waitFor(() =>
        expect(mockUpdateMcpToolPolicy).toHaveBeenCalledWith(
          expectedPolicy,
          TOOL_VERSION
        )
      );
    }
  );

  it('retains the local draft without calling the API when confirmation is canceled', async () => {
    await renderComponent();

    await act(async () => {
      fireEvent.click(screen.getByTestId('mcp-tools-disable-all'));
    });
    await openConfirmModal();

    const dialog = screen.getByTestId('mcp-tools-confirm-modal');

    expect(within(dialog).getByText('Search Metadata')).toBeInTheDocument();
    expect(within(dialog).queryByText('Patch Entity')).toBeNull();

    await act(async () => {
      fireEvent.click(screen.getByTestId('mcp-tools-confirm-cancel'));
    });

    expect(mockUpdateMcpToolPolicy).not.toHaveBeenCalled();
    expect(
      screen.getByRole('switch', { name: 'Search Metadata' })
    ).not.toBeChecked();
    expect(screen.getByTestId('mcp-tools-save')).toBeEnabled();
  });

  it('keeps the draft and reports an error toast if saving the policy fails', async () => {
    const error = { response: { status: 500 } } as AxiosError;
    mockUpdateMcpToolPolicy.mockRejectedValueOnce(error);
    await renderComponent();

    await act(async () => {
      fireEvent.click(screen.getByTestId('mcp-tools-disable-all'));
    });
    await openConfirmModal();
    await confirmSave();

    await waitFor(() => expect(showErrorToast).toHaveBeenCalledWith(error));

    expect(showSuccessToast).not.toHaveBeenCalled();
    expect(screen.getByTestId('mcp-tools-save')).toBeEnabled();
  });

  it('reloads the latest statuses on 412 while keeping the unsaved toggles on top', async () => {
    mockUpdateMcpToolPolicy.mockRejectedValueOnce({
      response: { status: 412 },
    } as AxiosError);
    await renderComponent();

    fireEvent.click(screen.getByRole('switch', { name: 'Patch Entity' }));
    const changedElsewhere = catalogTools.map((tool) =>
      tool.name === 'search_metadata' ? { ...tool, enabled: false } : tool
    );
    mockGetMcpToolPolicyState.mockResolvedValueOnce(
      policyState(changedElsewhere, '"v9"')
    );
    await openConfirmModal();
    await confirmSave();

    await waitFor(() =>
      expect(showErrorToast).toHaveBeenCalledWith(
        'message.mcp-settings-changed-by-another-user'
      )
    );

    expect(showSuccessToast).not.toHaveBeenCalled();
    expect(
      screen.getByRole('switch', { name: 'Search Metadata' })
    ).not.toBeChecked();
    expect(screen.getByRole('switch', { name: 'Patch Entity' })).toBeChecked();

    mockGetMcpToolPolicyState.mockResolvedValueOnce(
      policyState(changedElsewhere)
    );
    await openConfirmModal();
    await confirmSave();

    await waitFor(() =>
      expect(mockUpdateMcpToolPolicy).toHaveBeenLastCalledWith(
        { disabledTools: ['search_metadata'], readOnly: false },
        '"v9"'
      )
    );
  });

  it('keeps unsaved toggles when the offered tools change and statuses are refetched', async () => {
    const { rerender } = render(<McpToolsManagement offeredTools={[]} />);
    await screen.findByText('Patch Entity');

    fireEvent.click(screen.getByRole('switch', { name: 'Patch Entity' }));
    await act(async () => {
      rerender(
        <McpToolsManagement
          offeredTools={['search_metadata', 'patch_entity']}
        />
      );
    });

    expect(mockGetMcpToolPolicyState).toHaveBeenCalledTimes(2);
    expect(screen.getByRole('switch', { name: 'Patch Entity' })).toBeChecked();
    expect(screen.getByTestId('mcp-tools-save')).toBeEnabled();
  });

  it('shows the server-wide read-only mode change in the confirmation dialog', async () => {
    mockGetMcpToolPolicyState.mockResolvedValueOnce(
      policyState(allToolsEnabled)
    );
    await renderComponent();

    fireEvent.click(screen.getByRole('switch', { name: 'Patch Entity' }));
    await openConfirmModal();

    const row = screen.getByTestId('mcp-tools-confirm-read-only-mode');

    expect(within(row).getByText('label.read-only-mode')).toBeInTheDocument();
    expect(within(row).getByText('label.enabled')).toBeInTheDocument();
  });

  it('omits the read-only mode row when the save keeps the saved mode', async () => {
    mockGetMcpToolPolicyState.mockResolvedValueOnce(
      policyState(catalogTools, TOOL_VERSION, {
        disabledTools: ['patch_entity'],
        readOnly: true,
      })
    );
    await renderComponent();

    fireEvent.click(screen.getByRole('switch', { name: 'Search Metadata' }));
    await openConfirmModal();

    expect(screen.queryByTestId('mcp-tools-confirm-read-only-mode')).toBeNull();
  });

  it('keeps disabled tools the panel does not list when saving', async () => {
    mockGetMcpToolPolicyState.mockResolvedValueOnce(
      policyState(catalogTools, TOOL_VERSION, {
        disabledTools: ['patch_entity', 'sparql_query'],
        readOnly: false,
      })
    );
    await renderComponent();

    fireEvent.click(screen.getByRole('switch', { name: 'Patch Entity' }));
    await openConfirmModal();
    await confirmSave();

    await waitFor(() =>
      expect(mockUpdateMcpToolPolicy).toHaveBeenCalledWith(
        { disabledTools: ['sparql_query'], readOnly: false },
        TOOL_VERSION
      )
    );
  });

  it('retries a 412 with the policy saved meanwhile, not the one the panel first loaded', async () => {
    mockUpdateMcpToolPolicy.mockRejectedValueOnce({
      response: { status: 412 },
    } as AxiosError);
    await renderComponent();

    fireEvent.click(screen.getByRole('switch', { name: 'Patch Entity' }));
    mockGetMcpToolPolicyState.mockResolvedValueOnce(
      policyState(catalogTools, '"v9"', {
        disabledTools: ['sparql_query'],
        readOnly: true,
      })
    );
    await openConfirmModal();
    await confirmSave();

    await waitFor(() =>
      expect(showErrorToast).toHaveBeenCalledWith(
        'message.mcp-settings-changed-by-another-user'
      )
    );

    await openConfirmModal();

    expect(
      within(screen.getByTestId('mcp-tools-confirm-read-only-mode')).getByText(
        'label.disabled'
      )
    ).toBeInTheDocument();

    await confirmSave();

    await waitFor(() =>
      expect(mockUpdateMcpToolPolicy).toHaveBeenLastCalledWith(
        { disabledTools: ['sparql_query'], readOnly: false },
        '"v9"'
      )
    );
  });

  it('ignores an older load that resolves after a newer one', async () => {
    const olderLoad = deferred<McpToolPolicyState>();
    mockGetMcpToolPolicyState
      .mockReturnValueOnce(olderLoad.promise)
      .mockResolvedValueOnce(policyState(allToolsEnabled, '"v2"'));
    const { rerender } = render(<McpToolsManagement offeredTools={[]} />);
    await act(async () => {
      rerender(
        <McpToolsManagement
          offeredTools={['search_metadata', 'patch_entity']}
        />
      );
    });
    await act(async () => olderLoad.resolve(policyState(catalogTools, '"v1"')));

    expect(screen.getByRole('switch', { name: 'Patch Entity' })).toBeChecked();

    fireEvent.click(screen.getByRole('switch', { name: 'Search Metadata' }));
    await openConfirmModal();
    await confirmSave();

    await waitFor(() =>
      expect(mockUpdateMcpToolPolicy).toHaveBeenCalledWith(
        expect.objectContaining({ readOnly: false }),
        '"v2"'
      )
    );
  });

  it('shows the tool list after a save supersedes a fetch that was still loading', async () => {
    const supersededLoad = deferred<McpToolPolicyState>();
    const { rerender } = render(<McpToolsManagement offeredTools={[]} />);
    await screen.findByText('Patch Entity');

    fireEvent.click(screen.getByRole('switch', { name: 'Patch Entity' }));
    mockGetMcpToolPolicyState
      .mockReturnValueOnce(supersededLoad.promise)
      .mockResolvedValueOnce(policyState(allToolsEnabled, SAVED_VERSION));
    await act(async () => {
      rerender(
        <McpToolsManagement
          offeredTools={['search_metadata', 'patch_entity']}
        />
      );
    });

    expect(screen.getByTestId('loader')).toBeInTheDocument();

    await openConfirmModal();
    await confirmSave();
    await act(async () => supersededLoad.resolve(policyState(catalogTools)));

    expect(screen.queryByTestId('loader')).toBeNull();
    expect(screen.getByRole('switch', { name: 'Patch Entity' })).toBeChecked();
    expect(screen.getByTestId('mcp-tools-save')).toBeDisabled();
  });
});
