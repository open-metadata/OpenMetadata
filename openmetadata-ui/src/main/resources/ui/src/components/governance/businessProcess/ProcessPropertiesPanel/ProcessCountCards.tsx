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

import { Typography } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { ProcessCounts } from './ProcessPropertiesPanel.types';

/** The process's steps, lanes and linked data assets, one card each. */
const ProcessCountCards = ({ counts }: { counts: ProcessCounts }) => {
  const { t } = useTranslation();
  const stats = [
    { label: t('label.step-plural'), value: counts.steps, testId: 'steps' },
    { label: t('label.lane-plural'), value: counts.lanes, testId: 'lanes' },
    {
      label: t('label.bpmn-data-assets'),
      value: counts.dataAssets,
      testId: 'data-assets',
    },
  ];

  return (
    <div
      className="tw:grid tw:grid-cols-3 tw:gap-2"
      data-testid="process-counts">
      {stats.map(({ label, value, testId }) => (
        <div
          className="tw:flex tw:flex-col tw:gap-0.5 tw:rounded-lg tw:border tw:border-secondary tw:p-2.5"
          data-testid={`process-count-${testId}`}
          key={testId}>
          <Typography
            className="tw:leading-[normal] tw:tabular-nums"
            size="text-lg"
            weight="semibold">
            {value}
          </Typography>
          <Typography
            className="tw:leading-[normal]"
            color="secondary"
            size="text-xs">
            {label}
          </Typography>
        </div>
      ))}
    </div>
  );
};

export default ProcessCountCards;
