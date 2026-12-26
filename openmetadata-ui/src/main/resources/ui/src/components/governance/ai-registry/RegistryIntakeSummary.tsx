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
import {
  Box,
  Button,
  Card,
  Divider,
  Grid,
  Typography,
} from '@openmetadata/ui-core-components';
import type { TFunction } from 'i18next';
import { Fragment } from 'react';
import { useTranslation } from 'react-i18next';
import type {
  RegistryField,
  RegistryStep,
  RegistryValues,
} from './RegistryAssetForm.types';
import {
  registryFieldName,
  registrySummaryValue,
} from './RegistryAssetForm.utils';

function skillSource(values: RegistryValues, t: TFunction) {
  if (values.uploadMode) {
    return [t('label.uploaded'), values.uploadedPackageName]
      .filter(Boolean)
      .join(' · ');
  }
  if (values.source_type?.id !== 'Git') {
    return t('label.ai-registry');
  }
  const repo = registrySummaryValue(values.source_repo).trim();
  const path = registrySummaryValue(values.source_path).trim();
  const ref = registrySummaryValue(values.source_ref).trim();
  const location =
    repo && path
      ? `${repo.replace(/\/+$/, '')}/${path.replace(/^\/+/, '')}`
      : repo || path;

  return [location || t('label.skill-source-git'), ref]
    .filter(Boolean)
    .join(' @ ');
}

const fieldValue = (
  field: RegistryField,
  values: RegistryValues,
  t: TFunction
) => {
  const raw = values[registryFieldName(field)];
  if (field.path === 'source.type') {
    return skillSource(values, t);
  }
  if (typeof raw === 'boolean') {
    return t(raw ? 'label.yes' : 'label.no');
  }

  return registrySummaryValue(raw);
};

export default function RegistryIntakeSummary({
  steps,
  values,
  onEdit,
}: {
  steps: RegistryStep[];
  values: RegistryValues;
  onEdit: (step: number) => void;
}) {
  const { t } = useTranslation();

  return (
    <Card size="sm">
      {steps.map((step, index) => {
        const items = [...step.fields, ...(step.more?.fields ?? [])]
          .map((field) => [field, fieldValue(field, values, t)] as const)
          .filter(([field, value]) => value || field.required);

        return (
          <Fragment key={step.label}>
            {index > 0 && <Divider />}
            <Card.Content>
              <Box direction="col" gap={3}>
                <Box align="center" justify="between">
                  <Typography
                    as="h3"
                    className="not-prose tw:m-0"
                    size="text-sm"
                    weight="semibold">
                    {t(`label.${step.label}`)}
                  </Typography>
                  <Button
                    aria-label={`${t('label.edit')} ${t(
                      `label.${step.label}`
                    )}`}
                    color="link-color"
                    size="sm"
                    onPress={() => onEdit(index)}>
                    {t('label.edit')}
                  </Button>
                </Box>
                <Grid colGap="4" rowGap="3">
                  {items.map(([field, value]) => (
                    <Grid.Item className="tw:min-w-0" key={field.path} span={8}>
                      <Typography
                        as="span"
                        className="tw:block"
                        color="secondary"
                        size="text-xs">
                        {t(`label.${field.label}`)}
                      </Typography>
                      <Typography
                        as="span"
                        className="tw:block tw:break-words"
                        size="text-sm"
                        weight="medium">
                        {value || '—'}
                      </Typography>
                    </Grid.Item>
                  ))}
                </Grid>
              </Box>
            </Card.Content>
          </Fragment>
        );
      })}
    </Card>
  );
}
