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

import { Code01 } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import {
  FC,
  ReactNode,
  useCallback,
  useEffect,
  useMemo,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { DISABLED } from '../../../constants/constants';
import { PIPELINE_SERVICE_PLATFORM } from '../../../constants/ServiceType.constant';
import { useAirflowStatus } from '../../../context/AirflowStatusProvider/AirflowStatusProvider';
import { ServiceCategory } from '../../../enums/service.enum';
import {
  IngestionPipeline,
  PipelineType,
} from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { UsePagingInterface } from '../../../hooks/paging/usePaging';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { ServicesType } from '../../../interface/service.interface';
import { deleteIngestionPipelineById } from '../../../rest/ingestionPipelineAPI';
import connectionsRouterClassBase from '../../../utils/ConnectionsRouterClassBase';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { downloadFile } from '../../../utils/Export/ExportUtils';
import {
  getConnectionFilterDriftFields,
  getPipelineFilterPatternPatch,
} from '../../../utils/IngestionConfigUtils';
import {
  getErrorPlaceHolder,
  getLogViewerStatusFromAgentStatus,
  getLogViewerStatusFromRunStatus,
} from '../../../utils/IngestionUtils';
import serviceUtilClassBase from '../../../utils/ServiceUtilClassBase';
import { showErrorToast } from '../../../utils/ToastUtils';
import DeleteModal from '../../common/DeleteModal/DeleteModal';
import LogViewerModal from '../../common/LogViewerModal/LogViewerModal.component';
import NextPrevious from '../../common/NextPrevious/NextPrevious';
import { PagingHandlerParams } from '../../common/NextPrevious/NextPrevious.interface';
import AddIngestionButton from '../../Settings/Services/Ingestion/AddIngestionButton.component';
import '../agents-preview.css';
import { Agent, AgentRun, RenderRunAction } from '../AgentsPage.interface';
import { useAgentActions } from '../hooks/useAgentActions';
import { useAgentLogs } from '../hooks/useAgentLogs';
import { useAgentPermissions } from '../hooks/useAgentPermissions';
import { isAgentActive } from '../utils/agents.utils';
import AgentGroup from './AgentGroup.component';
import RunHistoryDrawer from './RunHistoryDrawer.component';

const AGENTS_EMPTY_CARD_CLASS =
  'tw:bg-surface tw:border tw:border-secondary tw:rounded-xl';

interface MetadataAgentsViewProps {
  addAgentSlot?: ReactNode;
  agents: Agent[];
  ingestionPipelineList: IngestionPipeline[];
  /** First load of the pipeline fetch — before it lands, an empty list means "not known yet". */
  isLoading?: boolean;
  /** Which page of `agents` is on screen: the whole list is loaded, so pages are cut here. */
  pagingInfo: UsePagingInterface;
  serviceCategory: ServiceCategory;
  serviceDetails: ServicesType;
  serviceName: string;
  showAddAgent: boolean;
  /** True while the agents list is being refetched, so the refresh control can show it. */
  isRefreshing?: boolean;
  onRefresh: () => void;
  renderRunAction?: RenderRunAction;
}

// The log modal describes the run it shows: the picked older run, else the agent's latest.
const getLogsHeader = (agent: Agent | null, run?: AgentRun) =>
  run
    ? {
        lastRun: run.startedAt,
        status: getLogViewerStatusFromRunStatus(run.status),
      }
    : {
        lastRun: agent?.finishedAt,
        status: getLogViewerStatusFromAgentStatus(agent?.status),
      };

const MetadataAgentsView: FC<MetadataAgentsViewProps> = ({
  addAgentSlot: addAgentSlotProp,
  agents,
  ingestionPipelineList,
  isLoading,
  isRefreshing,
  pagingInfo,
  serviceCategory,
  serviceDetails,
  serviceName,
  showAddAgent,
  onRefresh,
  renderRunAction,
}) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { platform } = useAirflowStatus();
  const { theme } = useApplicationStore();
  const {
    runAgent,
    redeployAgent,
    killAgent,
    toggleAgent,
    applyConnectionFilters,
  } = useAgentActions(onRefresh);
  const agentFqns = useMemo(() => agents.map((agent) => agent.fqn), [agents]);
  const { agentPermissions } = useAgentPermissions(agentFqns);
  const [runsFor, setRunsFor] = useState<{
    agent: Agent;
    runId?: string;
  } | null>(null);
  const [logsFor, setLogsFor] = useState<Agent | null>(null);
  // Set when the user opened an older run's log; the modal then describes that run.
  const [logsRun, setLogsRun] = useState<AgentRun | undefined>();
  const logsRunId = logsRun?.runId;
  const [deleteTarget, setDeleteTarget] = useState<Agent | null>(null);
  const [isDeleting, setIsDeleting] = useState(false);

  // ADR:2026-12-09-the-service-agents-tab-reads-every-agent-100-per-request: the list is read
  // whole, so the summary card and badge count every agent and only the cards are paged. A
  // refresh or delete that shortens the list must not leave the view past its last page.
  const { currentPage, pageSize, handlePageChange, handlePageSizeChange } =
    pagingInfo;
  const connectionConfig = useMemo(() => {
    const config = serviceDetails?.connection?.config;

    return typeof config === 'object' && config !== null
      ? (config as Record<string, unknown>)
      : undefined;
  }, [serviceDetails]);
  // An agent copies the connection's filters only when it is created, so a
  // later connection edit leaves existing agents behind until they are applied.
  const driftFieldsById = useMemo(() => {
    const driftFields = new Map<string, string[]>();
    if (!connectionConfig) {
      return driftFields;
    }
    ingestionPipelineList.forEach((pipeline) => {
      const fields = getConnectionFilterDriftFields({
        pipeline,
        connectionConfig,
        serviceCategory,
      });
      if (pipeline.id && fields.length > 0) {
        driftFields.set(pipeline.id, fields);
      }
    });

    return driftFields;
  }, [connectionConfig, ingestionPipelineList, serviceCategory]);
  // Only Airflow runs a pipeline from what deploy put there. Other platforms
  // (Kubernetes runs a Job with the saved config inline) can run an undeployed
  // agent, so their deploy state must not hide Run or show the badge. Until the
  // status request names the platform it is 'unknown', and Airflow's rule holds,
  // so Run never shows on an agent that might not be able to run.
  const isPlatformKnown = Boolean(platform) && platform !== 'unknown';
  const runNeedsDeploy =
    !isPlatformKnown || platform === PIPELINE_SERVICE_PLATFORM;
  const withRunState = useCallback(
    (agent: Agent): Agent =>
      runNeedsDeploy || agent.deployed === undefined
        ? agent
        : { ...agent, deployed: undefined },
    [runNeedsDeploy]
  );
  const lastPage = Math.max(1, Math.ceil(agents.length / pageSize));
  const page = Math.min(currentPage, lastPage);
  const pageAgents = useMemo(
    () =>
      agents
        .slice((page - 1) * pageSize, page * pageSize)
        .map(withRunState)
        .map((agent) =>
          driftFieldsById.has(agent.id)
            ? { ...agent, filtersDifferFromConnection: true }
            : agent
        ),
    [agents, driftFieldsById, page, pageSize, withRunState]
  );
  // Write the clamped page back, so the URL does not keep a page past the end that the view would
  // jump back to once the list grows again. An empty list is skipped: before the first response it
  // would wipe a deep-linked page.
  useEffect(() => {
    if (agents.length > 0 && currentPage > lastPage) {
      handlePageChange(lastPage);
    }
  }, [agents.length, currentPage, lastPage, handlePageChange]);
  const handleAgentsPageChange = useCallback(
    ({ currentPage: nextPage }: PagingHandlerParams) =>
      handlePageChange(nextPage),
    [handlePageChange]
  );

  // The `agents` prop updates live (service progress stream), so read the
  // current status of the open agent from it rather than the click-time
  // snapshot — this is what tells polling when the run has finished.
  const liveLogsAgent = useMemo(
    () => agents.find((agent) => agent.id === logsFor?.id) ?? logsFor,
    [agents, logsFor]
  );
  // A pinned (older, finished) run is never live, whatever the agent is doing now.
  const isLogsAgentActive = !logsRunId && isAgentActive(liveLogsAgent?.status);

  // Same reason for the run history drawer — its "Run now" guard has to see the
  // status the agent has now, not the one it had when the drawer was opened.
  const liveRunsAgent = useMemo(() => {
    const agent =
      agents.find(({ id }) => id === runsFor?.agent.id) ?? runsFor?.agent;

    return agent && withRunState(agent);
  }, [agents, runsFor, withRunState]);

  const {
    rawText,
    isLoading: isLogsLoading,
    isLive: isLogsRunLive,
    streamHealth,
    streamTruncated,
    streamError,
  } = useAgentLogs(
    logsFor?.fqn ?? '',
    logsFor?.pipelineType ?? PipelineType.Metadata,
    Boolean(logsFor),
    isLogsAgentActive,
    liveLogsAgent?.currentRunId,
    logsRunId
  );

  const logsHeader = getLogsHeader(logsFor, logsRun);

  const onLogs = useCallback((agent: Agent) => {
    setLogsRun(undefined);
    setLogsFor(agent);
  }, []);
  const onRun = useCallback(
    (agent: Agent) => {
      void runAgent(agent);
    },
    [runAgent]
  );
  const onRunDetails = useCallback(
    (agent: Agent, runId?: string) => setRunsFor({ agent, runId }),
    []
  );

  const confirmDelete = useCallback(async () => {
    if (!deleteTarget) {
      return;
    }
    setIsDeleting(true);
    try {
      await deleteIngestionPipelineById(deleteTarget.id);
      onRefresh();
    } catch (err) {
      showErrorToast(err as AxiosError);
    } finally {
      setIsDeleting(false);
      setDeleteTarget(null);
    }
  }, [deleteTarget, onRefresh]);

  const applyAgentConnectionFilters = useCallback(
    (agent: Agent) => {
      const pipeline = ingestionPipelineList.find(({ id }) => id === agent.id);
      const driftFields = driftFieldsById.get(agent.id);
      if (!pipeline || !driftFields || !connectionConfig) {
        return;
      }

      return applyConnectionFilters(
        agent,
        getPipelineFilterPatternPatch({
          pipeline,
          connectionConfig,
          connectionFilterFields: driftFields,
          serviceCategory,
        })
      );
    },
    [
      applyConnectionFilters,
      connectionConfig,
      driftFieldsById,
      ingestionPipelineList,
      serviceCategory,
    ]
  );

  const onAction = useCallback(
    (action: string, agent: Agent): void | Promise<void> => {
      switch (action) {
        case 'run':
          return runAgent(agent);
        case 'deploy':
        case 'redeploy':
          return redeployAgent(agent);
        case 'apply-connection-filters':
          return applyAgentConnectionFilters(agent);
        case 'kill':
          return killAgent(agent);
        case 'pause':
        case 'resume':
          return toggleAgent(agent);
        case 'edit':
          navigate(
            connectionsRouterClassBase.getEditIngestionPath(
              serviceCategory,
              serviceName,
              agent.fqn,
              agent.pipelineType
            )
          );

          break;
        case 'delete':
          setDeleteTarget(agent);

          break;
        default:
          break;
      }
    },
    [
      runAgent,
      redeployAgent,
      applyAgentConnectionFilters,
      killAgent,
      toggleAgent,
      navigate,
      serviceCategory,
      serviceName,
    ]
  );

  const handleDownloadLogs = useCallback(() => {
    if (!logsFor) {
      return;
    }
    try {
      downloadFile(rawText, `${logsFor.name.replace(/\s+/g, '_')}_logs.txt`);
    } catch (err) {
      showErrorToast(err as AxiosError);
    }
  }, [logsFor, rawText]);

  // The pipeline fetch now runs regardless of the airflow status, so an empty list here really
  // does mean "none exist". The unreachable case is carried by `AirflowMessageBanner` instead.
  const emptyPlaceholder = useMemo(
    () =>
      getErrorPlaceHolder(
        agents.length,
        platform === DISABLED,
        theme,
        undefined,
        AGENTS_EMPTY_CARD_CLASS
      ),
    [agents.length, platform, theme]
  );

  const extraMenuItems = useMemo(
    () =>
      serviceUtilClassBase.getExtraIngestionMenuItems(
        serviceCategory,
        serviceName,
        navigate,
        serviceDetails
      ),
    [navigate, serviceCategory, serviceDetails, serviceName]
  );

  const addAgentSlot = useMemo(() => {
    if (addAgentSlotProp) {
      return addAgentSlotProp;
    }

    return showAddAgent ? (
      <AddIngestionButton
        extraMenuItems={extraMenuItems}
        ingestionList={ingestionPipelineList}
        serviceCategory={serviceCategory}
        serviceDetails={serviceDetails}
        serviceName={serviceName}
      />
    ) : undefined;
  }, [
    addAgentSlotProp,
    showAddAgent,
    extraMenuItems,
    ingestionPipelineList,
    serviceCategory,
    serviceDetails,
    serviceName,
  ]);

  return (
    <div data-testid="metadata-agents-view">
      <AgentGroup
        addAgentSlot={addAgentSlot}
        agentPermissions={agentPermissions}
        agents={pageAgents}
        canCreateAgent={showAddAgent}
        dataTestId="metadata-agent-group"
        descKey="message.metadata-agents-description"
        emptyPlaceholder={emptyPlaceholder}
        icon={<Code01 size={18} />}
        isLoading={isLoading}
        isRefreshing={isRefreshing}
        titleKey="label.metadata-agent-plural"
        onAction={onAction}
        onLogs={onLogs}
        onRefresh={onRefresh}
        onRun={onRun}
        onRunDetails={onRunDetails}
      />
      {agents.length > 0 && (
        <NextPrevious
          isNumberBased
          currentPage={page}
          isLoading={isRefreshing}
          pageSize={pageSize}
          paging={{ total: agents.length }}
          pagingHandler={handleAgentsPageChange}
          onShowSizeChange={handlePageSizeChange}
        />
      )}
      {runsFor && liveRunsAgent && (
        <RunHistoryDrawer
          open
          agent={liveRunsAgent}
          initialRunId={runsFor.runId}
          permissions={agentPermissions?.[liveRunsAgent.fqn]}
          renderRunAction={renderRunAction}
          onClose={() => setRunsFor(null)}
          onOpenLogs={(agent, run) => {
            setLogsRun(run);
            setLogsFor(agent);
          }}
          onRun={onRun}
        />
      )}
      {logsFor && (
        <LogViewerModal
          open
          lastRun={logsHeader.lastRun}
          loading={isLogsLoading}
          logs={rawText}
          mode={isLogsRunLive ? 'stream' : 'static'}
          runId={getEntityName(logsFor)}
          status={logsHeader.status}
          streamError={streamError}
          streamHealth={streamHealth}
          streamTruncated={streamTruncated}
          title={`${logsFor.name} · ${t('label.log-plural')}`}
          totalLines={rawText.split('\n').length}
          onClose={() => setLogsFor(null)}
          onDownload={handleDownloadLogs}
        />
      )}
      {deleteTarget && (
        <DeleteModal
          open
          entityTitle={t('label.agent')}
          isDeleting={isDeleting}
          message={t('message.delete-entity-permanently', {
            entityType: deleteTarget.name,
          })}
          onCancel={() => setDeleteTarget(null)}
          onDelete={() => confirmDelete()}
        />
      )}
    </div>
  );
};

export default MetadataAgentsView;
