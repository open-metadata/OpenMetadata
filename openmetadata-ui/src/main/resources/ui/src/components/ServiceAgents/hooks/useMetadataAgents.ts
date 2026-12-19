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
import { IngestionPipeline } from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import {
  ProgressUpdateType,
  ServiceProgressEvent,
} from '../../../generated/entity/services/ingestionPipelines/serviceProgressEvent';
import { getIngestionPipelineByFqn } from '../../../rest/ingestionPipelineAPI';
import {
  applyProgressToAgent,
  isTerminalProgressUpdate,
  resetAgentProgress,
} from '../../../utils/AgentsProgressPureUtils';
import { Agent } from '../AgentsPage.interface';
import { mapPipelineToAgent } from '../utils/agentsDataMapper';
import { useServiceProgressStream } from './useServiceProgressStream';

interface LastRunEvent {
  runId: string;
  timestamp: number;
  updateType: ProgressUpdateType;
}

const isCurrentStatusReply = (
  current: Agent,
  lastEvent: LastRunEvent | undefined,
  event: ServiceProgressEvent
): boolean =>
  current.currentRunId === event.runId &&
  lastEvent?.runId === event.runId &&
  lastEvent.timestamp === event.event.timestamp;

const shouldIgnoreProgressEvent = (
  agent: Agent,
  lastEvent: LastRunEvent | undefined,
  event: ServiceProgressEvent
): boolean => {
  if (!lastEvent) {
    return false;
  }
  const sameRun = lastEvent.runId === event.runId;
  const isOlderEvent =
    (agent.isDatabaseAutoClassification || sameRun) &&
    event.event.timestamp <= lastEvent.timestamp;
  if (isOlderEvent) {
    return true;
  }
  const isCompletedRun =
    sameRun && isTerminalProgressUpdate(lastEvent.updateType);
  const isProgressUpdate =
    !isTerminalProgressUpdate(event.event.updateType) &&
    event.event.updateType !== ProgressUpdateType.Discovery;

  return (
    agent.isDatabaseAutoClassification && isCompletedRun && isProgressUpdate
  );
};

const reconcileStatusReply = (
  mapped: Agent | undefined,
  current: Agent,
  event: ServiceProgressEvent
): Agent | undefined => {
  const sameRun =
    mapped?.fqn === event.pipelineFqn && mapped?.currentRunId === event.runId;
  const terminalStatus =
    mapped &&
    ['success', 'partial', 'failed', 'stopped'].includes(mapped.status);

  return sameRun && terminalStatus
    ? mapped
    : {
        ...current,
        status:
          event.event.updateType === ProgressUpdateType.Error
            ? 'failed'
            : 'none',
      };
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

  const liveOverridesRef = useRef<Map<string, Agent>>(new Map());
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
    setAgents(
      merged.map((pipeline) => {
        const base = mapPipelineToAgent(pipeline, serviceCategory);
        const live = liveOverridesRef.current.get(base.fqn);

        return live?.status === 'running'
          ? {
              ...base,
              ...(live.isDatabaseAutoClassification ? live : {}),
              status: live.status,
              pct: live.pct,
              assets: live.assets,
              target: live.target,
              eta: live.eta,
            }
          : base;
      })
    );
  }, [pipelines, serviceCategory]);

  const refetchAgent = useCallback(
    async (fqn: string, event?: ServiceProgressEvent) => {
      let mapped: Agent | undefined;
      try {
        const fresh = await getIngestionPipelineByFqn(fqn, {
          fields: TabSpecificField.PIPELINE_STATUSES,
        });
        mapped = mapPipelineToAgent(fresh, serviceCategory);
      } catch {
        // A terminal stream event can precede the persisted status or its availability.
      }
      if (!isMountedRef.current) {
        return;
      }
      if (event) {
        const lastEvent = lastRunEventRef.current.get(fqn);
        const current = agentsRef.current.find((agent) => agent.fqn === fqn);
        if (!current || !isCurrentStatusReply(current, lastEvent, event)) {
          return;
        }
        mapped = reconcileStatusReply(mapped, current, event);
      }
      if (mapped) {
        const updated = mapped;
        const nextAgents = agentsRef.current.map((agent) =>
          agent.fqn === fqn ? updated : agent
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
      agentsRef.current.some((agent) => agent.status === 'running')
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
      const nextRunEvent: LastRunEvent = {
        runId: event.runId,
        timestamp: event.event.timestamp,
        updateType: event.event.updateType,
      };
      lastRunEventRef.current.set(event.pipelineFqn, nextRunEvent);

      const isTerminal = isTerminalProgressUpdate(event.event.updateType);
      const nextAgents = agentsRef.current.map((agent) => {
        if (agent.fqn !== event.pipelineFqn) {
          return agent;
        }
        const isNewRun =
          (isClassification ? agent.currentRunId : lastEvent?.runId) !==
          event.runId;
        const isRestart =
          isClassification &&
          event.event.updateType === ProgressUpdateType.Discovery;
        const base = isNewRun || isRestart ? resetAgentProgress(agent) : agent;
        const next = applyProgressToAgent(base, event.event);
        if (isTerminal) {
          liveOverridesRef.current.delete(agent.fqn);
        } else {
          liveOverridesRef.current.set(agent.fqn, next);
        }

        return next;
      });

      agentsRef.current = nextAgents;
      setAgents(nextAgents);

      if (isClassification && isTerminal) {
        void refetchAgent(event.pipelineFqn, event).then(syncCompletedAgents);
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
