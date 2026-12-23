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

import { act, renderHook } from '@testing-library/react-hooks';
import { ServiceCategory } from '../../../enums/service.enum';
import {
  IngestionPipeline,
  PipelineState,
  PipelineStatus,
  PipelineType,
} from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import {
  ProgressUpdateType,
  ServiceProgressEvent,
} from '../../../generated/entity/services/ingestionPipelines/serviceProgressEvent';
import { useMetadataAgents } from './useMetadataAgents';

let capturedOnEvent: (event: ServiceProgressEvent) => void;

jest.mock('./useServiceProgressStream', () => ({
  useServiceProgressStream: jest.fn(
    (options: { onEvent: (event: ServiceProgressEvent) => void }) => {
      capturedOnEvent = options.onEvent;

      return { streamHealth: 'live' };
    }
  ),
}));

const mockGetIngestionPipelineByFqn = jest.fn();

jest.mock('../../../rest/ingestionPipelineAPI', () => ({
  getIngestionPipelineByFqn: jest.fn((...args) =>
    mockGetIngestionPipelineByFqn(...args)
  ),
}));

const buildPipeline = (name: string): IngestionPipeline =>
  ({
    id: `id-${name}`,
    name,
    fullyQualifiedName: `testSnowflake.${name}`,
    pipelineType: PipelineType.Metadata,
  } as IngestionPipeline);

const buildEvent = (
  pipelineFqn: string,
  overrides: Partial<ServiceProgressEvent> = {},
  eventOverrides: Partial<ServiceProgressEvent['event']> = {}
): ServiceProgressEvent => ({
  pipelineFqn,
  runId: 'run-1',
  event: {
    runId: 'run-1',
    timestamp: 1751500000000,
    updateType: ProgressUpdateType.Processing,
    ...eventOverrides,
  },
  ...overrides,
});

const renderAgentsHook = (pipelines: IngestionPipeline[]) =>
  renderHook(
    ({ pipelines: currentPipelines }) =>
      useMetadataAgents(
        currentPipelines,
        ServiceCategory.DATABASE_SERVICES,
        'testSnowflake'
      ),
    { initialProps: { pipelines } }
  );

describe('useMetadataAgents', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockGetIngestionPipelineByFqn.mockResolvedValue(
      buildPipeline('metadata_agent')
    );
  });

  it('maps the pipelines prop to agents', () => {
    const { result } = renderAgentsHook([buildPipeline('metadata_agent')]);

    expect(result.current.agents).toHaveLength(1);
    expect(result.current.agents[0].fqn).toBe('testSnowflake.metadata_agent');
  });

  it('applies progress events to known agents', () => {
    const { result } = renderAgentsHook([buildPipeline('metadata_agent')]);

    act(() => {
      capturedOnEvent(
        buildEvent(
          'testSnowflake.metadata_agent',
          {},
          {
            totalAssetsIngested: 42,
          }
        )
      );
    });

    expect(result.current.agents[0].status).toBe('running');
    expect(result.current.agents[0].assets).toBe(42);
  });

  it('drops events for unknown agents without an attached pipeline', () => {
    const { result } = renderAgentsHook([buildPipeline('metadata_agent')]);

    act(() => {
      capturedOnEvent(buildEvent('testSnowflake.autopilot_agent'));
    });

    expect(result.current.agents).toHaveLength(1);
  });

  it('adds an unknown agent from a DISCOVERY event carrying the pipeline', () => {
    const { result } = renderAgentsHook([buildPipeline('metadata_agent')]);

    act(() => {
      capturedOnEvent(
        buildEvent(
          'testSnowflake.autopilot_agent',
          { ingestionPipeline: buildPipeline('autopilot_agent') },
          { updateType: ProgressUpdateType.Discovery }
        )
      );
    });

    expect(result.current.agents).toHaveLength(2);

    const discovered = result.current.agents.find(
      (agent) => agent.fqn === 'testSnowflake.autopilot_agent'
    );

    expect(discovered?.status).toBe('running');
  });

  it('drops a DISCOVERY event whose pipeline type is not a metadata agent type', () => {
    const { result } = renderAgentsHook([buildPipeline('metadata_agent')]);

    const appPipeline = {
      ...buildPipeline('mysql_service_TierAutomation'),
      pipelineType: PipelineType.Application,
    } as IngestionPipeline;

    act(() => {
      capturedOnEvent(
        buildEvent(
          'testSnowflake.mysql_service_TierAutomation',
          { ingestionPipeline: appPipeline },
          { updateType: ProgressUpdateType.Discovery }
        )
      );
    });

    expect(result.current.agents).toHaveLength(1);
    expect(result.current.discoveredCount).toBe(0);
  });

  it('applies later progress frames to a discovered agent', () => {
    const { result } = renderAgentsHook([buildPipeline('metadata_agent')]);

    act(() => {
      capturedOnEvent(
        buildEvent(
          'testSnowflake.autopilot_agent',
          { ingestionPipeline: buildPipeline('autopilot_agent') },
          { updateType: ProgressUpdateType.Discovery }
        )
      );
      capturedOnEvent(
        buildEvent(
          'testSnowflake.autopilot_agent',
          {},
          {
            timestamp: 1751500001000,
            totalAssetsIngested: 7,
          }
        )
      );
    });

    const discovered = result.current.agents.find(
      (agent) => agent.fqn === 'testSnowflake.autopilot_agent'
    );

    expect(discovered?.assets).toBe(7);
  });

  it('keeps a discovered agent when the pipelines prop lags behind', () => {
    const initial = [buildPipeline('metadata_agent')];
    const { result, rerender } = renderAgentsHook(initial);

    act(() => {
      capturedOnEvent(
        buildEvent(
          'testSnowflake.autopilot_agent',
          { ingestionPipeline: buildPipeline('autopilot_agent') },
          { updateType: ProgressUpdateType.Discovery }
        )
      );
    });

    rerender({ pipelines: [...initial] });

    expect(
      result.current.agents.some(
        (agent) => agent.fqn === 'testSnowflake.autopilot_agent'
      )
    ).toBe(true);
  });

  it('tracks stream-discovered agents in discoveredCount until the prop catches up', () => {
    const initial = [buildPipeline('metadata_agent')];
    const { result, rerender } = renderAgentsHook(initial);

    expect(result.current.discoveredCount).toBe(0);

    act(() => {
      capturedOnEvent(
        buildEvent(
          'testSnowflake.autopilot_agent',
          { ingestionPipeline: buildPipeline('autopilot_agent') },
          { updateType: ProgressUpdateType.Discovery }
        )
      );
    });

    expect(result.current.discoveredCount).toBe(1);

    rerender({ pipelines: [...initial] });

    expect(result.current.discoveredCount).toBe(1);

    rerender({ pipelines: [...initial, buildPipeline('autopilot_agent')] });

    expect(result.current.discoveredCount).toBe(0);
  });

  it('does not duplicate a discovered agent once the prop includes it', () => {
    const initial = [buildPipeline('metadata_agent')];
    const { result, rerender } = renderAgentsHook(initial);

    act(() => {
      capturedOnEvent(
        buildEvent(
          'testSnowflake.autopilot_agent',
          { ingestionPipeline: buildPipeline('autopilot_agent') },
          { updateType: ProgressUpdateType.Discovery }
        )
      );
    });

    rerender({ pipelines: [...initial, buildPipeline('autopilot_agent')] });

    expect(
      result.current.agents.filter(
        (agent) => agent.fqn === 'testSnowflake.autopilot_agent'
      )
    ).toHaveLength(1);
  });
});

describe('classification status reconciliation', () => {
  const pipeline = (
    runId = 'run-1',
    state = PipelineState.Running,
    processed = 98,
    times: Pick<PipelineStatus, 'timestamp' | 'endDate'> = {}
  ): IngestionPipeline => ({
    ...buildPipeline('classification'),
    pipelineType: PipelineType.AutoClassification,
    pipelineStatuses: [
      {
        ...times,
        runId,
        pipelineState: state,
        status: [
          {
            name: 'Source',
            records: 100,
            progress: { Table: { processed, total: 100 } },
          },
          { name: 'Sampler', records: 98, errors: 2 },
        ],
      },
    ],
  });
  const emit = (
    type: ProgressUpdateType,
    timestamp: number,
    runId = 'run-1',
    assets = 98,
    restored?: number
  ) =>
    capturedOnEvent(
      buildEvent(
        'testSnowflake.classification',
        { runId },
        {
          runId,
          updateType: type,
          timestamp,
          totalAssetsIngested: assets,
          globalCounters: [
            { entityType: 'Table', done: assets, total: 100, restored },
          ],
        }
      )
    );

  const holdStatusRead = () => {
    let resolve!: (value: IngestionPipeline) => void;
    let reject!: (error: Error) => void;
    mockGetIngestionPipelineByFqn.mockReturnValueOnce(
      new Promise<IngestionPipeline>((done, fail) => {
        resolve = done;
        reject = fail;
      })
    );

    return { resolve, reject };
  };

  beforeEach(() => jest.clearAllMocks());

  afterEach(() => {
    jest.useRealTimers();
  });

  it('resets progress and stale errors on same-run discovery without fetching status', () => {
    const { result } = renderAgentsHook([pipeline()]);
    act(() => {
      emit(ProgressUpdateType.Discovery, 100, 'run-1', 0);
      emit(ProgressUpdateType.Processing, 101, 'run-1', 20);
      emit(ProgressUpdateType.Discovery, 100, 'run-1', 0);
    });

    expect(mockGetIngestionPipelineByFqn).not.toHaveBeenCalled();
    expect(result.current.agents[0]).toMatchObject({
      assets: 20,
      pct: 20,
      errors: 0,
      warnings: 0,
      status: 'running',
    });
  });

  it('reconciles partial completion while another agent still runs', async () => {
    mockGetIngestionPipelineByFqn.mockResolvedValue(
      pipeline('run-1', PipelineState.PartialSuccess, 100)
    );
    const { result } = renderAgentsHook([
      pipeline(),
      buildPipeline('metadata_agent'),
    ]);
    await act(async () => {
      capturedOnEvent(buildEvent('testSnowflake.metadata_agent'));
      emit(ProgressUpdateType.PipelineComplete, 102, 'run-1', 100);
    });

    expect(result.current.agents[0]).toMatchObject({
      assets: 100,
      errors: 2,
      status: 'success',
    });
    expect(result.current.agents[1].status).toBe('running');
  });

  it.each([true, false])(
    'refreshes both agents (classification finishes last: %s)',
    async (classificationLast) => {
      let finishClassification!: (value: IngestionPipeline) => void;
      const metadataFqn = 'testSnowflake.metadata_agent';
      const metadata = buildPipeline('metadata_agent');
      const finalMetadata = {
        ...metadata,
        pipelineStatuses: [
          {
            runId: 'run-1',
            pipelineState: PipelineState.Success,
            status: [{ name: 'Source', records: 10, warnings: 3 }],
          },
        ],
      };
      mockGetIngestionPipelineByFqn.mockImplementation((fqn: string) =>
        fqn === 'testSnowflake.classification'
          ? new Promise<IngestionPipeline>((resolve) => {
              finishClassification = resolve;
            })
          : Promise.resolve(finalMetadata)
      );
      const { result } = renderAgentsHook([pipeline(), metadata]);
      act(() => {
        emit(ProgressUpdateType.Processing, 100);
        capturedOnEvent(buildEvent(metadataFqn));
      });
      const finishMetadata = () =>
        capturedOnEvent(
          buildEvent(
            metadataFqn,
            {},
            {
              timestamp: 1751500000001,
              updateType: ProgressUpdateType.PipelineComplete,
            }
          )
        );
      await act(async () => {
        if (classificationLast) {
          finishMetadata();
          emit(ProgressUpdateType.PipelineComplete, 101);
        } else {
          emit(ProgressUpdateType.PipelineComplete, 101);
          finishMetadata();
        }
      });

      expect(mockGetIngestionPipelineByFqn).toHaveBeenCalledTimes(1);

      await act(async () => {
        finishClassification(pipeline('run-1', PipelineState.PartialSuccess));
      });

      expect(result.current.agents[0]).toMatchObject({
        status: 'success',
        errors: 2,
      });
      expect(result.current.agents[1]).toMatchObject({
        status: 'success',
        warnings: 3,
        assets: 10,
      });
      expect(mockGetIngestionPipelineByFqn).toHaveBeenCalledTimes(2);
    }
  );

  it('preserves a confirmed stopped status', async () => {
    mockGetIngestionPipelineByFqn.mockResolvedValue(
      pipeline('run-1', PipelineState.Stopped, 99)
    );
    const { result } = renderAgentsHook([pipeline()]);
    await act(async () => {
      emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 99);
    });

    expect(result.current.agents[0]).toMatchObject({ status: 'stopped' });
  });

  it('bounds completion retries and preserves counts if the verdict remains unavailable', async () => {
    jest.useFakeTimers();
    mockGetIngestionPipelineByFqn.mockRejectedValue(new Error('unavailable'));
    const { result } = renderAgentsHook([
      pipeline(),
      buildPipeline('metadata_agent'),
    ]);
    await act(async () => {
      capturedOnEvent(buildEvent('testSnowflake.metadata_agent'));
      emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
    });

    expect(mockGetIngestionPipelineByFqn).toHaveBeenCalledTimes(1);

    await act(async () => {
      await jest.advanceTimersByTimeAsync(10_000);
    });

    expect(mockGetIngestionPipelineByFqn).toHaveBeenCalledTimes(4);
    expect(result.current.agents[0]).toMatchObject({
      status: 'none',
      assets: 100,
      errors: 2,
    });
    expect(result.current.agents[1].status).toBe('running');
  });

  it.each(['failed read', 'late status row'])(
    'recovers the final verdict after a %s',
    async (firstRead) => {
      jest.useFakeTimers();
      if (firstRead === 'failed read') {
        mockGetIngestionPipelineByFqn.mockRejectedValueOnce(
          new Error('unavailable')
        );
      } else {
        mockGetIngestionPipelineByFqn.mockResolvedValueOnce(pipeline());
      }
      mockGetIngestionPipelineByFqn.mockResolvedValueOnce(
        pipeline('run-1', PipelineState.PartialSuccess, 97)
      );
      const { result } = renderAgentsHook([pipeline()]);

      await act(async () => {
        emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
      });
      await act(async () => {
        await jest.advanceTimersByTimeAsync(5_000);
      });

      expect(mockGetIngestionPipelineByFqn).toHaveBeenCalledTimes(2);
      expect(result.current.agents[0]).toMatchObject({
        status: 'success',
        assets: 97,
        recentRuns: [{ id: 'run-1', status: 'partial' }],
      });
    }
  );

  it('recovers the final verdict when the status row becomes readable after three seconds', async () => {
    jest.useFakeTimers();
    mockGetIngestionPipelineByFqn.mockResolvedValue(pipeline());
    const { result } = renderAgentsHook([pipeline()]);

    await act(async () => {
      emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
      await jest.advanceTimersByTimeAsync(3_000);
    });

    expect(result.current.agents[0].status).toBe('none');

    mockGetIngestionPipelineByFqn.mockResolvedValue(
      pipeline('run-1', PipelineState.PartialSuccess, 97)
    );
    await act(async () => {
      await jest.advanceTimersByTimeAsync(2_000);
    });

    expect(result.current.agents[0]).toMatchObject({
      status: 'success',
      assets: 97,
      recentRuns: [{ id: 'run-1', status: 'partial' }],
    });
  });

  it('stops retrying completion when a replacement starts with the same run ID', async () => {
    jest.useFakeTimers();
    mockGetIngestionPipelineByFqn.mockRejectedValueOnce(
      new Error('unavailable')
    );
    mockGetIngestionPipelineByFqn.mockResolvedValue(
      pipeline('run-1', PipelineState.PartialSuccess, 97)
    );
    const { result } = renderAgentsHook([pipeline()]);
    await act(async () => {
      emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
    });
    act(() => {
      emit(ProgressUpdateType.Discovery, 102, 'run-1', 0);
    });
    await act(async () => {
      await jest.advanceTimersByTimeAsync(5_000);
    });

    expect(mockGetIngestionPipelineByFqn).toHaveBeenCalledTimes(1);
    expect(result.current.agents[0]).toMatchObject({
      status: 'running',
      assets: 0,
      currentRunId: 'run-1',
    });
  });

  it.each([false, true])(
    'stops retrying completion after switching services (returning: %s)',
    async (returnsToService) => {
      jest.useFakeTimers();
      mockGetIngestionPipelineByFqn.mockRejectedValue(new Error('unavailable'));
      const pipelines = [pipeline()];
      const { rerender } = renderHook(
        ({ serviceFqn }) =>
          useMetadataAgents(
            pipelines,
            ServiceCategory.DATABASE_SERVICES,
            serviceFqn
          ),
        { initialProps: { serviceFqn: 'testSnowflake' } }
      );
      await act(async () => {
        emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
      });
      rerender({ serviceFqn: 'otherService' });
      if (returnsToService) {
        rerender({ serviceFqn: 'testSnowflake' });
      }
      await act(async () => {
        await jest.advanceTimersByTimeAsync(5_000);
      });

      expect(mockGetIngestionPipelineByFqn).toHaveBeenCalledTimes(1);
    }
  );

  it.each([PipelineState.Running, PipelineState.Queued])(
    'shows unavailable for an unconfirmed terminal status %s',
    async (state) => {
      mockGetIngestionPipelineByFqn.mockResolvedValue(pipeline('run-1', state));
      const { result } = renderAgentsHook([pipeline()]);
      await act(async () => {
        emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
      });

      expect(result.current.agents[0]).toMatchObject({
        status: 'none',
        assets: 100,
        errors: 2,
      });
    }
  );

  it('preserves an explicit Error event when its final status is unavailable', async () => {
    const read = holdStatusRead();
    const { result, rerender } = renderAgentsHook([pipeline()]);
    act(() => {
      emit(ProgressUpdateType.Error, 101, 'run-1', 99);
    });
    rerender({ pipelines: [pipeline('run-1', PipelineState.Running, 12)] });

    expect(result.current.agents[0]).toMatchObject({
      status: 'failed',
      assets: 99,
    });

    await act(async () => {
      read.reject(new Error('unavailable'));
    });

    expect(result.current.agents[0]).toMatchObject({
      status: 'failed',
      assets: 99,
      errors: 2,
    });
    expect(mockGetIngestionPipelineByFqn).toHaveBeenCalledTimes(1);
  });

  it('refreshes a finished generic agent while a classification Error read is pending', async () => {
    const read = holdStatusRead();
    const metadata = buildPipeline('metadata_agent');
    mockGetIngestionPipelineByFqn.mockResolvedValueOnce({
      ...metadata,
      pipelineStatuses: [
        {
          runId: 'run-1',
          pipelineState: PipelineState.Success,
          status: [{ name: 'Source', records: 10, warnings: 3 }],
        },
      ],
    });
    const fqn = 'testSnowflake.metadata_agent';
    const { result } = renderAgentsHook([pipeline(), metadata]);
    await act(async () => {
      capturedOnEvent(buildEvent(fqn));
      emit(ProgressUpdateType.Error, 101);
      capturedOnEvent(
        buildEvent(
          fqn,
          {},
          {
            timestamp: 1751500000001,
            updateType: ProgressUpdateType.PipelineComplete,
          }
        )
      );
    });

    const [classification, finishedMetadata] = result.current.agents;
    await act(async () => {
      read.reject(new Error('unavailable'));
    });

    expect(classification.status).toBe('failed');
    expect(finishedMetadata).toMatchObject({
      status: 'success',
      assets: 10,
      warnings: 3,
    });
  });

  it('uses the matching terminal status from an older list entry and preserves refreshed settings', async () => {
    const read = holdStatusRead();
    const { result, rerender } = renderAgentsHook([pipeline()]);
    act(() => {
      emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
    });
    rerender({
      pipelines: [
        {
          ...pipeline('run-0', PipelineState.Success, 15),
          displayName: 'Renamed classification',
          enabled: false,
        },
      ],
    });

    expect(result.current.agents[0]).toMatchObject({
      name: 'Renamed classification',
      enabled: false,
      currentRunId: 'run-1',
      status: 'none',
      assets: 100,
      finishedAt: expect.any(String),
    });

    await act(async () => {
      read.resolve({
        ...pipeline(),
        pipelineStatuses: [
          ...(pipeline('run-0', PipelineState.Success, 15).pipelineStatuses ??
            []),
          ...(pipeline('run-1', PipelineState.PartialSuccess, 97)
            .pipelineStatuses ?? []),
        ],
      });
    });

    expect(result.current.agents[0]).toMatchObject({
      name: 'Renamed classification',
      enabled: false,
      currentRunId: 'run-1',
      status: 'success',
      assets: 97,
      recentRuns: [
        { id: 'run-0', status: 'success' },
        { id: 'run-1', status: 'partial' },
      ],
    });
  });

  it('lets a matching terminal parent refresh hand off to a later run', async () => {
    const read = holdStatusRead();
    const { result, rerender } = renderAgentsHook([
      pipeline('run-1', PipelineState.Failed, 12, { endDate: 90 }),
    ]);
    act(() => {
      emit(ProgressUpdateType.Discovery, 95, 'run-1', 0);
      emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
    });
    rerender({
      pipelines: [
        pipeline('run-1', PipelineState.PartialSuccess, 97, { endDate: 100 }),
      ],
    });
    await act(async () => {
      read.resolve(
        pipeline('run-1', PipelineState.Success, 100, { endDate: 100 })
      );
    });

    expect(result.current.agents[0]).toMatchObject({
      status: 'success',
      assets: 97,
    });

    rerender({ pipelines: [pipeline('run-2', PipelineState.Running, 12)] });

    expect(result.current.agents[0]).toMatchObject({
      status: 'running',
      currentRunId: 'run-2',
      assets: 12,
    });
  });

  it('keeps a confirmed run until a live successor arrives and rejects late discovery for the superseded run', async () => {
    const terminal = pipeline('run-1', PipelineState.PartialSuccess, 97, {
      timestamp: 90,
      endDate: 100,
    });
    const read = holdStatusRead();
    const { result, rerender } = renderAgentsHook([pipeline()]);
    act(() => {
      emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
    });
    await act(async () => {
      read.resolve(terminal);
    });

    const later = pipeline('run-2', PipelineState.Running, 12, {
      timestamp: 110,
    });
    rerender({
      pipelines: [
        {
          ...later,
          pipelineStatuses: [
            ...(later.pipelineStatuses ?? []),
            ...(terminal.pipelineStatuses ?? []),
          ],
        },
      ],
    });

    expect(result.current.agents[0]).toMatchObject({
      status: 'success',
      currentRunId: 'run-1',
      assets: 97,
    });

    rerender({ pipelines: [later] });

    expect(result.current.agents[0]).toMatchObject({
      status: 'success',
      currentRunId: 'run-1',
      assets: 97,
    });

    act(() => {
      emit(ProgressUpdateType.Discovery, 111, 'run-2', 4);
    });
    rerender({ pipelines: [later] });

    expect(result.current.agents[0]).toMatchObject({
      status: 'running',
      currentRunId: 'run-2',
      assets: 4,
      recentRuns: [],
    });

    act(() => {
      emit(ProgressUpdateType.Discovery, 120, 'run-1', 0);
    });

    expect(result.current.agents[0].currentRunId).toBe('run-2');
  });

  it('shows a successor missed by the stream when the hook mounts afresh', async () => {
    const terminal = pipeline('run-1', PipelineState.PartialSuccess, 97, {
      timestamp: 90,
      endDate: 100,
    });
    const queued = pipeline('run-2', PipelineState.Queued, 0, {
      timestamp: 110,
    });
    mockGetIngestionPipelineByFqn.mockResolvedValueOnce({
      ...terminal,
      pipelineStatuses: [
        ...(queued.pipelineStatuses ?? []),
        ...(terminal.pipelineStatuses ?? []),
      ],
    });
    const { result, rerender, unmount } = renderAgentsHook([pipeline()]);
    await act(async () => {
      emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
    });

    expect(result.current.agents[0]).toMatchObject({
      status: 'success',
      currentRunId: 'run-1',
    });

    const running = pipeline('run-2', PipelineState.Running, 12, {
      timestamp: 110,
    });
    const latest = {
      ...running,
      pipelineStatuses: [
        ...(running.pipelineStatuses ?? []),
        ...(terminal.pipelineStatuses ?? []),
      ],
    };
    rerender({ pipelines: [latest] });

    expect(result.current.agents[0]).toMatchObject({
      status: 'success',
      currentRunId: 'run-1',
    });

    unmount();
    const reloaded = renderAgentsHook([latest]);

    expect(reloaded.result.current.agents[0]).toMatchObject({
      status: 'running',
      currentRunId: 'run-2',
      assets: 12,
    });
  });

  it('keeps the confirmed run when a known prior run leads the parent list', async () => {
    const previous = pipeline('run-0', PipelineState.Success, 30, {
      timestamp: 120,
    });
    const terminal = pipeline('run-1', PipelineState.PartialSuccess, 97, {
      timestamp: 90,
      endDate: 100,
    });
    const read = holdStatusRead();
    const { result, rerender } = renderAgentsHook([previous]);
    act(() => {
      emit(ProgressUpdateType.Discovery, 90, 'run-1');
      emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
    });
    rerender({
      pipelines: [
        {
          ...previous,
          pipelineStatuses: [
            ...(previous.pipelineStatuses ?? []),
            ...(terminal.pipelineStatuses ?? []),
          ],
        },
      ],
    });

    expect(result.current.agents[0]).toMatchObject({
      status: 'success',
      currentRunId: 'run-1',
      assets: 97,
    });

    await act(async () => {
      read.reject(new Error('unavailable'));
    });
  });

  it('reconciles the confirmed run below the parent head', async () => {
    const fasterClock = pipeline('run-0', PipelineState.Success, 30, {
      timestamp: 120,
    });
    const selected = pipeline('run-1', PipelineState.PartialSuccess, 97, {
      timestamp: 90,
      endDate: 110,
    });
    const snapshot = {
      ...selected,
      pipelineStatuses: [
        ...(fasterClock.pipelineStatuses ?? []),
        ...(selected.pipelineStatuses ?? []),
      ],
    };
    mockGetIngestionPipelineByFqn.mockResolvedValueOnce(snapshot);
    const { result, rerender } = renderAgentsHook([pipeline()]);
    await act(async () => {
      emit(ProgressUpdateType.Discovery, 90, 'run-1', 0);
      emit(ProgressUpdateType.PipelineComplete, 110, 'run-1', 100);
    });

    expect(result.current.agents[0]).toMatchObject({
      status: 'success',
      currentRunId: 'run-1',
      assets: 97,
    });

    rerender({ pipelines: [snapshot] });

    expect(result.current.agents[0]).toMatchObject({
      status: 'success',
      currentRunId: 'run-1',
      assets: 97,
    });

    const updated = pipeline('run-1', PipelineState.Failed, 98, {
      timestamp: 90,
      endDate: 110,
    });
    rerender({
      pipelines: [
        {
          ...snapshot,
          pipelineStatuses: [
            ...(fasterClock.pipelineStatuses ?? []),
            ...(updated.pipelineStatuses ?? []),
          ],
        },
      ],
    });

    expect(result.current.agents[0]).toMatchObject({
      status: 'failed',
      currentRunId: 'run-1',
      assets: 98,
    });
  });

  it('accepts an undated terminal status after the first discovery for a running row', async () => {
    mockGetIngestionPipelineByFqn.mockResolvedValueOnce(
      pipeline('run-1', PipelineState.PartialSuccess, 97, { timestamp: 90 })
    );
    const { result } = renderAgentsHook([
      pipeline('run-1', PipelineState.Running, 12, { timestamp: 90 }),
    ]);
    await act(async () => {
      emit(ProgressUpdateType.Discovery, 95, 'run-1', 0);
      emit(ProgressUpdateType.Processing, 100, 'run-1', 50);
      emit(ProgressUpdateType.PipelineComplete, 110, 'run-1', 100);
    });

    expect(result.current.agents[0]).toMatchObject({
      status: 'success',
      currentRunId: 'run-1',
      assets: 97,
    });
  });

  it.each([100, undefined])(
    'keeps the current attempt read when an earlier terminal row has endDate %s',
    async (endDate) => {
      const previousAttempt = pipeline('run-1', PipelineState.Failed, 12, {
        timestamp: 80,
        endDate,
      });
      const read = holdStatusRead();
      const { result, rerender } = renderAgentsHook([previousAttempt]);
      act(() => {
        emit(ProgressUpdateType.Discovery, 110, 'run-1', 0);
        emit(ProgressUpdateType.PipelineComplete, 120, 'run-1', 100);
      });
      rerender({ pipelines: [{ ...previousAttempt }] });
      const beforeRead = result.current.agents[0];
      await act(async () => {
        read.resolve(
          pipeline('run-1', PipelineState.PartialSuccess, 97, {
            timestamp: 80,
            endDate: 120,
          })
        );
      });

      expect(beforeRead).toMatchObject({
        status: 'none',
        currentRunId: 'run-1',
        assets: 100,
      });
      expect(result.current.agents[0]).toMatchObject({
        status: 'success',
        currentRunId: 'run-1',
        assets: 97,
      });
    }
  );

  it.each(['unavailable', 'wrong run', 'running', 'queued'])(
    'keeps a terminal parent status when the targeted read returns %s',
    async (reply) => {
      jest.useFakeTimers();
      const read = holdStatusRead();
      const { result, rerender } = renderAgentsHook([pipeline()]);
      act(() => {
        emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
      });
      rerender({
        pipelines: [pipeline('run-1', PipelineState.PartialSuccess, 97)],
      });

      expect(result.current.agents[0]).toMatchObject({
        status: 'success',
        assets: 97,
      });

      await act(async () => {
        if (reply === 'unavailable') {
          read.reject(new Error('unavailable'));
        } else if (reply === 'wrong run') {
          read.resolve(pipeline('run-0', PipelineState.Success, 15));
        } else {
          const state =
            reply === 'running' ? PipelineState.Running : PipelineState.Queued;
          read.resolve(pipeline('run-1', state, 10));
        }
        await jest.advanceTimersByTimeAsync(5_000);
      });

      expect(mockGetIngestionPipelineByFqn).toHaveBeenCalledTimes(1);
      expect(result.current.agents[0]).toMatchObject({
        currentRunId: 'run-1',
        status: 'success',
        assets: 97,
      });
    }
  );

  it('does not use a different run status as confirmation', async () => {
    mockGetIngestionPipelineByFqn.mockResolvedValue(
      pipeline('run-0', PipelineState.Success)
    );
    const { result } = renderAgentsHook([pipeline()]);
    await act(async () => {
      emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
    });

    expect(result.current.agents[0]).toMatchObject({
      status: 'none',
      assets: 100,
      currentRunId: 'run-1',
      errors: 2,
    });
  });

  it('shows no status when completion is unconfirmed and cached errors are zero', async () => {
    mockGetIngestionPipelineByFqn.mockRejectedValue(new Error('unavailable'));
    const input = pipeline();
    input.pipelineStatuses = [
      {
        runId: 'run-1',
        pipelineState: PipelineState.Running,
        status: [{ name: 'Source', warnings: 2 }],
      },
    ];
    const { result } = renderAgentsHook([input]);
    await act(async () => {
      emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
    });

    expect(result.current.agents[0]).toMatchObject({
      status: 'none',
      warnings: 2,
      assets: 100,
    });
  });

  it('ignores a failed terminal read fallback after a new run starts', async () => {
    let reject!: (error: Error) => void;
    mockGetIngestionPipelineByFqn.mockReturnValueOnce(
      new Promise<IngestionPipeline>((_resolve, fail) => {
        reject = fail;
      })
    );
    const { result } = renderAgentsHook([pipeline()]);
    await act(async () => {
      emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
    });
    act(() => {
      emit(ProgressUpdateType.Processing, 102, 'run-2', 1);
    });
    await act(async () => {
      reject(new Error('unavailable'));
    });

    expect(result.current.agents[0]).toMatchObject({
      status: 'running',
      currentRunId: 'run-2',
      assets: 1,
    });
  });

  it('uses recovered table progress when restarting a formerly partial run', async () => {
    mockGetIngestionPipelineByFqn.mockResolvedValue(
      pipeline('run-1', PipelineState.PartialSuccess)
    );
    const { result } = renderAgentsHook([
      pipeline('run-1', PipelineState.PartialSuccess),
    ]);
    await act(async () => {
      emit(ProgressUpdateType.Discovery, 100);
    });

    expect(result.current.agents[0]).toMatchObject({
      status: 'running',
      assets: 98,
      target: 100,
      pct: 98,
    });
  });

  it('keeps live counts and refreshed settings and resets progress on replacement discovery', () => {
    const { result, rerender } = renderAgentsHook([
      pipeline('run-0', PipelineState.Failed),
    ]);
    act(() => {
      emit(ProgressUpdateType.Processing, 101, 'run-1', 99, 98);
    });
    rerender({
      pipelines: [
        {
          ...pipeline('run-0', PipelineState.Success, 0),
          enabled: false,
          displayName: 'Renamed classification',
          airflowConfig: {
            scheduleInterval: '0 * * * *',
            pipelineTimezone: 'Europe/Madrid',
          },
        },
      ],
    });

    expect(result.current.agents[0]).toMatchObject({
      enabled: false,
      name: 'Renamed classification',
      schedule: '0 * * * *',
      scheduleTimezone: 'Europe/Madrid',
      recentRuns: [{ id: 'run-0', status: 'success' }],
      currentRunId: 'run-1',
      status: 'running',
      assets: 99,
      pct: 99,
      restored: 98,
      errors: 0,
      warnings: 0,
    });

    act(() => {
      emit(ProgressUpdateType.Discovery, 102, 'run-1', 0);
    });

    expect(result.current.agents[0]).toMatchObject({
      assets: 0,
      pct: 0,
      restored: 0,
      errors: 0,
      warnings: 0,
    });
  });

  it.each([ProgressUpdateType.Processing, ProgressUpdateType.StepComplete])(
    'keeps the terminal status when a late %s update beats the read',
    async (updateType) => {
      let finish!: (value: IngestionPipeline) => void;
      mockGetIngestionPipelineByFqn.mockReturnValueOnce(
        new Promise<IngestionPipeline>((resolve) => {
          finish = resolve;
        })
      );
      const { result } = renderAgentsHook([pipeline()]);
      act(() => {
        emit(ProgressUpdateType.Processing, 100, 'run-1', 98);
        emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
        emit(updateType, 102, 'run-1', 99);
      });

      expect(result.current.agents[0]).toMatchObject({
        status: 'none',
        currentRunId: 'run-1',
        assets: 100,
      });

      await act(async () => {
        finish(pipeline('run-1', PipelineState.PartialSuccess, 100));
      });

      expect(result.current.agents[0]).toMatchObject({
        status: 'success',
        currentRunId: 'run-1',
        assets: 100,
      });
    }
  );

  it.each([ProgressUpdateType.Processing, ProgressUpdateType.StepComplete])(
    'keeps the confirmed terminal status after a late %s update',
    async (updateType) => {
      mockGetIngestionPipelineByFqn.mockResolvedValue(
        pipeline('run-1', PipelineState.PartialSuccess, 100)
      );
      const { result } = renderAgentsHook([pipeline()]);
      await act(async () => {
        emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
      });
      act(() => {
        emit(updateType, 102, 'run-1', 99);
      });

      expect(result.current.agents[0]).toMatchObject({
        status: 'success',
        currentRunId: 'run-1',
        assets: 100,
      });
    }
  );

  it('ignores a pending terminal reply after same-run replacement discovery', async () => {
    let finish!: (value: IngestionPipeline) => void;
    mockGetIngestionPipelineByFqn.mockReturnValueOnce(
      new Promise<IngestionPipeline>((resolve) => {
        finish = resolve;
      })
    );
    const { result } = renderAgentsHook([pipeline()]);
    act(() => {
      emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
      emit(ProgressUpdateType.Discovery, 102, 'run-1', 0);
      emit(ProgressUpdateType.Processing, 103, 'run-1', 1);
    });
    await act(async () => {
      finish(pipeline('run-1', PipelineState.PartialSuccess, 100));
    });

    expect(result.current.agents[0]).toMatchObject({
      status: 'running',
      currentRunId: 'run-1',
      assets: 1,
      errors: 0,
    });
  });

  it('ignores a status reply after a different run starts', async () => {
    let resolve!: (value: IngestionPipeline) => void;
    mockGetIngestionPipelineByFqn.mockReturnValue(
      new Promise<IngestionPipeline>((done) => {
        resolve = done;
      })
    );
    const { result } = renderAgentsHook([pipeline()]);
    act(() => {
      emit(ProgressUpdateType.PipelineComplete, 100);
      emit(ProgressUpdateType.Processing, 101, 'run-2', 1);
    });
    await act(async () => {
      resolve(pipeline('run-1', PipelineState.PartialSuccess));
    });

    expect(result.current.agents[0]).toMatchObject({
      assets: 1,
      errors: 0,
      currentRunId: 'run-2',
      status: 'running',
    });

    act(() => {
      emit(ProgressUpdateType.Processing, 99, 'run-1', 99);
    });

    expect(result.current.agents[0].currentRunId).toBe('run-2');
  });

  it('accepts discovery from a slower runner and rejects superseded or older progress events', () => {
    const { result } = renderAgentsHook([pipeline()]);
    act(() => {
      emit(ProgressUpdateType.Processing, 99, 'run-1', 98);
      emit(ProgressUpdateType.Discovery, 80, 'run-2', 4);
      emit(ProgressUpdateType.Processing, 81, 'run-2', 5);
    });

    expect(result.current.agents[0]).toMatchObject({
      currentRunId: 'run-2',
      status: 'running',
      assets: 5,
    });

    act(() => {
      emit(ProgressUpdateType.Processing, 79, 'unknown', 99);
      emit(ProgressUpdateType.Processing, 100, 'run-1', 99);
      emit(ProgressUpdateType.Discovery, 101, 'run-1', 99);
    });

    expect(result.current.agents[0]).toMatchObject({
      currentRunId: 'run-2',
      assets: 5,
    });
  });

  it('rejects events for completed historical runs and a superseded persisted run', () => {
    const previous = pipeline('run-0', PipelineState.Success);
    const { result } = renderAgentsHook([
      {
        ...pipeline(),
        pipelineStatuses: [
          ...(pipeline().pipelineStatuses ?? []),
          ...(previous.pipelineStatuses ?? []),
        ],
      },
    ]);
    act(() => {
      emit(ProgressUpdateType.Discovery, 100, 'run-0', 99);
    });

    expect(result.current.agents[0].currentRunId).toBe('run-1');

    act(() => {
      emit(ProgressUpdateType.Discovery, 90, 'run-2', 4);
      emit(ProgressUpdateType.Discovery, 101, 'run-1', 99);
    });

    expect(result.current.agents[0]).toMatchObject({
      currentRunId: 'run-2',
      assets: 4,
    });
  });
});
