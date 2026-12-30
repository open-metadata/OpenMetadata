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
  RadioButton,
  RadioGroup,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { useEffect, useState } from 'react';
import { useForm } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import { DefaultAppMode } from '../../../../../../generated/api/configuration/appConfiguration';
import { SettingType } from '../../../../../../generated/settings/settings';
import {
  getAppConfiguration,
  patchAppConfiguration,
} from '../../../../../../rest/settingConfigAPI';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../../utils/ToastUtils';
import {
  ClassicDeprecatedLabel,
  ClassicDeprecationHint,
} from '../../../../../AppModeSwitcher/ClassicDeprecationNotice';
import SomethingWentWrongPlaceholder from '../../../../../common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import SettingsSourceBanner from '../../../../../platform/settings/SettingsSourceBanner/SettingsSourceBanner';
import { APP_MODE_OPTIONS, NO_DEFAULT_VALUE } from './AppModeSettings';
import { APP_MODE_FIELDS } from './PlatformSettings.constants';
import type { PlatformSettingsFormProps } from './PlatformSettings.types';
import SettingsFormLayout, {
  SettingsFormSection,
  SettingsSkeleton,
} from './SettingsFormLayout';
import { useDeploymentManagedFields } from './useDeploymentManagedFields';
import { useSettingsFetch } from './useSettingsFetch';

interface AppModeFormValues {
  defaultAppMode: string;
}

const AppModeSettingsForm = ({
  showHint,
  onNavigate,
}: PlatformSettingsFormProps) => {
  const { t } = useTranslation();
  const pageTitle = t('label.default-app-mode');
  const {
    data: config,
    isLoading,
    isFetchFailed,
    reload,
  } = useSettingsFetch(getAppConfiguration);
  const {
    sources,
    refetch: refetchSources,
    isFullyManaged,
  } = useDeploymentManagedFields(SettingType.AppConfiguration, APP_MODE_FIELDS);
  const [isSaving, setIsSaving] = useState(false);
  const form = useForm<AppModeFormValues>({
    defaultValues: { defaultAppMode: NO_DEFAULT_VALUE },
  });

  useEffect(() => {
    form.reset({ defaultAppMode: config?.defaultAppMode ?? NO_DEFAULT_VALUE });
  }, [config, form]);

  const backToView = () =>
    onNavigate({ type: 'page', page: 'app-mode', isEditing: false });

  const handleSubmit = async ({ defaultAppMode }: AppModeFormValues) => {
    setIsSaving(true);
    try {
      await patchAppConfiguration({
        defaultAppMode:
          defaultAppMode === NO_DEFAULT_VALUE
            ? null
            : (defaultAppMode as DefaultAppMode),
      });
      showSuccessToast(
        t('server.entity-updated-success', { entity: pageTitle })
      );
      backToView();
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsSaving(false);
    }
  };

  if (isFetchFailed) {
    return (
      <Box className="tw:relative tw:min-h-80">
        <SomethingWentWrongPlaceholder onReload={reload} />
      </Box>
    );
  }

  if (isLoading) {
    return (
      <div className="tw:p-8 tw:pt-0">
        <SettingsSkeleton rows={3} />
      </div>
    );
  }

  return (
    <SettingsFormLayout
      form={form}
      isSaveDisabled={isFullyManaged || !form.formState.isDirty}
      isSaving={isSaving}
      showHint={showHint}
      testId="app-mode-form"
      onCancel={backToView}
      onSubmit={handleSubmit}>
      <SettingsSourceBanner
        sources={sources}
        onAdopted={reload}
        onRefetch={refetchSources}
      />
      <SettingsFormSection title={pageTitle}>
        <FormField control={form.control} name="defaultAppMode">
          {({ field }) => (
            <RadioGroup
              aria-label={pageTitle}
              data-testid="app-mode-radio-group"
              isDisabled={isFullyManaged}
              value={field.value}
              onChange={field.onChange}>
              {APP_MODE_OPTIONS.map((option) => (
                <RadioButton
                  data-testid={`app-mode-option-${option.value}`}
                  hint={
                    option.value === DefaultAppMode.Classic ? (
                      <ClassicDeprecationHint />
                    ) : undefined
                  }
                  key={option.value}
                  label={
                    option.value === DefaultAppMode.Classic ? (
                      <ClassicDeprecatedLabel label={t(option.labelKey)} />
                    ) : (
                      t(option.labelKey)
                    )
                  }
                  value={option.value}
                />
              ))}
            </RadioGroup>
          )}
        </FormField>
      </SettingsFormSection>
    </SettingsFormLayout>
  );
};

export default AppModeSettingsForm;
