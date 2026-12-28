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
import { FormValidation, RJSFSchema } from '@rjsf/utils';
import {
  cloneDeep,
  isEmpty,
  isObject,
  isPlainObject,
  isUndefined,
} from 'lodash';
import { ServiceCategory } from '../enums/service.enum';
import {
  ClassificationLanguage,
  Pipeline,
  PipelineType as WorkflowType,
} from '../generated/api/services/ingestionPipelines/createIngestionPipeline';
import { DatabaseServiceType } from '../generated/entity/services/databaseService';
import apiServiceMetadataPipeline from '../jsons/ingestionSchemas/apiServiceMetadataPipeline.json';
import dashboardMetadataPipeline from '../jsons/ingestionSchemas/dashboardServiceMetadataPipeline.json';
import databaseAutoClassificationPipeline from '../jsons/ingestionSchemas/databaseServiceAutoClassificationPipeline.json';
import databaseMetadataPipeline from '../jsons/ingestionSchemas/databaseServiceMetadataPipeline.json';
import databaseProfilerPipeline from '../jsons/ingestionSchemas/databaseServiceProfilerPipeline.json';
import databaseLineagePipeline from '../jsons/ingestionSchemas/databaseServiceQueryLineagePipeline.json';
import databaseUsagePipeline from '../jsons/ingestionSchemas/databaseServiceQueryUsagePipeline.json';
import dataInsightPipeline from '../jsons/ingestionSchemas/dataInsightPipeline.json';
import dbtPipeline from '../jsons/ingestionSchemas/dbtPipeline.json';
import driveMetadataPipeline from '../jsons/ingestionSchemas/driveServiceMetadataPipeline.json';
import messagingAutoClassificationPipeline from '../jsons/ingestionSchemas/messagingServiceAutoClassificationPipeline.json';
import messagingMetadataPipeline from '../jsons/ingestionSchemas/messagingServiceMetadataPipeline.json';
import metadataToElasticSearchPipeline from '../jsons/ingestionSchemas/metadataToElasticSearchPipeline.json';
import mlModelMetadataPipeline from '../jsons/ingestionSchemas/mlmodelServiceMetadataPipeline.json';
import pipelineMetadataPipeline from '../jsons/ingestionSchemas/pipelineServiceMetadataPipeline.json';
import searchMetadataPipeline from '../jsons/ingestionSchemas/searchServiceMetadataPipeline.json';
import storageAutoClassificationPipeline from '../jsons/ingestionSchemas/storageServiceAutoClassificationPipeline.json';
import storageMetadataPipeline from '../jsons/ingestionSchemas/storageServiceMetadataPipeline.json';
import testSuitePipeline from '../jsons/ingestionSchemas/testSuitePipeline.json';
import ProfilerConfigurationClassBase from '../pages/ProfilerConfigurationPage/ProfilerConfigurationClassBase';
import { t } from './i18next/LocalUtil';

export const getHiddenSystemMetricsFields = (
  pipeline: WorkflowType,
  service: string | undefined
): ('systemMetricsJobProjectIds' | 'systemMetricsLookbackDays')[] => {
  if (pipeline !== WorkflowType.Profiler) {
    return [];
  }
  if (
    !service ||
    !ProfilerConfigurationClassBase.getSystemMetricsServices().has(service)
  ) {
    return ['systemMetricsJobProjectIds', 'systemMetricsLookbackDays'];
  }

  return service === DatabaseServiceType.BigQuery
    ? []
    : ['systemMetricsJobProjectIds'];
};

// Keyed lookup instead of a switch — each entry mirrors one former case label,
// with METADATA_SERVICES/DATABASE_SERVICES sharing a value like the original
// fallthrough. Missing keys (the former `default`) fall back to `{}`.
const METADATA_SCHEMA_BY_SERVICE_CATEGORY: Partial<
  Record<ServiceCategory, unknown>
> = {
  [ServiceCategory.METADATA_SERVICES]: databaseMetadataPipeline,
  [ServiceCategory.DATABASE_SERVICES]: databaseMetadataPipeline,
  [ServiceCategory.API_SERVICES]: apiServiceMetadataPipeline,
  [ServiceCategory.DASHBOARD_SERVICES]: dashboardMetadataPipeline,
  [ServiceCategory.MESSAGING_SERVICES]: messagingMetadataPipeline,
  [ServiceCategory.ML_MODEL_SERVICES]: mlModelMetadataPipeline,
  [ServiceCategory.PIPELINE_SERVICES]: pipelineMetadataPipeline,
  [ServiceCategory.STORAGE_SERVICES]: storageMetadataPipeline,
  [ServiceCategory.SEARCH_SERVICES]: searchMetadataPipeline,
  [ServiceCategory.DRIVE_SERVICES]: driveMetadataPipeline,
};

export const getMetadataSchemaByServiceCategory = (
  serviceCategory: ServiceCategory
) => METADATA_SCHEMA_BY_SERVICE_CATEGORY[serviceCategory] ?? {};

const getWorkflowCustomProperties = (
  workflowType: WorkflowType,
  serviceType?: string
): RJSFSchema => {
  const customProperties: RJSFSchema = {
    displayName: {
      description: 'Display Name of the workflow',
      type: 'string',
      title: 'Name',
    },
    name: {
      description: 'Name of the workflow',
      type: 'string',
    },
    enableDebugLog: {
      title: 'Enable Debug Log',
      type: 'boolean',
      default: false,
    },
  };

  if (
    workflowType === WorkflowType.Profiler &&
    !isUndefined(ProfilerConfigurationClassBase.getSparkAgentField(serviceType))
  ) {
    customProperties.rootProcessingEngine = {
      type: 'object',
      $id: '/schemas/rootProcessingEngine',
      title: 'Processing Engine',
      description: 'Select the processing engine for the profiler workflow',
      properties: {
        type: {
          type: 'string',
          default: 'ingestionRunner',
        },
        id: {
          type: 'string',
        },
      },
      required: ['type', 'id'],
    };
  }

  return customProperties;
};

const getAutoClassificationSchema = (
  serviceCategory: ServiceCategory
): object => {
  if (serviceCategory === ServiceCategory.STORAGE_SERVICES) {
    return { ...storageAutoClassificationPipeline };
  }
  if (serviceCategory === ServiceCategory.MESSAGING_SERVICES) {
    return { ...messagingAutoClassificationPipeline };
  }

  return { ...databaseAutoClassificationPipeline };
};

// Keyed lookup instead of a switch — each entry mirrors one former case
// label. Missing keys (the former `default`) fall back to `{}`.
const WORKFLOW_TYPE_SCHEMA_RESOLVERS: Partial<
  Record<WorkflowType, (serviceCategory: ServiceCategory) => object>
> = {
  [WorkflowType.Metadata]: (serviceCategory) => ({
    ...getMetadataSchemaByServiceCategory(serviceCategory),
  }),
  [WorkflowType.Profiler]: () => ({ ...databaseProfilerPipeline }),
  [WorkflowType.AutoClassification]: (serviceCategory) =>
    getAutoClassificationSchema(serviceCategory),
  [WorkflowType.Usage]: () => ({ ...databaseUsagePipeline }),
  [WorkflowType.Lineage]: () => ({ ...databaseLineagePipeline }),
  [WorkflowType.Dbt]: () => ({ ...dbtPipeline }),
  [WorkflowType.TestSuite]: () => ({ ...testSuitePipeline }),
  [WorkflowType.ElasticSearchReindex]: () => ({
    ...metadataToElasticSearchPipeline,
  }),
  [WorkflowType.DataInsight]: () => ({ ...dataInsightPipeline }),
};

/**
 * @param workflowType ingestion workflow type
 * @returns schema
 */
export const getSchemaByWorkflowType = (
  workflowType: WorkflowType,
  serviceCategory: ServiceCategory,
  serviceType?: string
) => {
  const customProperties = getWorkflowCustomProperties(
    workflowType,
    serviceType
  );
  const schema =
    WORKFLOW_TYPE_SCHEMA_RESOLVERS[workflowType]?.(serviceCategory) ?? {};
  const rjsfSchema = schema as RJSFSchema;

  return {
    ...rjsfSchema,
    properties: {
      ...rjsfSchema.properties,
      ...customProperties,
    },
    required: [...(rjsfSchema.required ?? []), 'name'],
  } as RJSFSchema;
};

// Edit forms also load saved API configs, where the server accepts non-canonical Any values.
export const isAnyClassificationLanguage = (value: unknown): boolean =>
  typeof value === 'string' &&
  value.trim().toLowerCase() === ClassificationLanguage.Any;

const normalizeSpacyModel = (value: string): string | undefined =>
  value.trim() || undefined;

/**
 *
 * @param workFlowData Pipeline
 * @returns cleaned workflow data
 */
export const cleanWorkFlowData = (workFlowData: Pipeline): Pipeline => {
  // clone the object to avoid mutation
  const cleanedWorkFlowData = cloneDeep(workFlowData);
  const keys = Object.keys(cleanedWorkFlowData);

  /**
   * Check if the object has includes and excludes and if they are empty
   * if they are empty, remove the object from the workflow data
   */
  keys.forEach((key) => {
    const value = cleanedWorkFlowData[key as keyof Pipeline];
    const hasIncludesAndExcludes =
      value &&
      typeof value === 'object' &&
      'excludes' in value &&
      'includes' in value;
    if (
      hasIncludesAndExcludes &&
      isEmpty(value.excludes) &&
      isEmpty(value.includes)
    ) {
      delete cleanedWorkFlowData[key as keyof Pipeline];
    }
  });

  if ('spacyModel' in cleanedWorkFlowData) {
    const classificationLanguage =
      'classificationLanguage' in cleanedWorkFlowData
        ? cleanedWorkFlowData.classificationLanguage
        : undefined;
    const model = isAnyClassificationLanguage(classificationLanguage)
      ? undefined
      : cleanedWorkFlowData.spacyModel;
    const spacyModel =
      typeof model === 'string' ? normalizeSpacyModel(model) : model;

    if (spacyModel === undefined) {
      delete cleanedWorkFlowData.spacyModel;
    } else {
      cleanedWorkFlowData.spacyModel = spacyModel;
    }
  }

  return cleanedWorkFlowData;
};

const OWNER_CONFIG_MAP_FIELDS = [
  'database',
  'databaseSchema',
  'table',
] as const;

const spacyModelSchema =
  databaseAutoClassificationPipeline.properties.spacyModel;
const SPACY_MODEL_PATTERN = new RegExp(spacyModelSchema.pattern);

/**
 * Flags invalid spaCy model package names on auto-classification workflows. The shared
 * transformErrors filters out Ajv `pattern` and `maxLength` errors, so without this a
 * user would not see inline feedback when entering an invalid model identifier.
 */
export const validateSpacyModel = (
  formData: Pipeline | undefined,
  errors: FormValidation<Pipeline>
): FormValidation<Pipeline> => {
  const classificationLanguage =
    formData && 'classificationLanguage' in formData
      ? formData.classificationLanguage
      : undefined;

  if (isAnyClassificationLanguage(classificationLanguage)) {
    return errors;
  }

  const spacyModel =
    formData &&
    'spacyModel' in formData &&
    typeof formData.spacyModel === 'string'
      ? normalizeSpacyModel(formData.spacyModel)
      : undefined;

  if (
    spacyModel !== undefined &&
    (spacyModel.length > spacyModelSchema.maxLength ||
      !SPACY_MODEL_PATTERN.test(spacyModel))
  ) {
    (errors as FormValidation<{ spacyModel?: string }>).spacyModel?.addError(
      t('message.field-text-is-invalid', {
        fieldText: spacyModelSchema.title,
      })
    );
  }

  return errors;
};

/**
 * Flags ownerConfig map rows that were given a name but no owner. RJSF seeds such a row's value
 * with {} (or []), and the shared transformErrors hides the resulting type/anyOf errors, so
 * without this the pipeline saves and every run then fails to parse its config. Rows still under
 * RJSF's default `newKey*` name are skipped: formatAdditionalProperties drops them on submit.
 * The error is also set on the map field, because a saved map holding such a row no longer
 * matches the object branch of its anyOf, so RJSF reopens it on the string branch and the row's
 * own field is not rendered.
 */
export const validateOwnerConfigMaps = (
  formData: Pipeline | undefined,
  errors: FormValidation<Pipeline>
): FormValidation<Pipeline> => {
  const message = t('message.field-text-is-required', {
    fieldText: t('label.owner'),
  });

  OWNER_CONFIG_MAP_FIELDS.forEach((field) => {
    const ownerMap = formData?.ownerConfig?.[field];
    if (!ownerMap || typeof ownerMap === 'string' || !isPlainObject(ownerMap)) {
      return;
    }
    const emptyRows = Object.entries(ownerMap).filter(
      ([name, owner]) =>
        !name.startsWith('newKey') && isObject(owner) && isEmpty(owner)
    );
    const mapErrors = errors.ownerConfig?.[field];
    if (mapErrors && typeof mapErrors === 'object') {
      if (emptyRows.length > 0) {
        mapErrors.addError(message);
      }
      emptyRows.forEach(([name]) => mapErrors[name]?.addError(message));
    }
  });

  return errors;
};

export const validateIngestionWorkflowData = (
  formData: Pipeline | undefined,
  errors: FormValidation<Pipeline>
): FormValidation<Pipeline> => {
  validateOwnerConfigMaps(formData, errors);
  validateSpacyModel(formData, errors);

  return errors;
};
