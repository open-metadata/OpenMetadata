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

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { SERVICE_INGESTION_PIPELINE_TYPES } from '../../../constants/Services.constant';
import { TabSpecificField } from '../../../enums/entity.enum';
import { ServiceCategory } from '../../../enums/service.enum';
import {
  IngestionPipeline,
  PipelineState,
  PipelineStatus,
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
  blocksCompletedRefresh: boolean;
  sameRunDiscoveryAt?: number;
  live?: LiveProgress;
}

const RUN_HISTORY_LIMIT = 100;
const COMPLETION_STATUS_RETRY_DELAYS_MS = [500, 1500];
const TERMINAL_PIPELINE_STATES = new Set([
  PipelineState.Success,
  PipelineState.PartialSuccess,
  PipelineState.Failed,
  PipelineState.Stopped,
]);

type LiveProgress = Pick<Agent, AgentFields> &
  Partial<Pick<Agent, 'currentRunId' | 'errors' | 'warnings' | 'lastRunAt'>> & {
    confirmation?: {
      run: AgentRecentRun;
      observedRunIds: string[];
    };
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
        -RUN_HISTORY_LIMIT
      )
    : superseded;
};

const getSameRunDiscoveryAt = (
  agent: Agent,
  lastEvent: LastRunEvent | undefined,
  event: ServiceProgressEvent
): number | undefined => {
  const previous = lastEvent?.runId === event.runId ? lastEvent : undefined;
  const previouslyTerminal =
    isTerminalAgentStatus(agent.status) ||
    (previous && isTerminalProgressUpdate(previous.updateType));
  const isReplacement =
    previouslyTerminal || previous?.sameRunDiscoveryAt !== undefined;
  if (
    agent.isDatabaseAutoClassification &&
    agent.currentRunId === event.runId &&
    event.event.updateType === ProgressUpdateType.Discovery &&
    isReplacement
  ) {
    return event.event.timestamp;
  }

  return previous?.sameRunDiscoveryAt;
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

const trackRunEvent = (
  agent: Agent,
  previous: LastRunEvent | undefined,
  event: ServiceProgressEvent,
  next: Agent,
  isTerminal: boolean
): LastRunEvent => {
  const { runId } = event;
  const { updateType, timestamp } = event.event;
  const { isDatabaseAutoClassification } = agent;
  const wasRunning =
    agent.status === 'running' || previous?.blocksCompletedRefresh;

  return {
    runId,
    timestamp,
    updateType,
    supersededRunIds: updateSupersededRunIds(agent, previous, runId),
    blocksCompletedRefresh: Boolean(
      isDatabaseAutoClassification &&
        updateType === ProgressUpdateType.PipelineComplete &&
        wasRunning
    ),
    sameRunDiscoveryAt: getSameRunDiscoveryAt(agent, previous, event),
    live:
      isTerminal && !isDatabaseAutoClassification
        ? undefined
        : selectLiveProgress(next),
  };
};

const overlayProgress = (
  base: Agent,
  { confirmation, ...progress }: LiveProgress
): Agent => {
  let { recentRuns } = base;
  if (confirmation) {
    const confirmedRun = confirmation.run;
    recentRuns = recentRuns.map((run) =>
      run.id === confirmedRun.id ? confirmedRun : run
    );
    if (!recentRuns.includes(confirmedRun)) {
      recentRuns = [...recentRuns, confirmedRun].slice(-RECENT_RUNS_LIMIT);
    }
  }

  return { ...base, ...progress, recentRuns };
};

const getTerminalStatus = (
  pipeline: IngestionPipeline,
  fqn: string,
  runId: string | undefined,
  sameRunDiscoveryAt?: number
): PipelineStatus | undefined => {
  if (!runId || (pipeline.fullyQualifiedName ?? pipeline.name) !== fqn) {
    return undefined;
  }

  // The persisted row keeps its original start timestamp when the run ID is reused.
  return pipeline.pipelineStatuses?.find((status) => {
    const isCurrentAttempt =
      sameRunDiscoveryAt === undefined ||
      (status.endDate ?? -Infinity) >= sameRunDiscoveryAt;

    return (
      status.runId === runId &&
      status.pipelineState !== undefined &&
      TERMINAL_PIPELINE_STATES.has(status.pipelineState) &&
      isCurrentAttempt
    );
  });
};

const applyTerminalStatus = (
  base: Agent,
  pipeline: IngestionPipeline,
  status: PipelineStatus,
  serviceCategory: ServiceCategory,
  lastEvent: LastRunEvent
): Agent => {
  const terminal = mapPipelineToAgent(
    { ...pipeline, pipelineStatuses: [status] },
    serviceCategory
  );
  const listedRunIds =
    pipeline.pipelineStatuses
      ?.slice(0, RUN_HISTORY_LIMIT)
      .filter(({ pipelineState }) => pipelineState !== PipelineState.Queued)
      .flatMap(({ runId }) => (runId === undefined ? [] : [runId])) ?? [];
  const observedRunIds = Array.from(
    new Set([
      ...listedRunIds,
      ...(lastEvent.live?.confirmation?.observedRunIds ?? []),
    ])
  ).slice(0, RUN_HISTORY_LIMIT);

  lastEvent.live = {
    ...selectLiveProgress(terminal),
    lastRunAt: terminal.lastRunAt,
    confirmation: { run: terminal.recentRuns[0], observedRunIds },
  };

  return overlayProgress(base, lastEvent.live);
};

const isLaterParentRun = (
  runId: string,
  startedAt: number | undefined,
  terminal: PipelineStatus,
  current: Agent,
  lastEvent: LastRunEvent
): boolean => {
  const observedRunIds = lastEvent.live?.confirmation?.observedRunIds;
  // The list can lead with an older run whose runner had a faster clock.
  if (!observedRunIds || observedRunIds.includes(runId)) {
    return false;
  }
  const isLater = (startedAt ?? -Infinity) > (terminal.timestamp ?? Infinity);

  return (
    runId !== terminal.runId &&
    isLater &&
    !isSupersededRun(current, lastEvent, runId)
  );
};

const mergePipelineProgress = (
  base: Agent,
  pipeline: IngestionPipeline,
  serviceCategory: ServiceCategory,
  current: Agent | undefined,
  lastEvent: LastRunEvent | undefined
): Agent => {
  if (!lastEvent?.live) {
    return base;
  }
  const live = lastEvent.live;
  const status =
    live.status === 'running'
      ? undefined
      : getTerminalStatus(
          pipeline,
          base.fqn,
          live.currentRunId,
          lastEvent.sameRunDiscoveryAt
        );
  if (!status) {
    return overlayProgress(base, live);
  }
  const nextRunId = base.currentRunId;
  const isHead = status === pipeline.pipelineStatuses?.[0];
  if (
    !isHead &&
    current &&
    nextRunId &&
    isLaterParentRun(nextRunId, base.lastRunAt, status, current, lastEvent)
  ) {
    lastEvent.supersededRunIds = updateSupersededRunIds(
      current,
      lastEvent,
      nextRunId
    );
    lastEvent.blocksCompletedRefresh = false;
  } else if (!isHead) {
    return applyTerminalStatus(
      base,
      pipeline,
      status,
      serviceCategory,
      lastEvent
    );
  }
  lastEvent.live = undefined;

  return base;
};

/**
 * Derives the Agent view-model from the ingestion pipelines and keeps running
 * agents live via one service-scoped SSE connection
 * (`/services/ingestionPipelines/progress/service/{serviceType}/{serviceFqn}/stream`).
 * The backend replays active-run snapshots on connect and pushes every
 * subsequent ProgressUpdate.
 *
 * Database Auto Classification reconciles terminal verdicts from pipeline status,
 * with bounded retries when completion is unconfirmed. Other agents reconcile
 * once all running agents have finished.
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
  const serviceScope = useMemo(
    () => ({ serviceCategory, serviceFqn }),
    [serviceCategory, serviceFqn]
  );
  const serviceScopeRef = useRef(serviceScope);
  serviceScopeRef.current = serviceScope;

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
    const currentAgents = new Map(
      agentsRef.current.map((agent) => [agent.fqn, agent])
    );
    const nextAgents = merged.map((pipeline) => {
      const base = mapPipelineToAgent(pipeline, serviceCategory);

      return mergePipelineProgress(
        base,
        pipeline,
        serviceCategory,
        currentAgents.get(base.fqn),
        lastRunEventRef.current.get(base.fqn)
      );
    });
    agentsRef.current = nextAgents;
    setAgents(nextAgents);
  }, [pipelines, serviceCategory]);

  const replaceAgent = useCallback((updated: Agent, fqn = updated.fqn) => {
    const nextAgents = agentsRef.current.map((agent) =>
      agent.fqn === fqn ? updated : agent
    );
    agentsRef.current = nextAgents;
    setAgents(nextAgents);
  }, []);

  const getCurrentAttemptAgent = useCallback(
    (fqn: string, terminalEvent: LastRunEvent) => {
      if (
        !isMountedRef.current ||
        serviceScopeRef.current !== serviceScope ||
        !terminalEvent.live ||
        lastRunEventRef.current.get(fqn) !== terminalEvent
      ) {
        return;
      }

      return agentsRef.current.find(
        (agent) =>
          agent.fqn === fqn && agent.currentRunId === terminalEvent.runId
      );
    },
    [serviceScope]
  );

  const refetchAgent = useCallback(
    async (fqn: string, terminalEvent?: LastRunEvent) => {
      try {
        const fresh = await getIngestionPipelineByFqn(fqn, {
          fields: TabSpecificField.PIPELINE_STATUSES,
        });
        if (!isMountedRef.current) {
          return;
        }
        if (!terminalEvent) {
          replaceAgent(mapPipelineToAgent(fresh, serviceCategory), fqn);

          return;
        }
        const current = getCurrentAttemptAgent(fqn, terminalEvent);
        if (!current) {
          return;
        }
        const status = getTerminalStatus(
          fresh,
          fqn,
          terminalEvent.runId,
          terminalEvent.sameRunDiscoveryAt
        );
        if (status) {
          replaceAgent(
            applyTerminalStatus(
              current,
              fresh,
              status,
              serviceCategory,
              terminalEvent
            )
          );
        }
      } catch {
        // A terminal stream event can precede the persisted status or its availability.
      }
    },
    [getCurrentAttemptAgent, replaceAgent, serviceCategory]
  );

  const syncCompletedAgents = useCallback(() => {
    if (
      !isMountedRef.current ||
      agentsRef.current.some(
        (agent) =>
          agent.status === 'running' ||
          lastRunEventRef.current.get(agent.fqn)?.blocksCompletedRefresh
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
      const next = applyAgentProgressEvent(currentAgent, lastEvent, event);
      const nextRunEvent = trackRunEvent(
        currentAgent,
        lastEvent,
        event,
        next,
        isTerminal
      );
      lastRunEventRef.current.set(event.pipelineFqn, nextRunEvent);
      replaceAgent(next);

      if (isClassification && isTerminal) {
        void refetchAgent(event.pipelineFqn, nextRunEvent).then(async () => {
          nextRunEvent.blocksCompletedRefresh = false;
          syncCompletedAgents();
          if (nextRunEvent.updateType !== ProgressUpdateType.PipelineComplete) {
            return;
          }

          const isCompletionUnconfirmed = () =>
            getCurrentAttemptAgent(event.pipelineFqn, nextRunEvent)?.status ===
            'none';
          for (const delay of COMPLETION_STATUS_RETRY_DELAYS_MS) {
            if (!isCompletionUnconfirmed()) {
              return;
            }
            await new Promise<void>((resolve) => setTimeout(resolve, delay));
            if (!isCompletionUnconfirmed()) {
              return;
            }
            await refetchAgent(event.pipelineFqn, nextRunEvent);
          }
        });
      } else if (isTerminal) {
        completedThisSessionRef.current.add(event.pipelineFqn);
        syncCompletedAgents();
      }
    },
    [
      getCurrentAttemptAgent,
      replaceAgent,
      syncCompletedAgents,
      refetchAgent,
      serviceCategory,
    ]
  );

  useServiceProgressStream({
    serviceCategory,
    serviceFqn,
    onEvent: handleProgressEvent,
  });

  return { agents, discoveredCount };
};
