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

import { useCallback, useEffect, useRef, useState } from 'react';
import { SERVICE_INGESTION_PIPELINE_TYPES } from '../../../constants/Services.constant';
import { TabSpecificField } from '../../../enums/entity.enum';
import { ServiceCategory } from '../../../enums/service.enum';
import {
  IngestionPipeline,
  PipelineState,
} from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import {
  ProgressUpdateType,
  ServiceProgressEvent,
} from '../../../generated/entity/services/ingestionPipelines/serviceProgressEvent';
import { getIngestionPipelineByFqn } from '../../../rest/ingestionPipelineAPI';
import {
  AgentFields,
  applyProgressToAgent,
  isTerminalProgressUpdate,
  resetAgentProgress,
} from '../../../utils/AgentsProgressPureUtils';
import { Agent, AgentRecentRun } from '../AgentsPage.interface';
import {
  mapPipelineToAgent,
  RECENT_RUNS_LIMIT,
} from '../utils/agentsDataMapper';
import { useServiceProgressStream } from './useServiceProgressStream';

interface LastRunEvent {
  runId: string;
  timestamp: number;
  updateType: ProgressUpdateType;
  supersededRunIds: string[];
  pendingStatusRead: boolean;
}

const SUPERSEDED_RUN_LIMIT = 100;
const TERMINAL_PIPELINE_STATES = new Set([
  PipelineState.Success,
  PipelineState.PartialSuccess,
  PipelineState.Failed,
  PipelineState.Stopped,
]);

type LiveProgress = Pick<Agent, AgentFields> &
  Partial<Pick<Agent, 'currentRunId' | 'errors' | 'warnings' | 'lastRunAt'>> & {
    confirmedRun?: AgentRecentRun;
  };

const isTerminalAgentStatus = (status: Agent['status']): boolean =>
  ['success', 'partial', 'failed', 'stopped'].includes(status);

const isSupersededRun = (
  agent: Agent,
  lastEvent: LastRunEvent | undefined,
  runId: string
): boolean =>
  Boolean(
    agent.isDatabaseAutoClassification &&
      agent.currentRunId !== runId &&
      (lastEvent?.supersededRunIds.includes(runId) ||
        agent.recentRuns.some((run) => run.id === runId))
  );

const shouldIgnoreProgressEvent = (
  agent: Agent,
  lastEvent: LastRunEvent | undefined,
  event: ServiceProgressEvent
): boolean => {
  if (isSupersededRun(agent, lastEvent, event.runId)) {
    return true;
  }
  if (!lastEvent) {
    return false;
  }
  const sameRun = lastEvent.runId === event.runId;
  const isClassification = agent.isDatabaseAutoClassification;
  const isOlderEvent = event.event.timestamp <= lastEvent.timestamp;
  const isDiscovery = event.event.updateType === ProgressUpdateType.Discovery;
  if (!sameRun) {
    // Discovery identifies a new run even when its runner's clock is behind.
    return Boolean(isClassification && isOlderEvent && !isDiscovery);
  }
  const isCompletedRun = isTerminalProgressUpdate(lastEvent.updateType);
  const isProgressUpdate =
    !isTerminalProgressUpdate(event.event.updateType) && !isDiscovery;

  return (
    isOlderEvent ||
    Boolean(isClassification && isCompletedRun && isProgressUpdate)
  );
};

const updateSupersededRunIds = (
  agent: Agent,
  lastEvent: LastRunEvent | undefined,
  runId: string
): string[] => {
  const superseded = lastEvent?.supersededRunIds ?? [];
  const previous = [lastEvent?.runId, agent.currentRunId].filter(
    (id): id is string => id !== undefined && id !== runId
  );

  return agent.isDatabaseAutoClassification && previous.length
    ? Array.from(new Set([...superseded, ...previous])).slice(
        -SUPERSEDED_RUN_LIMIT
      )
    : superseded;
};

const applyAgentProgressEvent = (
  agent: Agent,
  lastEvent: LastRunEvent | undefined,
  event: ServiceProgressEvent
): Agent => {
  const isClassification = agent.isDatabaseAutoClassification;
  const previousRun = isClassification ? agent.currentRunId : lastEvent?.runId;
  const isNewRun = previousRun !== event.runId;
  const isRestart =
    isClassification && event.event.updateType === ProgressUpdateType.Discovery;
  const base = isNewRun || isRestart ? resetAgentProgress(agent) : agent;
  const next = applyProgressToAgent(base, event.event);
  if (
    isClassification &&
    event.event.updateType === ProgressUpdateType.PipelineComplete &&
    (isNewRun || !isTerminalAgentStatus(next.status))
  ) {
    next.status = 'none';
  }

  return next;
};

const selectLiveProgress = (agent: Agent): LiveProgress => {
  const { status, pct, assets, target, eta } = agent;
  const progress = { status, pct, assets, target, eta };
  if (!agent.isDatabaseAutoClassification) {
    return progress;
  }
  const { currentRunId, restored, errors, warnings, finishedAt } = agent;

  return { ...progress, currentRunId, restored, errors, warnings, finishedAt };
};

const overlayProgress = (
  base: Agent,
  { confirmedRun, ...progress }: LiveProgress
): Agent => {
  let { recentRuns } = base;
  if (confirmedRun) {
    recentRuns = recentRuns.map((run) =>
      run.id === confirmedRun.id ? confirmedRun : run
    );
    if (!recentRuns.includes(confirmedRun)) {
      recentRuns = [...recentRuns, confirmedRun].slice(-RECENT_RUNS_LIMIT);
    }
  }

  return { ...base, ...progress, recentRuns };
};

const getTerminalRun = (
  pipeline: IngestionPipeline,
  fqn: string,
  runId: string | undefined,
  serviceCategory: ServiceCategory
): LiveProgress | undefined => {
  if (!runId || (pipeline.fullyQualifiedName ?? pipeline.name) !== fqn) {
    return undefined;
  }
  const status = pipeline.pipelineStatuses?.find(
    (status) =>
      status.runId === runId &&
      status.pipelineState !== undefined &&
      TERMINAL_PIPELINE_STATES.has(status.pipelineState)
  );
  if (!status) {
    return undefined;
  }
  const terminal = mapPipelineToAgent(
    { ...pipeline, pipelineStatuses: [status] },
    serviceCategory
  );

  return {
    ...selectLiveProgress(terminal),
    lastRunAt: terminal.lastRunAt,
    confirmedRun: terminal.recentRuns[0],
  };
};

const mergePipelineProgress = (
  pipeline: IngestionPipeline,
  serviceCategory: ServiceCategory,
  liveOverrides: Map<string, LiveProgress>
): Agent => {
  const base = mapPipelineToAgent(pipeline, serviceCategory);
  const live = liveOverrides.get(base.fqn);
  if (!live) {
    return base;
  }
  if (live.status === 'running') {
    return overlayProgress(base, live);
  }
  if (
    base.currentRunId === live.currentRunId &&
    isTerminalAgentStatus(base.status)
  ) {
    liveOverrides.delete(base.fqn);

    return base;
  }
  const terminal = getTerminalRun(
    pipeline,
    base.fqn,
    live.currentRunId,
    serviceCategory
  );
  if (terminal) {
    liveOverrides.set(base.fqn, terminal);
  }

  return overlayProgress(base, terminal ?? live);
};

/**
 * Derives the Agent view-model from the ingestion pipelines and keeps running
 * agents live via one service-scoped SSE connection
 * (`/services/ingestionPipelines/progress/service/{serviceType}/{serviceFqn}/stream`).
 * The backend replays active-run snapshots on connect and pushes every
 * subsequent ProgressUpdate, so no polling is needed.
 *
 * Database Auto Classification reconciles terminal verdicts from pipeline status.
 * Other agents reconcile once all
 * running agents have finished.
 */
export const useMetadataAgents = (
  pipelines: IngestionPipeline[],
  serviceCategory: ServiceCategory,
  serviceFqn?: string
): { agents: Agent[]; discoveredCount: number } => {
  const [agents, setAgents] = useState<Agent[]>(() =>
    pipelines.map((pipeline) => mapPipelineToAgent(pipeline, serviceCategory))
  );
  const [discoveredCount, setDiscoveredCount] = useState(0);
  const agentsRef = useRef(agents);
  agentsRef.current = agents;

  const liveOverridesRef = useRef<Map<string, LiveProgress>>(new Map());
  const discoveredPipelinesRef = useRef<Map<string, IngestionPipeline>>(
    new Map()
  );
  const lastRunEventRef = useRef<Map<string, LastRunEvent>>(new Map());
  const completedThisSessionRef = useRef<Set<string>>(new Set());
  const isMountedRef = useRef(true);

  useEffect(() => {
    isMountedRef.current = true;

    return () => {
      isMountedRef.current = false;
    };
  }, []);

  useEffect(() => {
    // Stream-discovered pipelines live here only until a parent refetch
    // returns them; after that the prop is the source of truth.
    pipelines.forEach((pipeline) => {
      discoveredPipelinesRef.current.delete(
        pipeline.fullyQualifiedName ?? pipeline.name
      );
    });
    setDiscoveredCount(discoveredPipelinesRef.current.size);
    const merged = [
      ...pipelines,
      ...Array.from(discoveredPipelinesRef.current.values()),
    ];
    const nextAgents = merged.map((pipeline) =>
      mergePipelineProgress(pipeline, serviceCategory, liveOverridesRef.current)
    );
    agentsRef.current = nextAgents;
    setAgents(nextAgents);
  }, [pipelines, serviceCategory]);

  const refetchAgent = useCallback(
    async (fqn: string, terminalEvent?: LastRunEvent) => {
      let updated: Agent | undefined;
      let terminal: LiveProgress | undefined;
      try {
        const fresh = await getIngestionPipelineByFqn(fqn, {
          fields: TabSpecificField.PIPELINE_STATUSES,
        });
        if (terminalEvent) {
          terminal = getTerminalRun(
            fresh,
            fqn,
            terminalEvent.runId,
            serviceCategory
          );
        } else {
          updated = mapPipelineToAgent(fresh, serviceCategory);
        }
      } catch {
        // A terminal stream event can precede the persisted status or its availability.
        return;
      }
      if (!isMountedRef.current) {
        return;
      }
      if (terminalEvent) {
        const current = agentsRef.current.find((agent) => agent.fqn === fqn);
        if (
          !terminal ||
          current?.currentRunId !== terminalEvent.runId ||
          !liveOverridesRef.current.has(fqn) ||
          lastRunEventRef.current.get(fqn) !== terminalEvent
        ) {
          return;
        }
        liveOverridesRef.current.set(fqn, terminal);
        updated = overlayProgress(current, terminal);
      }
      if (updated) {
        const updatedAgent = updated;
        const nextAgents = agentsRef.current.map((agent) =>
          agent.fqn === fqn ? updatedAgent : agent
        );
        agentsRef.current = nextAgents;
        setAgents(nextAgents);
      }
    },
    [serviceCategory]
  );

  const syncCompletedAgents = useCallback(() => {
    if (
      !isMountedRef.current ||
      agentsRef.current.some(
        (agent) =>
          agent.status === 'running' ||
          lastRunEventRef.current.get(agent.fqn)?.pendingStatusRead
      )
    ) {
      return;
    }
    const completedFqns = Array.from(completedThisSessionRef.current);
    completedThisSessionRef.current.clear();
    completedFqns.forEach((fqn) => {
      void refetchAgent(fqn);
    });
  }, [refetchAgent]);

  const handleProgressEvent = useCallback(
    (event: ServiceProgressEvent) => {
      let currentAgent = agentsRef.current.find(
        (agent) => agent.fqn === event.pipelineFqn
      );
      if (!currentAgent) {
        // A DISCOVERY event carries the pipeline entity so a newly created
        // agent (e.g. autopilot) becomes visible straight from the stream.
        // Only surface the pipeline types this view fetches over
        // /ingestionPipelines; service-scoped app pipelines (e.g. Collate AI
        // automations) also ride this stream but belong to the Collate AI tab.
        if (
          !event.ingestionPipeline ||
          !SERVICE_INGESTION_PIPELINE_TYPES.includes(
            event.ingestionPipeline.pipelineType
          )
        ) {
          return;
        }
        discoveredPipelinesRef.current.set(
          event.pipelineFqn,
          event.ingestionPipeline
        );
        currentAgent = mapPipelineToAgent(
          event.ingestionPipeline,
          serviceCategory
        );
        agentsRef.current = [...agentsRef.current, currentAgent];
        setDiscoveredCount(discoveredPipelinesRef.current.size);
      }
      const lastEvent = lastRunEventRef.current.get(event.pipelineFqn);
      const isClassification = currentAgent.isDatabaseAutoClassification;
      if (shouldIgnoreProgressEvent(currentAgent, lastEvent, event)) {
        return;
      }
      const isTerminal = isTerminalProgressUpdate(event.event.updateType);
      const nextRunEvent: LastRunEvent = {
        runId: event.runId,
        timestamp: event.event.timestamp,
        updateType: event.event.updateType,
        supersededRunIds: updateSupersededRunIds(
          currentAgent,
          lastEvent,
          event.runId
        ),
        pendingStatusRead: Boolean(isClassification && isTerminal),
      };
      lastRunEventRef.current.set(event.pipelineFqn, nextRunEvent);

      const next = applyAgentProgressEvent(currentAgent, lastEvent, event);
      if (isTerminal && !isClassification) {
        liveOverridesRef.current.delete(next.fqn);
      } else {
        liveOverridesRef.current.set(next.fqn, selectLiveProgress(next));
      }
      const nextAgents = agentsRef.current.map((agent) =>
        agent.fqn === next.fqn ? next : agent
      );
      agentsRef.current = nextAgents;
      setAgents(nextAgents);

      if (nextRunEvent.pendingStatusRead) {
        void refetchAgent(event.pipelineFqn, nextRunEvent).then(() => {
          nextRunEvent.pendingStatusRead = false;
          syncCompletedAgents();
        });
      } else if (isTerminal) {
        completedThisSessionRef.current.add(event.pipelineFqn);
        syncCompletedAgents();
      }
    },
    [syncCompletedAgents, refetchAgent, serviceCategory]
  );

  useServiceProgressStream({
    serviceCategory,
    serviceFqn,
    onEvent: handleProgressEvent,
  });

  return { agents, discoveredCount };
};
