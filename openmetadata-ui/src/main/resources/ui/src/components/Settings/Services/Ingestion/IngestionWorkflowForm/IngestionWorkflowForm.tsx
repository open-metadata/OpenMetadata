/*
 *  Copyright 2023 Collate.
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
import { Box, Button } from '@openmetadata/ui-core-components';
import Form, { IChangeEvent } from '@rjsf/core';
import {
  RegistryFieldsType,
  RJSFValidationError,
  UiSchema,
  WidgetProps,
} from '@rjsf/utils';
import { customizeValidator } from '@rjsf/validator-ajv8';
import classNames from 'classnames';
import { capitalize, cloneDeep, isUndefined, omit, omitBy } from 'lodash';
import {
  forwardRef,
  lazy,
  Suspense,
  useCallback,
  useEffect,
  useImperativeHandle,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import {
  EXCLUDE_AUTO_PARTITION_DETECTION_SUPPORT_UI_SCHEMA,
  EXCLUDE_INCREMENTAL_EXTRACTION_SUPPORT_UI_SCHEMA,
  INGESTION_ELASTIC_SEARCH_WORKFLOW_UI_SCHEMA,
  INGESTION_WORKFLOW_UI_SCHEMA,
} from '../../../../../constants/Services.constant';
import {
  DbtConfigType,
  PipelineType,
} from '../../../../../generated/api/services/ingestionPipelines/createIngestionPipeline';
import { DatabaseServiceType } from '../../../../../generated/entity/services/databaseService';
import {
  IngestionWorkflowData,
  IngestionWorkflowFormHandle,
  IngestionWorkflowFormProps,
} from '../../../../../interface/service.interface';
import databaseAutoClassificationJson from '../../../../../jsons/ingestionSchemas/databaseServiceAutoClassificationPipeline.json';
import ProfilerConfigurationClassBase from '../../../../../pages/ProfilerConfigurationPage/ProfilerConfigurationClassBase';
import { transformErrors } from '../../../../../utils/formPureUtils';
import {
  getHiddenSystemMetricsFields,
  getSchemaByWorkflowType,
  isAnyClassificationLanguage,
  validateIngestionWorkflowData,
} from '../../../../../utils/IngestionWorkflowUtils';
import { formatAdditionalProperties } from '../../../../../utils/JSONSchemaFormUtils';
import { getFieldSchemaForId } from '../../../../../utils/ServiceConnectionUtils';
import { withSuspenseFallback } from '../../../../AppRouter/withSuspenseFallback';
import CoreInputWidget from '../../../../common/FormBuilderV1/widgets/CoreInputWidget';
import CoreSelectWidget from '../../../../common/FormBuilderV1/widgets/CoreSelectWidget';
import Loader from '../../../../common/Loader/Loader';

const BooleanFieldTemplate = lazy(
  () =>
    import(
      '../../../../common/Form/JSONSchema/JSONSchemaTemplate/BooleanFieldTemplate'
    )
);
const WorkflowArrayFieldTemplate = lazy(
  () =>
    import(
      '../../../../common/Form/JSONSchema/JSONSchemaTemplate/WorkflowArrayFieldTemplate'
    )
);
const CodeWidget = lazy(
  () =>
    import(
      '../../../../common/Form/JSONSchema/JsonSchemaWidgets/CodeWidget/CodeWidget'
    )
);
const ManifestJsonWidget = lazy(
  () =>
    import(
      '../../../../common/Form/JSONSchema/JsonSchemaWidgets/ManifestJsonWidget/ManifestJsonWidget'
    )
);
const CoreOneOfField = lazy(
  () => import('../../../../common/FormBuilderV1/fields/CoreOneOfField')
);
const CoreArrayFieldTemplate = lazy(() =>
  import(
    '../../../../common/FormBuilderV1/templates/CoreArrayFieldTemplate'
  ).then((m) => ({ default: m.CoreArrayFieldTemplate }))
);
const CoreArrayFieldItemTemplate = lazy(() =>
  import(
    '../../../../common/FormBuilderV1/templates/CoreArrayFieldTemplate'
  ).then((m) => ({ default: m.CoreArrayFieldItemTemplate }))
);
const CoreFieldErrorTemplate = lazy(() =>
  import(
    '../../../../common/FormBuilderV1/templates/CoreFieldErrorTemplate'
  ).then((m) => ({ default: m.CoreFieldErrorTemplate }))
);
const CoreFieldTemplate = lazy(() =>
  import('../../../../common/FormBuilderV1/templates/CoreFieldTemplate').then(
    (m) => ({ default: m.CoreFieldTemplate })
  )
);
const CoreWrapIfAdditionalTemplate = lazy(() =>
  import(
    '../../../../common/FormBuilderV1/templates/CoreWrapIfAdditionalTemplate'
  ).then((m) => ({ default: m.CoreWrapIfAdditionalTemplate }))
);
const CoreCheckboxWidget = lazy(
  () => import('../../../../common/FormBuilderV1/widgets/CoreCheckboxWidget')
);
const CorePasswordWidget = lazy(
  () => import('../../../../common/FormBuilderV1/widgets/CorePasswordWidget')
);
const CoreRadioWidget = lazy(
  () => import('../../../../common/FormBuilderV1/widgets/CoreRadioWidget')
);
const CoreTextAreaWidget = lazy(
  () => import('../../../../common/FormBuilderV1/widgets/CoreTextAreaWidget')
);
const IngestionObjectFieldTemplate = lazy(() =>
  import(
    '../../AddIngestion/IngestionObjectFieldTemplate/IngestionObjectFieldTemplate'
  ).then((m) => ({ default: m.IngestionObjectFieldTemplate }))
);
const FilterPatternField = lazy(() =>
  import('../../ServiceConfig/FilterPatternField').then((m) => ({
    default: m.FilterPatternField,
  }))
);
const ProfileSampleConfigField = lazy(
  () => import('./ProfileSampleConfigField')
);

const classificationLanguageEnumNames = (
  (
    databaseAutoClassificationJson as {
      properties?: { classificationLanguage?: { enum?: string[] } };
    }
  ).properties?.classificationLanguage?.enum ?? []
).map((v) => capitalize(v));

/**
 * Collapsed sections keep these fields mounted (hidden, not unmounted) so `transformErrors` still
 * reports their validation errors. If their chunk resolves late, their own boundary shows a local
 * loader instead of suspending the form-wide one below, which would swap the entire form for a
 * loader, collapse the scroll container and repaint the form at the top.
 *
 * Wrapped at module scope, not inside the `useMemo` registries: `withSuspenseFallback` returns a
 * new component per call, so wrapping per render would remount the field on every re-render.
 */
const SuspendedFilterPatternField = withSuspenseFallback(FilterPatternField);
const SuspendedProfileSampleConfigField = withSuspenseFallback(
  ProfileSampleConfigField
);

// RJSF can retain a submit error after selecting Any disables the model field.
const SpacyModelInputWidget = (props: WidgetProps) => (
  <CoreInputWidget
    {...props}
    rawErrors={props.disabled ? undefined : props.rawErrors}
  />
);

/**
 * Rendered as a sibling of the RJSF form inside the Suspense boundary, so its
 * effect can only run once every lazy template above has resolved and the form
 * ref is attached. Consumers use this to gate an external submit button that
 * would otherwise silently no-op against a null form ref.
 */
const FormReadyNotifier = ({ onReady }: Readonly<{ onReady?: () => void }>) => {
  useEffect(() => {
    onReady?.();
  }, [onReady]);

  return null;
};

const IngestionWorkflowForm = forwardRef<
  IngestionWorkflowFormHandle,
  IngestionWorkflowFormProps
>(function IngestionWorkflowForm(
  {
    pipeLineType,
    className,
    okText,
    cancelText,
    hideFooter = false,
    serviceCategory,
    workflowData,
    onCancel,
    onFocus,
    onSubmit,
    onChange,
    onReady,
    serviceData,
  }: Readonly<IngestionWorkflowFormProps>,
  ref
) {
  const formRef = useRef<Form<IngestionWorkflowData>>(null);
  const [failedSubmit, setFailedSubmit] = useState<{
    count: number;
    firstError?: RJSFValidationError;
  }>({ count: 0 });
  const { t } = useTranslation();

  const hiddenFields = useMemo(
    () => getHiddenSystemMetricsFields(pipeLineType, serviceData?.serviceType),
    [pipeLineType, serviceData?.serviceType]
  );
  const [internalData, setInternalData] = useState<IngestionWorkflowData>(() =>
    omit(workflowData, hiddenFields)
  );

  const schema = useMemo(() => {
    const workflowSchema = getSchemaByWorkflowType(
      pipeLineType,
      serviceCategory,
      serviceData?.serviceType
    );

    const excluded =
      serviceData?.serviceType === DatabaseServiceType.BigQuery
        ? hiddenFields
        : [...hiddenFields, 'shardedTables'];

    return {
      ...workflowSchema,
      properties: omit(workflowSchema.properties, excluded),
    };
  }, [pipeLineType, serviceCategory, serviceData?.serviceType, hiddenFields]);

  const validator = useMemo(
    () => customizeValidator<IngestionWorkflowData>(),
    []
  );

  const isElasticSearchPipeline =
    pipeLineType === PipelineType.ElasticSearchReindex;

  const isDbtPipeline = pipeLineType === PipelineType.Dbt;

  const isIncrementalExtractionSupported =
    serviceData?.connection?.config?.supportsIncrementalMetadataExtraction;

  const isAutoPartitionDetectionSupported =
    serviceData?.connection?.config?.supportsAutoPartitionDetection;

  const isAutoClassificationPipeline =
    pipeLineType === PipelineType.AutoClassification;

  const classificationLanguageValue =
    isAutoClassificationPipeline && 'classificationLanguage' in internalData
      ? internalData.classificationLanguage
      : undefined;

  const spacyModelValue =
    isAutoClassificationPipeline && 'spacyModel' in internalData
      ? internalData.spacyModel
      : undefined;

  const isAnyLanguageSelected = isAnyClassificationLanguage(
    classificationLanguageValue
  );

  const hasConfiguredSpacyModel =
    typeof spacyModelValue === 'string' && spacyModelValue.trim() !== '';

  const uiSchema = useMemo(() => {
    let commonSchema: UiSchema<IngestionWorkflowData> = {
      ...INGESTION_WORKFLOW_UI_SCHEMA,
    };
    if (isElasticSearchPipeline) {
      commonSchema = {
        ...commonSchema,
        ...INGESTION_ELASTIC_SEARCH_WORKFLOW_UI_SCHEMA,
      };
    }

    if (!isIncrementalExtractionSupported) {
      commonSchema = {
        ...commonSchema,
        ...EXCLUDE_INCREMENTAL_EXTRACTION_SUPPORT_UI_SCHEMA,
      };
    }

    if (pipeLineType === PipelineType.Profiler) {
      commonSchema = {
        ...commonSchema,
        profileSampleConfig: {
          'ui:field': 'ProfileSampleConfigField',
        },
        ...(!isAutoPartitionDetectionSupported &&
          EXCLUDE_AUTO_PARTITION_DETECTION_SUPPORT_UI_SCHEMA),
      };
    }

    if (pipeLineType === PipelineType.AutoClassification) {
      commonSchema = {
        ...commonSchema,
        'ui:options': { compactAdvancedSection: true },
        classificationLanguage: {
          'ui:enumNames': classificationLanguageEnumNames,
        },
        spacyModel: {
          'ui:disabled': isAnyLanguageSelected,
          'ui:widget': 'spacyModelInput',
          ...(isAnyLanguageSelected && {
            'ui:help': t(
              hasConfiguredSpacyModel
                ? 'message.spacy-model-disabled-will-clear-on-save'
                : 'message.spacy-model-disabled-for-any-language'
            ),
          }),
        },
      };
    }

    // RJSF falls back to its own submit button whenever the form has no
    // children, which would leave a stray "Submit" next to the wizard footer.
    if (hideFooter) {
      commonSchema = {
        ...commonSchema,
        'ui:submitButtonOptions': { norender: true },
      };
    }

    return commonSchema;
  }, [
    hasConfiguredSpacyModel,
    hideFooter,
    isAnyLanguageSelected,
    isAutoPartitionDetectionSupported,
    isElasticSearchPipeline,
    isIncrementalExtractionSupported,
    pipeLineType,
    t,
  ]);

  const handleOnChange = (e: IChangeEvent<IngestionWorkflowData>) => {
    if (e.formData) {
      let formData = omit(e.formData, hiddenFields);
      setInternalData(formData);
      if (isElasticSearchPipeline) {
        formData = {
          ...omit(formData, [
            'useSSL',
            'verifyCerts',
            'timeout',
            'caCerts',
            'useAwsCredentials',
            'regionName',
          ]),
        };
      }
      if (isDbtPipeline) {
        formData = {
          ...formData,
          dbtConfigSource: {
            ...omitBy(formData.dbtConfigSource ?? {}, isUndefined),
            dbtConfigType: formData.dbtConfigSource
              ?.dbtConfigType as DbtConfigType,
          },
        };
      }
      onChange?.(formData);
    }
  };

  const customFields = useMemo(() => {
    const fields: RegistryFieldsType = {
      AnyOfField: CoreOneOfField,
      ArrayField: WorkflowArrayFieldTemplate,
      BooleanField: BooleanFieldTemplate,
      FilterPatternField: SuspendedFilterPatternField,
      OneOfField: CoreOneOfField,
    };

    const SparkAgentField = ProfilerConfigurationClassBase.getSparkAgentField(
      serviceData?.serviceType
    );

    if (
      !isUndefined(SparkAgentField) &&
      pipeLineType === PipelineType.Profiler
    ) {
      fields['/schemas/rootProcessingEngine'] = SparkAgentField;
    }

    if (pipeLineType === PipelineType.Profiler) {
      fields['ProfileSampleConfigField'] = SuspendedProfileSampleConfigField;
    }

    return fields;
  }, [pipeLineType, serviceData?.serviceType]);

  // RJSF getWidget only accepts function/forwardRef/memo widgets; React.lazy
  // widgets are objects and throw "Unsupported widget definition". Wrap each in a
  // forwardRef Suspense boundary so they resolve while keeping code-splitting.
  const widgets = useMemo(
    () => ({
      CheckboxWidget: withSuspenseFallback(CoreCheckboxWidget),
      EmailWidget: CoreInputWidget,
      PasswordWidget: withSuspenseFallback(CorePasswordWidget),
      RadioWidget: withSuspenseFallback(CoreRadioWidget),
      SelectWidget: CoreSelectWidget,
      TextWidget: CoreInputWidget,
      TextareaWidget: withSuspenseFallback(CoreTextAreaWidget),
      URLWidget: CoreInputWidget,
      UpDownWidget: CoreInputWidget,
      code: withSuspenseFallback(CodeWidget),
      manifestJson: withSuspenseFallback(ManifestJsonWidget),
      spacyModelInput: SpacyModelInputWidget,
    }),
    []
  );

  // Exposes submit to the parent card footer, which triggers the form when hideFooter is true.
  useImperativeHandle(
    ref,
    () => ({ submit: () => formRef.current?.submit() }),
    []
  );

  /**
   * Workflow markdown only documents a subset of the pipeline fields, so the docs
   * panel needs the focused field's own schema title/description to fall back on.
   * Custom fields (arrays, toggles) emit focus through formContext.handleFocus
   * rather than RJSF's form-level onFocus, so both paths get the enriched handler.
   */
  const handleFieldFocus = useCallback(
    (id: string) => {
      onFocus(id, getFieldSchemaForId(schema as Record<string, unknown>, id));
    },
    [onFocus, schema]
  );

  const handleError = (errors: RJSFValidationError[]) =>
    setFailedSubmit((prev) => ({
      count: prev.count + 1,
      firstError: errors[0],
    }));

  useEffect(() => {
    if (failedSubmit.firstError) {
      formRef.current?.focusOnError(failedSubmit.firstError);
      document.activeElement?.scrollIntoView({ block: 'center' });
    }
  }, [failedSubmit]);

  const handleSubmit = (e: IChangeEvent<IngestionWorkflowData>) => {
    if (e.formData) {
      let formData = formatAdditionalProperties(cloneDeep(e.formData));
      if (isElasticSearchPipeline) {
        formData = {
          ...omit(formData, [
            'useSSL',
            'verifyCerts',
            'timeout',
            'caCerts',
            'useAwsCredentials',
            'regionName',
          ]),
        };
      }
      if (isDbtPipeline) {
        formData = {
          ...formData,
          dbtConfigSource: {
            ...omitBy(formData.dbtConfigSource ?? {}, isUndefined),
            dbtConfigType: formData.dbtConfigSource
              ?.dbtConfigType as DbtConfigType,
          },
        };
      }

      // Keep draft spacyModel across Next/Back wizard steps; cleanWorkFlowData omits it on final save under Any.
      onSubmit(formData);
    }
  };

  return (
    <Suspense
      fallback={
        <div data-testid="ingestion-workflow-form-loader">
          <Loader />
        </div>
      }>
      <FormReadyNotifier onReady={onReady} />
      <Form
        noHtml5Validate
        className={classNames('rjsf no-header', className)}
        customValidate={validateIngestionWorkflowData}
        fields={customFields}
        formContext={{
          failedSubmitCount: failedSubmit.count,
          handleFocus: handleFieldFocus,
        }}
        formData={internalData}
        idSeparator="/"
        ref={formRef}
        schema={schema}
        showErrorList={false}
        templates={{
          ArrayFieldTemplate: CoreArrayFieldTemplate,
          ArrayFieldItemTemplate: CoreArrayFieldItemTemplate,
          FieldErrorTemplate: CoreFieldErrorTemplate,
          FieldTemplate: CoreFieldTemplate,
          ObjectFieldTemplate: IngestionObjectFieldTemplate,
          WrapIfAdditionalTemplate: CoreWrapIfAdditionalTemplate,
        }}
        transformErrors={transformErrors}
        uiSchema={uiSchema}
        validator={validator}
        widgets={widgets}
        onChange={handleOnChange}
        onError={handleError}
        onFocus={handleFieldFocus}
        onSubmit={handleSubmit}>
        {/* When hideFooter is true, the parent card renders the footer to span full width
         * and keep the card's bottom border-radius visible during scroll. */}
        {!hideFooter && (
          <div className="d-flex w-full justify-end">
            <Box
              inline
              align="center"
              className="layout-space layout-space-horizontal"
              gap={2}
              itemClassName="layout-space-item">
              <Button color="secondary" onClick={onCancel}>
                {cancelText ?? t('label.cancel')}
              </Button>

              <Button color="primary" data-testid="submit-btn" type="submit">
                {okText ?? t('label.save')}
              </Button>
            </Box>
          </div>
        )}
      </Form>
    </Suspense>
  );
});

IngestionWorkflowForm.displayName = 'IngestionWorkflowForm';

export default IngestionWorkflowForm;
