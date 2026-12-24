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
  Alert,
  Box,
  Button,
  FieldProp,
  FieldPropsMap,
  FieldTypes,
  getField,
  HookForm,
} from '@openmetadata/ui-core-components';
import { useMemo } from 'react';
import { Control, useWatch } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import { ENTITY_NAME_REGEX } from '../../../constants/regex.constants';
import {
  Language,
  MetricGranularity,
  MetricType,
  UnitOfMeasurement,
} from '../../../generated/api/data/createMetric';
import {
  getMetricEnumLabel,
  getMetricLanguageLabel,
} from '../../../utils/MetricEntityUtils/MetricDisplayUtils';
import Loader from '../../common/Loader/Loader';
import { DomainFormValues } from '../../Domain/AddDomainForm/AddDomainForm.interface';
import AddDomainFormExtensionFields from '../../Domain/AddDomainForm/AddDomainFormExtensionFields';
import {
  getPickerFieldProps,
  useDomainOptions,
  useUserTeamOptions,
} from '../../Glossary/hooks/useEntityReferenceOptions';
import {
  AddMetricFormProps,
  MetricFormSelectItem,
  MetricFormValues,
} from './AddMetricForm.types';
import { useMetricOptions } from './useMetricOptions';

export const METRIC_FORM_DEFAULTS: MetricFormValues = {
  extensionFormValues: {},
  name: '',
  displayName: '',
  description: '',
  metricType: null,
  granularity: null,
  unitOfMeasurement: null,
  customUnitOfMeasurement: '',
  language: { id: Language.SQL, label: Language.SQL, value: Language.SQL },
  code: '',
  parentMetric: null,
  owners: [],
  reviewers: [],
  domains: [],
  relatedMetrics: [],
};

const AddMetricForm = ({
  form,
  intake,
  parentMetricFqn,
  onSubmit,
}: AddMetricFormProps) => {
  const { t } = useTranslation();
  const applyIntakeRequired = (field: FieldProp): FieldProp => {
    const required = intake.requiredNativeFields.get(field.name);

    return required
      ? {
          ...field,
          required: true,
          rules: {
            ...field.rules,
            required:
              required.errorMessage ||
              t('label.field-required', { field: required.fieldLabel }),
          },
        }
      : field;
  };
  const ownersPicker = useUserTeamOptions();
  const reviewersPicker = useUserTeamOptions();
  const domainsPicker = useDomainOptions();
  const relatedMetricsPicker = useMetricOptions();
  const parentMetricPicker = useMetricOptions();

  const selectedUnit = useWatch({
    control: form.control,
    name: 'unitOfMeasurement',
  });
  const isCustomUnit = selectedUnit?.value === UnitOfMeasurement.Other;

  const metricTypeOptions = useMemo<MetricFormSelectItem[]>(
    () =>
      Object.values(MetricType).map((value) => ({
        id: value,
        label: getMetricEnumLabel(t, value),
        value,
      })),
    [t]
  );

  const granularityOptions = useMemo<MetricFormSelectItem[]>(
    () =>
      Object.values(MetricGranularity).map((value) => ({
        id: value,
        label: getMetricEnumLabel(t, value),
        value,
      })),
    [t]
  );

  const unitOptions = useMemo<MetricFormSelectItem[]>(
    () =>
      Object.values(UnitOfMeasurement).map((value) => ({
        id: value,
        label: getMetricEnumLabel(t, value),
        value,
      })),
    [t]
  );

  const languageOptions = useMemo<MetricFormSelectItem[]>(
    () =>
      Object.values(Language).map((value) => ({
        id: value,
        label: getMetricLanguageLabel(t, value),
        value,
      })),
    [t]
  );

  const nameField: FieldProp = {
    id: 'root/name',
    label: t('label.name'),
    name: 'name',
    placeholder: t('label.name'),
    // inputDataTestId puts the testid on the inner <input> (not the wrapper) so
    // Playwright's `getByTestId('name').fill(...)` targets a fillable element,
    // matching the previous AddMetricPage behaviour. FieldPropsMap does not type
    // this pass-through key, hence the cast.
    props: { inputDataTestId: 'name' } as FieldPropsMap,
    required: true,
    rules: {
      required: t('label.field-required', { field: t('label.name') }),
      maxLength: {
        message: t('message.entity-size-in-between', {
          entity: t('label.name'),
          max: 128,
          min: 1,
        }),
        value: 128,
      },
      minLength: {
        message: t('message.entity-size-in-between', {
          entity: t('label.name'),
          max: 128,
          min: 1,
        }),
        value: 1,
      },
      pattern: {
        message: t('message.entity-name-validation'),
        value: ENTITY_NAME_REGEX,
      },
    },
    type: FieldTypes.TEXT,
  };

  const displayNameField: FieldProp = {
    id: 'root/displayName',
    label: t('label.display-name'),
    name: 'displayName',
    placeholder: t('label.display-name'),
    props: { inputDataTestId: 'display-name' } as FieldPropsMap,
    type: FieldTypes.TEXT,
  };

  const descriptionField: FieldProp = {
    id: 'root/description',
    label: t('label.description'),
    name: 'description',
    placeholder: t('label.description'),
    type: FieldTypes.DESCRIPTION,
  };

  const metricTypeField: FieldProp = {
    id: 'root/metricType',
    label: t('label.metric-type'),
    name: 'metricType',
    placeholder: t('label.select-field', { field: t('label.metric-type') }),
    props: { 'data-testid': 'metric-type-select', options: metricTypeOptions },
    type: FieldTypes.SELECT,
  };

  const granularityField: FieldProp = {
    id: 'root/granularity',
    label: t('label.granularity'),
    name: 'granularity',
    placeholder: t('label.select-field', { field: t('label.granularity') }),
    props: { 'data-testid': 'granularity-select', options: granularityOptions },
    type: FieldTypes.SELECT,
  };

  const unitField: FieldProp = {
    id: 'root/unitOfMeasurement',
    label: t('label.unit-of-measurement'),
    name: 'unitOfMeasurement',
    placeholder: t('label.select-field', {
      field: t('label.unit-of-measurement'),
    }),
    props: {
      'data-testid': 'unit-of-measurement-select',
      options: unitOptions,
    },
    type: FieldTypes.SELECT,
  };

  const customUnitField: FieldProp = {
    id: 'root/customUnitOfMeasurement',
    label: t('label.enter-custom-unit-of-measurement'),
    name: 'customUnitOfMeasurement',
    placeholder: t('label.enter-custom-unit-of-measurement'),
    props: { inputDataTestId: 'custom-unit' } as FieldPropsMap,
    required: true,
    rules: {
      required: t('label.field-required', {
        field: t('label.unit-of-measurement'),
      }),
    },
    type: FieldTypes.TEXT,
  };

  const languageField: FieldProp = {
    id: 'root/language',
    label: t('label.language'),
    name: 'language',
    placeholder: t('label.select-field', { field: t('label.language') }),
    props: { 'data-testid': 'language-select', options: languageOptions },
    type: FieldTypes.SELECT,
  };

  const codeField: FieldProp = {
    id: 'root/code',
    label: t('label.code'),
    name: 'code',
    placeholder: t('label.code'),
    props: { 'data-testid': 'metric-code' },
    required: true,
    rules: {
      required: t('label.field-required', { field: t('label.code') }),
    },
    type: FieldTypes.TEXTAREA,
  };

  const ownersField: FieldProp = {
    id: 'root/owners',
    label: t('label.owner-plural'),
    name: 'owners',
    placeholder: t('label.select-field', { field: t('label.owner-plural') }),
    props: {
      multiple: true,
      ...getPickerFieldProps(ownersPicker, t('label.owner-plural')),
    },
    type: FieldTypes.USER_TEAM_SELECT_INPUT,
  };

  const reviewersField: FieldProp = {
    id: 'root/reviewers',
    label: t('label.reviewer-plural'),
    name: 'reviewers',
    placeholder: t('label.select-field', { field: t('label.reviewer-plural') }),
    props: {
      multiple: true,
      ...getPickerFieldProps(reviewersPicker, t('label.reviewer-plural')),
    },
    type: FieldTypes.USER_TEAM_SELECT_INPUT,
  };

  const domainsField: FieldProp = {
    id: 'root/domains',
    label: t('label.domain-plural'),
    name: 'domains',
    placeholder: t('label.select-field', { field: t('label.domain-plural') }),
    props: {
      multiple: true,
      ...getPickerFieldProps(domainsPicker, t('label.domain-plural')),
    },
    type: FieldTypes.DOMAIN_SELECT,
  };

  const relatedMetricsField: FieldProp = {
    id: 'root/relatedMetrics',
    label: t('label.related-metric-plural'),
    name: 'relatedMetrics',
    placeholder: t('label.select-field', {
      field: t('label.related-metric-plural'),
    }),
    props: {
      multiple: true,
      entityLabel: t('label.metric-plural'),
      isLoading: relatedMetricsPicker.isFetching,
      onFocus: relatedMetricsPicker.onFocus,
      onSearchChange: relatedMetricsPicker.onSearchChange,
      options: relatedMetricsPicker.options,
    },
    type: FieldTypes.ASYNC_SELECT,
  };

  const parentMetricField: FieldProp = {
    id: 'root/parentMetric',
    label: t('label.parent-metric'),
    name: 'parentMetric',
    placeholder: t('label.select-field', { field: t('label.parent-metric') }),
    props: {
      entityLabel: t('label.metric-plural'),
      isLoading: parentMetricPicker.isFetching,
      onFocus: parentMetricPicker.onFocus,
      onSearchChange: parentMetricPicker.onSearchChange,
      options: parentMetricPicker.options,
    },
    type: FieldTypes.ASYNC_SELECT,
  };

  if (intake.isError) {
    return (
      <Alert title={t('label.error')} variant="error">
        <Button
          color="link-color"
          size="sm"
          onPress={() => {
            void intake.retry();
          }}>
          {t('label.retry')}
        </Button>
      </Alert>
    );
  }
  if (!intake.isLoaded) {
    return <Loader />;
  }

  return (
    <HookForm
      className="tw:flex tw:flex-col tw:gap-5"
      data-testid="add-metric-container"
      form={form}
      onSubmit={form.handleSubmit(onSubmit)}>
      <Box gap={4}>
        <div className="tw:min-w-0 tw:flex-1 tw:basis-0">
          {getField(nameField)}
        </div>
        <div className="tw:min-w-0 tw:flex-1 tw:basis-0">
          {getField(applyIntakeRequired(displayNameField))}
        </div>
      </Box>
      <div>{getField(applyIntakeRequired(descriptionField))}</div>
      <Box gap={4}>
        <div className="tw:min-w-0 tw:flex-1 tw:basis-0">
          {getField(applyIntakeRequired(metricTypeField))}
        </div>
        <div className="tw:min-w-0 tw:flex-1 tw:basis-0">
          {getField(applyIntakeRequired(granularityField))}
        </div>
      </Box>
      <Box gap={4}>
        <div className="tw:min-w-0 tw:flex-1 tw:basis-0">
          {getField(applyIntakeRequired(unitField))}
        </div>
        {isCustomUnit && (
          <div className="tw:min-w-0 tw:flex-1 tw:basis-0">
            {getField(customUnitField)}
          </div>
        )}
      </Box>
      {parentMetricFqn ? (
        <Alert
          data-testid="parent-metric-inherited"
          title={t('label.parent-metric')}
          variant="brand">
          {parentMetricFqn}
        </Alert>
      ) : (
        <div data-testid="parent-metric-field">
          {getField(parentMetricField)}
        </div>
      )}
      <div>{getField(applyIntakeRequired(ownersField))}</div>
      <div>{getField(applyIntakeRequired(reviewersField))}</div>
      <div>{getField(applyIntakeRequired(domainsField))}</div>
      <div>{getField(relatedMetricsField)}</div>
      <div>{getField(languageField)}</div>
      <div>{getField(codeField)}</div>
      <AddDomainFormExtensionFields
        control={form.control as unknown as Control<DomainFormValues>}
        customProperties={intake.customProperties}
        formFields={intake.extensionFormFields}
      />
    </HookForm>
  );
};

export default AddMetricForm;
