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
import type { CreateMetric } from '../../../generated/api/data/createMetric';
import {
  Language,
  MetricGranularity,
  MetricType,
} from '../../../generated/api/data/createMetric';
import type {
  CustomProperty,
  EntityReference,
} from '../../../generated/entity/type';
import { serializeIntakeFormExtension } from '../../../utils/IntakeFormExtensionUtils';
import { getUnitPayload } from '../../../utils/MetricEntityUtils/MetricSettingsUtils';
import { MetricFormValues } from './AddMetricForm.types';

const optionalProperty = <K extends string, V>(
  key: K,
  value: V | undefined
): Partial<Record<K, V>> =>
  value === undefined ? {} : ({ [key]: value } as Record<K, V>);

const nonEmptyString = (value: string) => value.trim() || undefined;

const nonEmptyArray = <T>(values: T[]) =>
  values.length > 0 ? values : undefined;

const referenceNames = (references: EntityReference[]) =>
  references.map(
    ({ fullyQualifiedName, name }) => fullyQualifiedName ?? name ?? ''
  );

const entityReferences = (
  items: MetricFormValues['owners']
): EntityReference[] => items.map((item) => item.value as EntityReference);

/**
 * Pure form-values → CreateMetric payload transform. Mirrors the legacy
 * AddMetricPage `buildCreateMetricPayload` exactly: owners/reviewers as
 * `EntityReference[]`; domains/relatedMetrics as name arrays;
 * `customUnitOfMeasurement` only when the unit is `Other`; and `parent` taken
 * from `parentMetricFqn` when creating a child from its parent's page,
 * otherwise from the metric picked in the form.
 *
 * `metricGroup` is a separate API field and is never set here — the create
 * form has no group picker.
 */
export const transformMetricFormData = (
  values: MetricFormValues,
  parentMetricFqn?: string,
  customProperties: CustomProperty[] = []
): CreateMetric => {
  const name = values.name.trim();
  const code = values.code.trim();
  const metricType = values.metricType?.value as MetricType | undefined;
  const granularity = values.granularity?.value as
    | MetricGranularity
    | undefined;
  const { unitOfMeasurement, customUnitOfMeasurement: customUnit } =
    getUnitPayload(
      values.unitOfMeasurement?.value as string | undefined,
      values.customUnitOfMeasurement
    );
  const language = (values.language?.value as Language) ?? Language.SQL;
  const selectedParent = values.parentMetric?.value as
    | EntityReference
    | undefined;
  const parent =
    parentMetricFqn ??
    selectedParent?.fullyQualifiedName ??
    selectedParent?.name;

  return {
    name,
    ...optionalProperty(
      'extension',
      Object.keys(values.extensionFormValues ?? {}).length
        ? serializeIntakeFormExtension(
            values.extensionFormValues,
            customProperties
          )
        : undefined
    ),
    ...optionalProperty('displayName', nonEmptyString(values.displayName)),
    ...optionalProperty('description', nonEmptyString(values.description)),
    ...optionalProperty('granularity', granularity),
    ...optionalProperty('metricType', metricType),
    ...optionalProperty('unitOfMeasurement', unitOfMeasurement),
    ...optionalProperty('customUnitOfMeasurement', customUnit),
    ...optionalProperty('parent', parent),
    ...optionalProperty(
      'owners',
      nonEmptyArray(entityReferences(values.owners))
    ),
    ...optionalProperty(
      'reviewers',
      nonEmptyArray(entityReferences(values.reviewers))
    ),
    ...optionalProperty(
      'domains',
      nonEmptyArray(referenceNames(entityReferences(values.domains)))
    ),
    ...optionalProperty(
      'relatedMetrics',
      nonEmptyArray(referenceNames(entityReferences(values.relatedMetrics)))
    ),
    metricExpression: {
      language,
      code,
    },
  };
};
