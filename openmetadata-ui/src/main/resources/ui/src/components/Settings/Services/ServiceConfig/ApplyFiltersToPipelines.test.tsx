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
import { fireEvent, render, screen } from '@testing-library/react';
import {
  IngestionPipeline,
  PipelineType,
} from '../../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import ApplyFiltersToPipelines from './ApplyFiltersToPipelines';

const pipelines = [
  {
    id: 'metadata-id',
    name: 'metadata_pipeline',
    displayName: 'Metadata pipeline',
    pipelineType: PipelineType.Metadata,
  },
  {
    id: 'profiler-id',
    name: 'profiler_pipeline',
    displayName: 'Profiler pipeline',
    pipelineType: PipelineType.Profiler,
  },
] as IngestionPipeline[];

const renderComponent = (
  props: Partial<Parameters<typeof ApplyFiltersToPipelines>[0]> = {}
) => {
  const onEnabledChange = jest.fn();
  const onSelectedPipelineIdsChange = jest.fn();

  render(
    <ApplyFiltersToPipelines
      isEnabled={false}
      pipelines={pipelines}
      selectedPipelineIds={[]}
      onEnabledChange={onEnabledChange}
      onSelectedPipelineIdsChange={onSelectedPipelineIdsChange}
      {...props}
    />
  );

  return { onEnabledChange, onSelectedPipelineIdsChange };
};

describe('ApplyFiltersToPipelines', () => {
  it('should render nothing when there is no pipeline to update', () => {
    renderComponent({ pipelines: [] });

    expect(
      screen.queryByTestId('apply-filters-to-pipelines')
    ).not.toBeInTheDocument();
  });

  it('should start unchecked with no pipeline listed', () => {
    const { onEnabledChange } = renderComponent();

    const optIn = screen.getByRole('checkbox', {
      name: /label.apply-filters-to-ingestion-pipeline-plural/,
    });

    expect(optIn).not.toBeChecked();
    expect(screen.queryByText('Metadata pipeline')).not.toBeInTheDocument();

    fireEvent.click(optIn);

    expect(onEnabledChange).toHaveBeenCalledWith(true);
  });

  it('should list every pipeline with none preselected once opted in', () => {
    renderComponent({ isEnabled: true });

    expect(
      screen.getByRole('group', { name: /label.select-entity/ })
    ).toBeInTheDocument();

    expect(
      screen.getByRole('checkbox', { name: /Metadata pipeline/ })
    ).not.toBeChecked();
    expect(
      screen.getByRole('checkbox', { name: /Profiler pipeline/ })
    ).not.toBeChecked();
  });

  it('should add and remove a pipeline from the selection', () => {
    const { onSelectedPipelineIdsChange } = renderComponent({
      isEnabled: true,
      selectedPipelineIds: ['profiler-id'],
    });

    fireEvent.click(
      screen.getByRole('checkbox', { name: /Metadata pipeline/ })
    );

    expect(onSelectedPipelineIdsChange).toHaveBeenLastCalledWith([
      'profiler-id',
      'metadata-id',
    ]);

    fireEvent.click(
      screen.getByRole('checkbox', { name: /Profiler pipeline/ })
    );

    expect(onSelectedPipelineIdsChange).toHaveBeenLastCalledWith([]);
  });
});
