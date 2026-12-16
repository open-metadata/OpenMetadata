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
    processed = 98
  ): IngestionPipeline => ({
    ...buildPipeline('classification'),
    pipelineType: PipelineType.AutoClassification,
    pipelineStatuses: [
      {
        runId,
        pipelineState: state,
        status: [
          {
            name: 'Source',
            records: 102,
            progress: { Table: { processed, total: 100 } },
          },
          { name: 'Sampler', records: 100, errors: 2 },
        ],
      },
    ],
  });
  const emit = (
    type: ProgressUpdateType,
    timestamp: number,
    runId = 'run-1',
    assets = 98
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
          globalCounters: [{ entityType: 'Table', done: assets, total: 100 }],
        }
      )
    );

  beforeEach(() => jest.clearAllMocks());

  it('restores same-run discovery once, retaining newer live counts', async () => {
    let resolve!: (value: IngestionPipeline) => void;
    mockGetIngestionPipelineByFqn.mockReturnValue(
      new Promise<IngestionPipeline>((done) => {
        resolve = done;
      })
    );
    const { result } = renderAgentsHook([pipeline()]);
    act(() => {
      emit(ProgressUpdateType.Discovery, 100);
      emit(ProgressUpdateType.Discovery, 100);
      emit(ProgressUpdateType.Processing, 101, 'run-1', 99);
    });
    await act(async () => {
      resolve(pipeline());
    });

    expect(mockGetIngestionPipelineByFqn).toHaveBeenCalledTimes(1);
    expect(result.current.agents[0]).toMatchObject({
      assets: 99,
      errors: 2,
      status: 'running',
    });
  });

  it('uses discovery status only for errors and warnings, retaining SSE progress', async () => {
    const stale = pipeline('run-1', PipelineState.Running, 100);
    const sampler = stale.pipelineStatuses?.[0].status?.[1];
    if (sampler) {
      sampler.warnings = 3;
    }
    mockGetIngestionPipelineByFqn.mockResolvedValue(stale);
    const { result } = renderAgentsHook([
      pipeline('run-1', PipelineState.Running, 0),
    ]);
    await act(async () => {
      emit(ProgressUpdateType.Discovery, 100, 'run-1', 40);
    });

    expect(result.current.agents[0]).toMatchObject({
      assets: 40,
      target: 100,
      pct: 40,
      errors: 2,
      warnings: 3,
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
      status: 'partial',
    });
    expect(result.current.agents[1].status).toBe('running');
  });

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

  it('uses one terminal read and preserves counts without inferring a verdict', async () => {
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
    expect(result.current.agents[0]).toMatchObject({
      status: 'none',
      assets: 100,
      errors: 2,
    });
    expect(result.current.agents[1].status).toBe('running');
  });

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
    mockGetIngestionPipelineByFqn.mockRejectedValue(new Error('unavailable'));
    const { result } = renderAgentsHook([pipeline()]);
    await act(async () => {
      emit(ProgressUpdateType.Error, 101, 'run-1', 99);
    });

    expect(result.current.agents[0]).toMatchObject({
      status: 'failed',
      assets: 99,
      errors: 2,
    });
    expect(mockGetIngestionPipelineByFqn).toHaveBeenCalledTimes(1);
  });

  it('does not use a different run status as confirmation', async () => {
    mockGetIngestionPipelineByFqn.mockResolvedValue(
      pipeline('run-0', PipelineState.Successful)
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

  it('keeps restored counts on reconnect and parent refresh', async () => {
    mockGetIngestionPipelineByFqn.mockResolvedValue(pipeline());
    const { result, rerender } = renderAgentsHook([pipeline()]);
    await act(async () => {
      emit(ProgressUpdateType.Discovery, 100);
    });
    act(() => {
      emit(ProgressUpdateType.Processing, 101, 'run-1', 99);
    });
    rerender({ pipelines: [pipeline('run-1', PipelineState.Running, 0)] });

    expect(result.current.agents[0]).toMatchObject({
      assets: 99,
      errors: 2,
      currentRunId: 'run-1',
    });

    await act(async () => {
      emit(ProgressUpdateType.Discovery, 102);
    });

    expect(result.current.agents[0].assets).toBe(99);
  });

  it('ignores a discovery reply between completion and its status response', async () => {
    let resolveDiscovery!: (value: IngestionPipeline) => void;
    let resolveTerminal!: (value: IngestionPipeline) => void;
    mockGetIngestionPipelineByFqn
      .mockReturnValueOnce(
        new Promise<IngestionPipeline>((done) => {
          resolveDiscovery = done;
        })
      )
      .mockReturnValueOnce(
        new Promise<IngestionPipeline>((done) => {
          resolveTerminal = done;
        })
      );
    const { result, rerender } = renderAgentsHook([pipeline()]);
    act(() => {
      emit(ProgressUpdateType.Discovery, 100);
      emit(ProgressUpdateType.PipelineComplete, 101, 'run-1', 100);
    });
    await act(async () => {
      resolveDiscovery(pipeline());
    });
    await act(async () => {
      resolveTerminal(pipeline('run-1', PipelineState.PartialSuccess, 100));
    });
    rerender({
      pipelines: [pipeline('run-1', PipelineState.PartialSuccess, 100)],
    });

    expect(result.current.agents[0]).toMatchObject({
      status: 'partial',
      assets: 100,
    });
  });

  it('does not apply a discovery reply after terminal reconciliation', async () => {
    let resolve!: (value: IngestionPipeline) => void;
    mockGetIngestionPipelineByFqn.mockReturnValueOnce(
      new Promise<IngestionPipeline>((done) => {
        resolve = done;
      })
    );
    mockGetIngestionPipelineByFqn.mockResolvedValueOnce(
      pipeline('run-1', PipelineState.Failed, 100)
    );
    const { result } = renderAgentsHook([pipeline()]);
    await act(async () => {
      emit(ProgressUpdateType.Discovery, 100);
      emit(ProgressUpdateType.Error, 101, 'run-1', 100);
    });
    await act(async () => {
      resolve(pipeline());
    });

    expect(result.current.agents[0]).toMatchObject({
      status: 'failed',
      assets: 100,
      errors: 2,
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
      emit(ProgressUpdateType.Discovery, 100);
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
});
