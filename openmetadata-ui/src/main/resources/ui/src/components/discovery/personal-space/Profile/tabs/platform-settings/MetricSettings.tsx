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
  FormField,
  Select,
  TextArea,
} from '@openmetadata/ui-core-components';
import type { AxiosError } from 'axios';
import { useState } from 'react';
import { useForm, useWatch } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { GlobalSettingsMenuCategory } from '../../../../../../constants/GlobalSettings.constants';
import {
  MetricGranularity,
  MetricSettings as Settings,
  MetricType,
} from '../../../../../../generated/api/configuration/appConfiguration';
import { UnitOfMeasurement } from '../../../../../../generated/entity/data/metric';
import { useApplicationStore } from '../../../../../../hooks/useApplicationStore';
import {
  getAppConfiguration,
  patchAppConfiguration,
} from '../../../../../../rest/settingConfigAPI';
import {
  getMetricDefaults,
  getUnitOptions,
  getUnitChoices,
  metricOption,
} from '../../../../../../utils/MetricEntityUtils/MetricSettingsUtils';
import { getSettingPath } from '../../../../../../utils/RouterUtils';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../../utils/ToastUtils';
import SomethingWentWrongPlaceholder from '../../../../../common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import SettingsSection, { ReadOnlyRow } from '../../components/SettingsSection';
import type {
  PlatformSettingsFormProps,
  PlatformSettingsPageProps,
} from './PlatformSettings.types';
import SettingsFormLayout, {
  SettingsFormSection,
  SettingsSkeleton,
} from './SettingsFormLayout';
import SettingValue from './SettingValue';
import { useEditHeaderAction } from './useEditHeaderAction';
import { useSettingsFetch } from './useSettingsFetch';

export const MetricSettings = (props: PlatformSettingsPageProps) => {
  const { t } = useTranslation();
  const { data, isLoading, isFetchFailed, reload } =
    useSettingsFetch(getAppConfiguration);
  useEditHeaderAction('metrics', isLoading, props, undefined, !isFetchFailed);
  if (isFetchFailed) {
    return <SomethingWentWrongPlaceholder onReload={reload} />;
  }
  if (isLoading) {
    return <SettingsSkeleton />;
  }
  const settings = data?.metricSettings;
  const defaults = getMetricDefaults(t, settings);

  return (
    <SettingsSection testId="metric-settings" title={t('label.metric-plural')}>
      <ReadOnlyRow title={t('label.unit-of-measurement')}>
        <SettingValue
          value={getUnitOptions(t, settings?.customUnits)
            .map((option) => option.label)
            .join(', ')}
        />
      </ReadOnlyRow>
      <ReadOnlyRow
        title={t('label.set-default-entity', {
          entity: t('label.unit-of-measurement'),
        })}>
        <SettingValue value={defaults.unitOfMeasurement?.label} />
      </ReadOnlyRow>
      <ReadOnlyRow
        title={t('label.set-default-entity', {
          entity: t('label.metric-type'),
        })}>
        <SettingValue value={defaults.metricType?.label} />
      </ReadOnlyRow>
      <ReadOnlyRow
        title={t('label.set-default-entity', {
          entity: t('label.granularity'),
        })}>
        <SettingValue value={defaults.granularity?.label} />
      </ReadOnlyRow>
    </SettingsSection>
  );
};

type FormValues = Omit<Settings, 'customUnits'> & { units: string };

const MetricEditor = ({
  settings,
  onClose,
  showHint,
}: {
  settings?: Settings;
  onClose: () => void;
  showHint: boolean;
}) => {
  const { t } = useTranslation();
  const [isSaving, setIsSaving] = useState(false);
  const form = useForm<FormValues>({
    defaultValues: {
      units: settings?.customUnits?.join('\n') ?? '',
      defaultUnit: settings?.defaultUnit,
      defaultType: settings?.defaultType,
      defaultGranularity: settings?.defaultGranularity,
    },
  });
  const [text, defaultUnit] = useWatch({
    control: form.control,
    name: ['units', 'defaultUnit'],
  });
  const customUnits = text
    .split('\n')
    .map((line) => line.trim())
    .filter(Boolean);
  const { options, duplicate } = getUnitChoices(t, customUnits);
  const units = options.filter(
    (option) => option.value !== UnitOfMeasurement.Other
  );
  const missingDefault = Boolean(
    defaultUnit && !units.some((option) => option.value === defaultUnit)
  );
  const fields = [
    {
      name: 'defaultUnit',
      label: t('label.unit-of-measurement'),
      options: units,
    },
    {
      name: 'defaultType',
      label: t('label.metric-type'),
      options: Object.values(MetricType).map((value) => metricOption(t, value)),
    },
    {
      name: 'defaultGranularity',
      label: t('label.granularity'),
      options: Object.values(MetricGranularity).map((value) =>
        metricOption(t, value)
      ),
    },
  ] as const;

  const handleSubmit = async ({
    defaultType,
    defaultGranularity,
  }: FormValues) => {
    if (duplicate) {
      return;
    }
    const metricSettings: Settings = {
      customUnits,
      defaultType,
      defaultGranularity,
      defaultUnit: missingDefault ? undefined : defaultUnit,
    };
    setIsSaving(true);
    try {
      await patchAppConfiguration({ metricSettings });
      useApplicationStore.getState().setAppPreferences({ metricSettings });
      showSuccessToast(
        t('server.entity-updated-success', { entity: t('label.metric-plural') })
      );
      onClose();
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsSaving(false);
    }
  };

  return (
    <SettingsFormLayout
      form={form}
      isSaveDisabled={!form.formState.isDirty || Boolean(duplicate)}
      isSaving={isSaving}
      showHint={showHint}
      testId="metric-settings-form"
      onCancel={onClose}
      onSubmit={handleSubmit}>
      <SettingsFormSection title={t('label.metric-plural')}>
        <Box className="tw:md:col-span-2" direction="col">
          <FormField control={form.control} name="units">
            {({ field }) => (
              <TextArea
                hint={
                  duplicate
                    ? t('message.entity-already-exists', { entity: duplicate })
                    : t('message.metric-settings-description')
                }
                isDisabled={isSaving}
                isInvalid={Boolean(duplicate)}
                label={t('label.custom-metric-units')}
                rows={4}
                value={field.value}
                onChange={field.onChange}
              />
            )}
          </FormField>
        </Box>
        {fields.map(({ name, label, options }) => (
          <FormField control={form.control} key={name} name={name}>
            {({ field }) => (
              <Select
                data-testid={name}
                isDisabled={isSaving}
                label={t('label.set-default-entity', { entity: label })}
                selectedKey={
                  name === 'defaultUnit' && missingDefault
                    ? ''
                    : field.value ?? ''
                }
                onSelectionChange={(key) => field.onChange(key || undefined)}>
                <Select.Item id="" label={t('label.none')} />
                {options.map(({ value, label: optionLabel }) => (
                  <Select.Item id={value} key={value} label={optionLabel} />
                ))}
              </Select>
            )}
          </FormField>
        ))}
      </SettingsFormSection>
    </SettingsFormLayout>
  );
};

export const MetricSettingsForm = ({
  onNavigate,
  showHint,
}: PlatformSettingsFormProps) => {
  const { data, isLoading, isFetchFailed, reload } =
    useSettingsFetch(getAppConfiguration);
  if (isFetchFailed) {
    return <SomethingWentWrongPlaceholder onReload={reload} />;
  }
  if (isLoading) {
    return <SettingsSkeleton />;
  }

  return (
    <MetricEditor
      settings={data?.metricSettings}
      showHint={showHint}
      onClose={() =>
        onNavigate({ type: 'page', page: 'metrics', isEditing: false })
      }
    />
  );
};

const MetricSettingsPage = () => {
  const navigate = useNavigate();

  return (
    <MetricSettingsForm
      showHint={false}
      onNavigate={() =>
        navigate(getSettingPath(GlobalSettingsMenuCategory.PREFERENCES))
      }
    />
  );
};

export default MetricSettingsPage;
