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
import { Box, ButtonUtility } from '@openmetadata/ui-core-components';
import { RefreshCw01 } from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { Health } from '../../../generated/api/data/metricObservability';
import { MetricHealthState } from '../../../hooks/useMetricObservabilitySummaries';
import MetricHealthPill from '../MetricObservability/MetricHealthPill';

export interface MetricListHealthProps {
  metricId: string;
  healthState?: MetricHealthState;
}

const MetricListHealth: FC<MetricListHealthProps> = ({
  metricId,
  healthState,
}) => {
  const { t } = useTranslation();
  const isLoading = healthState?.isLoading ?? true;
  const observability = healthState?.observability;

  return (
    <span
      aria-busy={isLoading}
      aria-label={t('label.health')}
      data-testid={`metric-health-slot-${metricId}`}
      role="group">
      {healthState?.hasError ? (
        <Box align="center" gap={2}>
          <MetricHealthPill health={Health.Unknown} />
          <ButtonUtility
            data-testid={`retry-metric-health-${metricId}`}
            icon={RefreshCw01}
            size="sm"
            tooltip={t('label.try-again')}
            onClick={healthState.retry}
          />
        </Box>
      ) : (
        <MetricHealthPill
          health={observability?.health ?? Health.Unknown}
          isLoading={isLoading}
          score={observability?.score}
        />
      )}
    </span>
  );
};

export default MetricListHealth;
