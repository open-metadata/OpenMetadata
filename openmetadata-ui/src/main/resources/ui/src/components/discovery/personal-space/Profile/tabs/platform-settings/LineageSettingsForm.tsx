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

import type { FieldProp } from '@openmetadata/ui-core-components';
import {
  Box,
  FieldTypes,
  FormField,
  FormFields,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { useEffect, useMemo, useState } from 'react';
import { useForm } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import {
  LineageLayer,
  LineageSettings,
  PipelineViewMode,
} from '../../../../../../generated/configuration/lineageSettings';
import { SettingType } from '../../../../../../generated/settings/settings';
import { useApplicationStore } from '../../../../../../hooks/useApplicationStore';
import { useFormFieldDocs } from '../../../../../../hooks/useFormFieldDocs';
import { updateSettingsConfig } from '../../../../../../rest/settingConfigAPI';
import {
  ArchitectureLayerDraft,
  hasLayerDraftErrors,
  toArchitectureLayersSetting,
  toLayerDrafts,
} from '../../../../../../utils/Lineage/architectureLayerEditor.utils';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../../utils/ToastUtils';
import SomethingWentWrongPlaceholder from '../../../../../common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import ArchitectureLayersEditor from '../../../../../Settings/ArchitectureLayersEditor/ArchitectureLayersEditor';
import {
  fetchLineageSettings,
  LINEAGE_LAYER_LABELS,
  PIPELINE_VIEW_MODE_LABELS,
} from './LineageSettings';
import type { PlatformSettingsFormProps } from './PlatformSettings.types';
import { nonNegativeNumberRules } from './PlatformSettings.utils';
import SettingsFormLayout, {
  SettingsFormSection,
  SettingsSkeleton,
} from './SettingsFormLayout';
import { useSettingsFetch } from './useSettingsFetch';

interface SelectOption {
  id: string;
  label?: string;
}

interface LineageFormValues {
  upstreamDepth: string;
  downstreamDepth: string;
  lineageLayer: SelectOption | null;
  pipelineViewMode: SelectOption | null;
  architectureLayers: ArchitectureLayerDraft[];
}

const LineageSettingsForm = ({
  showHint,
  onNavigate,
}: PlatformSettingsFormProps) => {
  const { t } = useTranslation();
  const docs = useFormFieldDocs('LineageConfiguration');
  const setAppPreferences = useApplicationStore(
    (state) => state.setAppPreferences
  );
  const {
    data: config,
    isLoading,
    reload,
  } = useSettingsFetch(fetchLineageSettings);
  const [isSaving, setIsSaving] = useState(false);
  const form = useForm<LineageFormValues>({
    defaultValues: {
      upstreamDepth: '',
      downstreamDepth: '',
      lineageLayer: null,
      pipelineViewMode: null,
      architectureLayers: [],
    },
  });

  const layerOptions = useMemo(
    () =>
      Object.values(LineageLayer).map((id) => ({
        id,
        label: t(LINEAGE_LAYER_LABELS[id]),
      })),
    [t]
  );
  const viewModeOptions = useMemo(
    () =>
      Object.values(PipelineViewMode).map((id) => ({
        id,
        label: t(PIPELINE_VIEW_MODE_LABELS[id]),
      })),
    [t]
  );

  // Selects resolve their label from `items` by id, so the reset only needs
  // ids; keeping translated options out of the deps avoids re-resetting the
  // form whenever `t` changes identity.
  useEffect(() => {
    form.reset({
      upstreamDepth: config?.upstreamDepth?.toString() ?? '',
      downstreamDepth: config?.downstreamDepth?.toString() ?? '',
      lineageLayer: config?.lineageLayer ? { id: config.lineageLayer } : null,
      pipelineViewMode: config?.pipelineViewMode
        ? { id: config.pipelineViewMode }
        : null,
      architectureLayers: toLayerDrafts(config?.architectureLayers),
    });
  }, [config, form]);

  const fields = useMemo(() => {
    const depthField = (
      name: 'upstreamDepth' | 'downstreamDepth',
      labelKey: string,
      testId: string
    ): FieldProp => ({
      name,
      label: t(labelKey),
      type: FieldTypes.NUMBER,
      required: true,
      doc: docs[name],
      props: { 'data-testid': testId },
      rules: nonNegativeNumberRules(t, labelKey, true),
    });
    const selectField = (
      name: 'lineageLayer' | 'pipelineViewMode',
      labelKey: string,
      testId: string,
      items: SelectOption[]
    ): FieldProp => ({
      name,
      label: t(labelKey),
      type: FieldTypes.SELECT,
      doc: docs[name],
      props: { 'data-testid': testId, items },
    });

    return [
      depthField('upstreamDepth', 'label.upstream-depth', 'field-upstream'),
      depthField(
        'downstreamDepth',
        'label.downstream-depth',
        'field-downstream'
      ),
      selectField(
        'lineageLayer',
        'label.lineage-layer',
        'field-lineage-layer',
        layerOptions
      ),
      selectField(
        'pipelineViewMode',
        'label.pipeline-view-mode',
        'field-pipeline-view-mode',
        viewModeOptions
      ),
    ];
  }, [docs, layerOptions, t, viewModeOptions]);

  const backToView = () =>
    onNavigate({ type: 'page', page: 'lineage', isEditing: false });

  const handleSubmit = async (values: LineageFormValues) => {
    setIsSaving(true);
    try {
      // The settings PUT replaces the whole value, so send back the fields
      // this form does not edit (graphPerformanceConfig) or the save drops them.
      const { data } = await updateSettingsConfig({
        config_type: SettingType.LineageSettings,
        config_value: {
          ...config,
          upstreamDepth: Number(values.upstreamDepth),
          downstreamDepth: Number(values.downstreamDepth),
          lineageLayer: values.lineageLayer?.id as LineageLayer,
          pipelineViewMode: values.pipelineViewMode?.id as PipelineViewMode,
          architectureLayers: toArchitectureLayersSetting(
            values.architectureLayers
          ),
        },
      });
      showSuccessToast(
        t('server.update-entity-success', {
          entity: t('label.lineage-config'),
        })
      );
      setAppPreferences({
        lineageConfig: data.config_value as LineageSettings,
      });
      backToView();
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsSaving(false);
    }
  };

  if (isLoading) {
    return (
      <div className="tw:p-8 tw:pt-0">
        <SettingsSkeleton rows={4} />
      </div>
    );
  }

  // The settings PUT replaces the whole value, so saving a form that never
  // loaded the stored settings would wipe the ones it does not edit.
  if (!config) {
    return (
      <Box className="tw:relative tw:min-h-80">
        <SomethingWentWrongPlaceholder onReload={reload} />
      </Box>
    );
  }

  return (
    <SettingsFormLayout
      centered
      form={form}
      isSaving={isSaving}
      showHint={showHint}
      testId="lineage-config-form"
      onCancel={backToView}
      onSubmit={handleSubmit}>
      <SettingsFormSection title={t('label.lineage')}>
        <FormFields fields={fields} />
        <FormField
          control={form.control}
          name="architectureLayers"
          rules={{
            validate: (drafts) =>
              !hasLayerDraftErrors(drafts) ||
              t('message.architecture-layers-invalid'),
          }}>
          {({ field, fieldState }) => (
            <ArchitectureLayersEditor
              error={fieldState.error?.message}
              showErrors={fieldState.invalid}
              value={field.value}
              onChange={field.onChange}
            />
          )}
        </FormField>
      </SettingsFormSection>
    </SettingsFormLayout>
  );
};

export default LineageSettingsForm;
