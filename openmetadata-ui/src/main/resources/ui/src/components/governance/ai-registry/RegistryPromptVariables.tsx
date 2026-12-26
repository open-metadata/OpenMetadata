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
  Card,
  Checkbox,
  Divider,
  FormItemLabel,
  Grid,
  Input,
  Typography,
} from '@openmetadata/ui-core-components';
import { Fragment, useEffect } from 'react';
import { useWatch, type UseFormReturn } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import type { TemplateVariable } from '../../../generated/entity/ai/promptTemplate';
import type { RegistryValues } from './RegistryAssetForm.types';
import { syncPromptVariables } from './RegistryAssetForm.utils';

const COLUMNS = [
  { label: 'name', span: 6 },
  { label: 'description', span: 9 },
  { label: 'required', span: 3 },
  { label: 'default', span: 6 },
];

export default function RegistryPromptVariables({
  disabled,
  form: { control, getValues, setValue },
}: {
  disabled: boolean;
  form: UseFormReturn<RegistryValues>;
}) {
  const { t } = useTranslation();
  const content = useWatch({ control, name: 'templateContent' });
  const variables = (useWatch({ control, name: 'variables' }) ??
    []) as TemplateVariable[];

  useEffect(() => {
    const current = (getValues('variables') ?? []) as TemplateVariable[];
    const next = syncPromptVariables(content, current);
    if (next !== current) {
      setValue('variables', next);
    }
  }, [content, getValues, setValue]);

  const update = (index: number, change: Partial<TemplateVariable>) =>
    setValue(
      'variables',
      variables.map((item, at) =>
        at === index ? { ...item, ...change } : item
      ),
      { shouldDirty: true }
    );

  return (
    <Box className="tw:gap-1.5" direction="col">
      <FormItemLabel label={t('label.variables-in-this-prompt')} />
      {variables.length ? (
        <Card size="sm">
          <Card.Content>
            <Grid colGap="3" rowGap="2">
              {COLUMNS.map(({ label, span }) => (
                <Grid.Item key={label} span={span}>
                  <Typography color="secondary" size="text-xs" weight="medium">
                    {t(`label.${label}`)}
                  </Typography>
                </Grid.Item>
              ))}
              {variables.map((variable, index) => (
                <Fragment key={variable.name}>
                  <Grid.Item span={24}>
                    <Divider />
                  </Grid.Item>
                  <Grid.Item className="tw:self-center" span={6}>
                    <Typography
                      ellipsis
                      className="tw:font-mono"
                      size="text-sm">
                      {variable.name}
                    </Typography>
                  </Grid.Item>
                  <Grid.Item span={9}>
                    <Input
                      aria-label={`${variable.name} ${t('label.description')}`}
                      isDisabled={disabled}
                      placeholder={t('label.what-it-is')}
                      size="sm"
                      value={variable.description ?? ''}
                      onChange={(description) => update(index, { description })}
                    />
                  </Grid.Item>
                  <Grid.Item className="tw:self-center" span={3}>
                    <Checkbox
                      aria-label={`${variable.name} ${t('label.required')}`}
                      isDisabled={disabled}
                      isSelected={Boolean(variable.required)}
                      onChange={(required) => update(index, { required })}
                    />
                  </Grid.Item>
                  <Grid.Item span={6}>
                    <Input
                      aria-label={`${variable.name} ${t('label.default')}`}
                      isDisabled={disabled}
                      placeholder={t('label.none')}
                      size="sm"
                      value={variable.defaultValue ?? ''}
                      onChange={(defaultValue) =>
                        update(index, { defaultValue })
                      }
                    />
                  </Grid.Item>
                </Fragment>
              ))}
            </Grid>
          </Card.Content>
        </Card>
      ) : (
        <Typography color="secondary" size="text-sm">
          {t('message.registry-variables-hint', {
            example: '{{customer_name}}',
          })}
        </Typography>
      )}
    </Box>
  );
}
