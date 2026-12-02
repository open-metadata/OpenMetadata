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
import { Box, Typography } from '@openmetadata/ui-core-components';
import { useEffect } from 'react';
import { useTranslation } from 'react-i18next';
import { DetailPageWidgetKeys } from '../../../enums/CustomizeDetailPage.enum';
import { Pipeline } from '../../../generated/entity/data/pipeline';
import WidgetCard from '../../common/WidgetCard/WidgetCard';
import { useGenericContext } from '../../Customization/GenericProvider/GenericContext';

export const PipelineCodeLocation = () => {
  const { data, filterWidgets } = useGenericContext<Pipeline>();
  const { t } = useTranslation();

  const fields = [
    {
      key: 'location',
      label: t('label.location'),
      value: data?.pipelineLocation,
    },
    {
      key: 'bundle',
      label: t('label.dag-bundle'),
      value: data?.airflowDetails?.bundleName,
    },
    {
      key: 'bundle-version',
      label: t('label.bundle-version'),
      value: data?.airflowDetails?.bundleVersion,
    },
    {
      key: 'relative-path',
      label: t('label.relative-path'),
      value: data?.airflowDetails?.relativeFileloc,
    },
  ].filter((field) => Boolean(field.value));

  const isEmpty = fields.length === 0;

  useEffect(() => {
    if (isEmpty) {
      filterWidgets?.([DetailPageWidgetKeys.PIPELINE_CODE_LOCATION]);
    }
  }, [isEmpty, filterWidgets]);

  if (isEmpty) {
    return null;
  }

  return (
    <WidgetCard
      dataTestId="pipeline-code-location"
      title={t('label.code-location')}>
      <Box direction="col" gap={3}>
        {fields.map(({ key, label, value }) => (
          <Box
            data-testid={`code-location-${key}`}
            direction="col"
            gap={1}
            key={key}>
            <Typography color="secondary" size="text-xs">
              {label}
            </Typography>
            <Typography className="tw:break-all tw:font-mono" size="text-sm">
              {value}
            </Typography>
          </Box>
        ))}
      </Box>
    </WidgetCard>
  );
};
