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

import { act, fireEvent, render, screen } from '@testing-library/react';
import { ServiceCategory } from '../../../enums/service.enum';
import {
  IngestionPipeline,
  PipelineType,
} from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { UsePagingInterface } from '../../../hooks/paging/usePaging';
import { ServicesType } from '../../../interface/service.interface';
import {
  getErrorPlaceHolder,
  getLogViewerStatusFromRunStatus,
} from '../../../utils/IngestionUtils';
import LogViewerModal from '../../common/LogViewerModal/LogViewerModal.component';
import { Agent, AgentRun } from '../AgentsPage.interface';
import MetadataAgentsView from './MetadataAgentsView.component';

const mockRunAgent = jest.fn();
const mockRedeployAgent = jest.fn();
const mockKillAgent = jest.fn();
const mockToggleAgent = jest.fn();
const mockApplyConnectionFilters = jest.fn();
const mockNavigate = jest.fn();
const mockDeleteIngestionPipelineById = jest.fn();
const mockOnRefresh = jest.fn();
const mockHandlePageChange = jest.fn();
const mockHandlePageSizeChange = jest.fn();

const pagingAt = (currentPage = 1, pageSize = 15): UsePagingInterface => ({
  paging: { total: 0 },
  handlePagingChange: jest.fn(),
  currentPage,
  handlePageChange: mockHandlePageChange,
  pageSize,
  handlePageSizeChange: mockHandlePageSizeChange,
  showPagination: false,
  pagingCursor: {},
});

const baseAgent: Agent = {
  id: 'agent-1',
  fqn: 'service.agent-1',
  pipelineType: PipelineType.Metadata,
  name: 'Metadata Agent',
  type: 'Metadata',
  unit: 'assets',
  verb: 'ingested',
  status: 'success',
  pct: 100,
  eta: 0,
  assets: 10,
  target: 10,
  errors: 0,
  warnings: 0,
  recentRuns: [],
  enabled: true,
};

const mockAgentGroup = jest.fn();

jest.mock('./AgentGroup.component', () => ({
  __esModule: true,
  default: (props: {
    agents: Agent[];
    emptyPlaceholder?: React.ReactNode;
    isRefreshing?: boolean;
    onAction: (action: string, agent: Agent) => void;
    onRefresh?: () => void;
    onRunDetails: (agent: Agent) => void;
  }) => {
    const {
      agents,
      emptyPlaceholder,
      isRefreshing,
      onAction,
      onRefresh,
      onRunDetails,
    } = props;

    mockAgentGroup(props);

    return (
      <div>
        {agents.length === 0 && emptyPlaceholder}
        {onRefresh && (
          <button
            data-testid="group-refresh"
            disabled={isRefreshing}
            onClick={onRefresh}>
            refresh
          </button>
        )}
        {[
          'run',
          'deploy',
          'redeploy',
          'apply-connection-filters',
          'kill',
          'pause',
          'resume',
          'edit',
          'delete',
        ].map((action) => (
          <button
            data-testid={`dispatch-${action}`}
            key={action}
            onClick={() => onAction(action, baseAgent)}>
            {action}
          </button>
        ))}
        <button
          data-testid="dispatch-unknown"
          onClick={() => onAction('unknown', baseAgent)}>
          unknown
        </button>
        <button
          data-testid="dispatch-run-details"
          onClick={() => onRunDetails(agents[0])}>
          run details
        </button>
      </div>
    );
  },
}));

const mockRunHistoryDrawer = jest.fn();

jest.mock('./RunHistoryDrawer.component', () => ({
  __esModule: true,
  default: (props: { agent: Agent }) => {
    mockRunHistoryDrawer(props);

    return <p>RunHistoryDrawer</p>;
  },
}));

jest.mock('../../common/LogViewerModal/LogViewerModal.component', () =>
  jest.fn().mockImplementation(() => <p>LogViewerModal</p>)
);

jest.mock('../../common/DeleteModal/DeleteModal', () => ({
  __esModule: true,
  default: ({ onDelete }: { onDelete: () => void }) => (
    <button data-testid="confirm-delete" onClick={onDelete}>
      DeleteModal
    </button>
  ),
}));

jest.mock(
  '../../Settings/Services/Ingestion/AddIngestionButton.component',
  () => jest.fn().mockImplementation(() => <p>AddIngestionButton</p>)
);

jest.mock('../hooks/useAgentActions', () => ({
  useAgentActions: () => ({
    runAgent: mockRunAgent,
    redeployAgent: mockRedeployAgent,
    killAgent: mockKillAgent,
    toggleAgent: mockToggleAgent,
    applyConnectionFilters: mockApplyConnectionFilters,
  }),
}));

const mockUseAgentLogs = jest.fn();

jest.mock('../hooks/useAgentLogs', () => ({
  useAgentLogs: (...args: unknown[]) => mockUseAgentLogs(...args),
}));

jest.mock('../hooks/useAgentPermissions', () => ({
  useAgentPermissions: () => ({ agentPermissions: {} }),
}));

const mockAirflowStatus = jest.fn();

jest.mock(
  '../../../context/AirflowStatusProvider/AirflowStatusProvider',
  () => ({
    useAirflowStatus: () => mockAirflowStatus(),
  })
);

jest.mock('../../../hooks/useApplicationStore', () => ({
  useApplicationStore: () => ({ theme: {} }),
}));

jest.mock('react-router-dom', () => ({
  useNavigate: () => mockNavigate,
}));

jest.mock('../../../rest/ingestionPipelineAPI', () => ({
  deleteIngestionPipelineById: (id: string) =>
    mockDeleteIngestionPipelineById(id),
}));

jest.mock('../../../utils/ConnectionsRouterClassBase', () => ({
  __esModule: true,
  default: { getEditIngestionPath: () => '/edit-agent-path' },
}));

jest.mock('../../../utils/ServiceUtilClassBase', () => ({
  __esModule: true,
  default: { getExtraIngestionMenuItems: () => [] },
}));

jest.mock('../../../utils/IngestionUtils', () => ({
  getErrorPlaceHolder: jest.fn(),
  getLogViewerStatusFromAgentStatus: jest.fn(),
  getLogViewerStatusFromRunStatus: jest.fn(),
}));

const makeAgents = (count: number): Agent[] =>
  Array.from({ length: count }, (_, i) => ({
    ...baseAgent,
    id: `agent-${i}`,
    fqn: `service.agent-${i}`,
  }));

const viewWithAgents = (
  agents: Agent[],
  isLoading?: boolean,
  pagingInfo: UsePagingInterface = pagingAt()
) => (
  <MetadataAgentsView
    showAddAgent
    agents={agents}
    ingestionPipelineList={[]}
    isLoading={isLoading}
    pagingInfo={pagingInfo}
    serviceCategory={ServiceCategory.DATABASE_SERVICES}
    serviceDetails={{ name: 'service' } as ServicesType}
    serviceName="service"
    onRefresh={mockOnRefresh}
  />
);

const viewRefreshing = (
  <MetadataAgentsView
    isRefreshing
    showAddAgent
    agents={[baseAgent]}
    ingestionPipelineList={[]}
    pagingInfo={pagingAt()}
    serviceCategory={ServiceCategory.DATABASE_SERVICES}
    serviceDetails={{ name: 'service' } as ServicesType}
    serviceName="service"
    onRefresh={mockOnRefresh}
  />
);

const renderView = (agents: Agent[] = [baseAgent]) =>
  render(viewWithAgents(agents));

describe('MetadataAgentsView', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockUseAgentLogs.mockReturnValue({ rawText: '', isLoading: false });
    mockDeleteIngestionPipelineById.mockResolvedValue({});
    mockAirflowStatus.mockReturnValue({
      isAirflowAvailable: true,
      isFetchingStatus: false,
      platform: 'Airflow',
    });
  });

  describe('paging', () => {
    const groupAgentIds = () =>
      (mockAgentGroup.mock.calls.at(-1)?.[0].agents as Agent[]).map(
        (agent) => agent.id
      );

    it('should hand the group only the agents of the current page', () => {
      render(viewWithAgents(makeAgents(20), false, pagingAt(2)));

      expect(groupAgentIds()).toEqual([
        'agent-15',
        'agent-16',
        'agent-17',
        'agent-18',
        'agent-19',
      ]);
      expect(screen.getByTestId('page-indicator')).toHaveTextContent(
        'label.page 2 label.of 2'
      );
    });

    it('should stay on the last page when the list shrinks below the current page', () => {
      render(viewWithAgents(makeAgents(3), false, pagingAt(3)));

      expect(groupAgentIds()).toEqual(['agent-0', 'agent-1', 'agent-2']);
      expect(screen.getByTestId('page-indicator')).toHaveTextContent(
        'label.page 1 label.of 1'
      );
      // Written back, so the URL cannot jump the view to page 3 once the list grows again.
      expect(mockHandlePageChange).toHaveBeenCalledWith(1);
    });

    it('should keep a deep-linked page while the list has not loaded', () => {
      render(viewWithAgents([], false, pagingAt(3)));

      expect(mockHandlePageChange).not.toHaveBeenCalled();
    });

    it('should leave the page alone when it is within the list', () => {
      render(viewWithAgents(makeAgents(20), false, pagingAt(2)));

      expect(mockHandlePageChange).not.toHaveBeenCalled();
    });

    it('should ask for the next page from the pager', () => {
      render(viewWithAgents(makeAgents(20), false, pagingAt(1)));

      fireEvent.click(screen.getByTestId('next'));

      expect(mockHandlePageChange).toHaveBeenCalledWith(2);
    });

    it('should show no pager when there is no agent', () => {
      render(viewWithAgents([], false, pagingAt(1)));

      expect(screen.queryByTestId('pagination')).not.toBeInTheDocument();
    });
  });

  it('should request the empty placeholder with the agents card styling', () => {
    renderView();

    const lastCall = (getErrorPlaceHolder as jest.Mock).mock.calls.at(-1);

    expect(lastCall?.[4]).toBe(
      'tw:bg-surface tw:border tw:border-secondary tw:rounded-xl'
    );
  });

  it.each([
    ['unreachable', { isAirflowAvailable: false, isFetchingStatus: false }],
    [
      'still being fetched',
      { isAirflowAvailable: false, isFetchingStatus: true },
    ],
  ])(
    'should use the ordinary empty state when the pipeline service is %s',
    (_label, status) => {
      mockAirflowStatus.mockReturnValue({ ...status, platform: 'Airflow' });

      renderView([]);

      // The list is fetched independently of that status now, so an empty list really is empty.
      // `AirflowMessageBanner` carries the unreachable case.
      expect(getErrorPlaceHolder).toHaveBeenCalled();
    }
  );

  it('should still hand the agents to the group when the pipeline service is unreachable', () => {
    mockAirflowStatus.mockReturnValue({
      isAirflowAvailable: false,
      isFetchingStatus: false,
      platform: 'Airflow',
    });

    renderView();

    expect(mockAgentGroup).toHaveBeenLastCalledWith(
      expect.objectContaining({ agents: [baseAgent] })
    );
  });

  it('should toggle the agent when the pause action is dispatched', () => {
    renderView();

    fireEvent.click(screen.getByTestId('dispatch-pause'));

    expect(mockToggleAgent).toHaveBeenCalledWith(baseAgent);
  });

  it('should toggle the agent when the resume action is dispatched', () => {
    renderView();

    fireEvent.click(screen.getByTestId('dispatch-resume'));

    expect(mockToggleAgent).toHaveBeenCalledWith(baseAgent);
  });

  it('should run the agent when the run action is dispatched', () => {
    renderView();

    fireEvent.click(screen.getByTestId('dispatch-run'));

    expect(mockRunAgent).toHaveBeenCalledWith(baseAgent);
    expect(mockToggleAgent).not.toHaveBeenCalled();
  });

  it('should redeploy the agent when the redeploy action is dispatched', () => {
    renderView();

    fireEvent.click(screen.getByTestId('dispatch-redeploy'));

    expect(mockRedeployAgent).toHaveBeenCalledWith(baseAgent);
  });

  it('should kill the agent when the kill action is dispatched', () => {
    renderView();

    fireEvent.click(screen.getByTestId('dispatch-kill'));

    expect(mockKillAgent).toHaveBeenCalledWith(baseAgent);
  });

  it('should navigate to the edit path when the edit action is dispatched', () => {
    renderView();

    fireEvent.click(screen.getByTestId('dispatch-edit'));

    expect(mockNavigate).toHaveBeenCalledWith('/edit-agent-path');
  });

  it('should open the delete modal and delete the pipeline on confirmation', async () => {
    renderView();

    expect(screen.queryByTestId('confirm-delete')).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('dispatch-delete'));

    expect(mockDeleteIngestionPipelineById).not.toHaveBeenCalled();

    await act(async () => {
      fireEvent.click(screen.getByTestId('confirm-delete'));
    });

    expect(mockDeleteIngestionPipelineById).toHaveBeenCalledWith(baseAgent.id);
    expect(mockOnRefresh).toHaveBeenCalled();
    expect(screen.queryByTestId('confirm-delete')).not.toBeInTheDocument();
  });

  it('should hand the run history drawer the live agent when its status changes while open', () => {
    const { rerender } = renderView();

    fireEvent.click(screen.getByTestId('dispatch-run-details'));

    expect(mockRunHistoryDrawer).toHaveBeenLastCalledWith(
      expect.objectContaining({
        agent: expect.objectContaining({ status: 'success' }),
      })
    );

    rerender(viewWithAgents([{ ...baseAgent, status: 'queued' }]));

    expect(mockRunHistoryDrawer).toHaveBeenLastCalledWith(
      expect.objectContaining({
        agent: expect.objectContaining({ status: 'queued' }),
      })
    );
  });

  describe('logs of a selected older run', () => {
    const olderRun: AgentRun = {
      id: 'run-old',
      runId: 'run-old',
      status: 'failed',
      startedAt: 'Nov 1 · 10:00',
      durationMs: 60_000,
      totals: { records: 0, filtered: 0, updated: 0, warnings: 0, errors: 1 },
      steps: [],
    };

    const openOlderRunLogs = (agent: Agent) => {
      renderView([agent]);
      fireEvent.click(screen.getByTestId('dispatch-run-details'));
      act(() => {
        mockRunHistoryDrawer.mock.calls.at(-1)[0].onOpenLogs(agent, olderRun);
      });
    };

    it('should describe the selected run in the modal, not the latest one', () => {
      (getLogViewerStatusFromRunStatus as jest.Mock).mockReturnValue({
        label: 'Failed',
        tone: 'error',
      });

      openOlderRunLogs({ ...baseAgent, finishedAt: '2 minutes ago' });

      expect(getLogViewerStatusFromRunStatus).toHaveBeenCalledWith('failed');
      expect(LogViewerModal).toHaveBeenLastCalledWith(
        expect.objectContaining({
          lastRun: 'Nov 1 · 10:00',
          status: { label: 'Failed', tone: 'error' },
        }),
        expect.anything()
      );
    });

    it('should never treat a pinned run as live, even while the agent is running', () => {
      openOlderRunLogs({
        ...baseAgent,
        status: 'running',
        currentRunId: 'run-now',
      });

      expect(mockUseAgentLogs).toHaveBeenLastCalledWith(
        'service.agent-1',
        PipelineType.Metadata,
        true,
        false,
        'run-now',
        'run-old'
      );
    });
  });

  it('should forward the loading flag to the agent group', () => {
    render(viewWithAgents([], true));

    expect(mockAgentGroup).toHaveBeenLastCalledWith(
      expect.objectContaining({ isLoading: true })
    );
  });

  it('should not report loading once the agents have arrived', () => {
    renderView();

    expect(mockAgentGroup).toHaveBeenLastCalledWith(
      expect.objectContaining({ isLoading: undefined })
    );
  });

  it('should ignore an unknown action', () => {
    renderView();

    fireEvent.click(screen.getByTestId('dispatch-unknown'));

    expect(mockRunAgent).not.toHaveBeenCalled();
    expect(mockToggleAgent).not.toHaveBeenCalled();
    expect(mockNavigate).not.toHaveBeenCalled();
    expect(screen.queryByTestId('confirm-delete')).not.toBeInTheDocument();
  });

  it('should hand the refresh handler to the group', () => {
    renderView();

    fireEvent.click(screen.getByTestId('group-refresh'));

    expect(mockOnRefresh).toHaveBeenCalledTimes(1);
  });

  it('should forward the in-flight state to the group', () => {
    render(viewRefreshing);

    expect(screen.getByTestId('group-refresh')).toBeDisabled();
  });

  describe('connection filter drift', () => {
    const pipeline = {
      id: baseAgent.id,
      name: 'agent-1',
      pipelineType: PipelineType.Metadata,
      sourceConfig: {
        config: {
          type: 'DatabaseMetadata',
          tableFilterPattern: { includes: [], excludes: ['old'] },
        },
      },
    } as unknown as IngestionPipeline;
    const connectionPattern = { includes: [], excludes: ['new'] };

    const renderWithConnection = (connectionConfig: Record<string, unknown>) =>
      render(
        <MetadataAgentsView
          showAddAgent
          agents={[baseAgent]}
          ingestionPipelineList={[pipeline]}
          pagingInfo={pagingAt()}
          serviceCategory={ServiceCategory.DATABASE_SERVICES}
          serviceDetails={
            {
              name: 'service',
              connection: { config: connectionConfig },
            } as unknown as ServicesType
          }
          serviceName="service"
          onRefresh={mockOnRefresh}
        />
      );

    const groupAgent = () =>
      (mockAgentGroup.mock.calls.at(-1)?.[0].agents as Agent[])[0];

    it('should flag an agent whose filters differ from the connection', () => {
      renderWithConnection({ tableFilterPattern: connectionPattern });

      expect(groupAgent().filtersDifferFromConnection).toBe(true);
    });

    it('should not flag an agent whose filters match the connection', () => {
      renderWithConnection({
        tableFilterPattern: { includes: [], excludes: ['old'] },
      });

      expect(groupAgent().filtersDifferFromConnection).toBeUndefined();
    });

    it('should copy only the differing filters onto the agent', () => {
      renderWithConnection({
        hostPort: 'localhost:5432',
        tableFilterPattern: connectionPattern,
      });

      fireEvent.click(screen.getByTestId('dispatch-apply-connection-filters'));

      expect(mockApplyConnectionFilters).toHaveBeenCalledWith(baseAgent, [
        {
          op: 'add',
          path: '/sourceConfig/config/tableFilterPattern',
          value: connectionPattern,
        },
      ]);
    });

    it('should do nothing when asked to apply filters that already match', () => {
      renderWithConnection({
        tableFilterPattern: { includes: [], excludes: ['old'] },
      });

      fireEvent.click(screen.getByTestId('dispatch-apply-connection-filters'));

      expect(mockApplyConnectionFilters).not.toHaveBeenCalled();
    });
  });

  it('should deploy an agent through the deploy action', () => {
    renderView();

    fireEvent.click(screen.getByTestId('dispatch-deploy'));

    expect(mockRedeployAgent).toHaveBeenCalledWith(baseAgent);
  });

  describe('deploy state', () => {
    const undeployed: Agent = { ...baseAgent, deployed: false };
    const groupAgent = () =>
      (mockAgentGroup.mock.calls.at(-1)?.[0].agents as Agent[])[0];

    it('should keep an undeployed agent undeployed on Airflow', () => {
      render(viewWithAgents([undeployed]));

      expect(groupAgent().deployed).toBe(false);
    });

    it.each([['unknown'], [undefined]])(
      'should keep the deploy state while the platform is %s',
      (platform) => {
        mockAirflowStatus.mockReturnValue({
          isAirflowAvailable: false,
          isFetchingStatus: true,
          platform,
        });
        render(viewWithAgents([undeployed]));

        expect(groupAgent().deployed).toBe(false);
      }
    );

    it('should drop the deploy state on a platform that runs without a deploy', () => {
      mockAirflowStatus.mockReturnValue({
        isAirflowAvailable: true,
        isFetchingStatus: false,
        platform: 'Kubernetes',
      });
      render(viewWithAgents([undeployed]));

      expect(groupAgent().deployed).toBeUndefined();
    });
  });
});
