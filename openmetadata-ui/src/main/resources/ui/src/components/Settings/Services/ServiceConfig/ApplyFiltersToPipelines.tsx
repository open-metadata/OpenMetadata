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
import { Box, Checkbox, Typography } from '@openmetadata/ui-core-components';
import { isEmpty } from 'lodash';
import { useTranslation } from 'react-i18next';
import { PIPELINE_TYPE_LOCALIZATION } from '../../../../constants/Ingestions.constant';
import { IngestionPipeline } from '../../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { getEntityName } from '../../../../utils/EntityNameUtils';

export interface ApplyFiltersToPipelinesProps {
  pipelines: IngestionPipeline[];
  isEnabled: boolean;
  selectedPipelineIds: string[];
  onEnabledChange: (isEnabled: boolean) => void;
  onSelectedPipelineIdsChange: (pipelineIds: string[]) => void;
}

/**
 * Opt-in to copy the connection's filters onto existing ingestion pipelines.
 * Off by default and with no pipeline preselected: a pipeline's filters change
 * only when the user picks it here
 * (ADR:2026-12-16-connection-filters-reach-pipelines-only-by-opt-in).
 */
function ApplyFiltersToPipelines({
  pipelines,
  isEnabled,
  selectedPipelineIds,
  onEnabledChange,
  onSelectedPipelineIdsChange,
}: Readonly<ApplyFiltersToPipelinesProps>) {
  const { t } = useTranslation();

  const handlePipelineChange = (pipelineId: string, isSelected: boolean) =>
    onSelectedPipelineIdsChange(
      isSelected
        ? [...selectedPipelineIds, pipelineId]
        : selectedPipelineIds.filter((id) => id !== pipelineId)
    );

  if (isEmpty(pipelines)) {
    return null;
  }

  return (
    <Box
      className="tw:mt-6"
      data-testid="apply-filters-to-pipelines"
      direction="col"
      gap={3}>
      <Checkbox
        data-testid="apply-filters-to-pipelines-checkbox"
        hint={t('message.apply-filters-to-ingestion-pipeline-plural')}
        isSelected={isEnabled}
        label={t('label.apply-filters-to-ingestion-pipeline-plural')}
        onChange={onEnabledChange}
      />
      {isEnabled && (
        <fieldset className="tw:pl-6">
          {/* A native legend, as the fieldset's direct child, names the group. */}
          <legend className="tw:mb-2">
            <Typography color="secondary" size="text-sm" weight="medium">
              {t('label.select-entity', { entity: t('label.pipeline-plural') })}
            </Typography>
          </legend>
          <Box direction="col" gap={2}>
            {pipelines.map((pipeline) => (
              <Checkbox
                data-testid={`apply-filters-pipeline-${pipeline.name}`}
                hint={t(
                  `label.${
                    PIPELINE_TYPE_LOCALIZATION[
                      pipeline.pipelineType as keyof typeof PIPELINE_TYPE_LOCALIZATION
                    ]
                  }`
                )}
                isSelected={selectedPipelineIds.includes(pipeline.id ?? '')}
                key={pipeline.id}
                label={getEntityName(pipeline)}
                onChange={(isSelected) =>
                  handlePipelineChange(pipeline.id ?? '', isSelected)
                }
              />
            ))}
          </Box>
        </fieldset>
      )}
    </Box>
  );
}

export default ApplyFiltersToPipelines;
