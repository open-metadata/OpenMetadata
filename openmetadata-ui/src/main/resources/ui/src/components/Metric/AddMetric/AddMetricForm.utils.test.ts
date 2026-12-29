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
import type { TFunction } from 'i18next';
import {
  Language,
  MetricGranularity,
  MetricType,
  UnitOfMeasurement,
} from '../../../generated/api/data/createMetric';
import type {
  CustomProperty,
  EntityReference,
} from '../../../generated/entity/type';
import { getMetricDefaults } from '../../../utils/MetricEntityUtils/MetricSettingsUtils';
import { getExtensionFormKey } from '../../Domain/AddDomainForm/AddDomainFormExtensionFields.utils';
import { MetricFormSelectItem, MetricFormValues } from './AddMetricForm.types';
import { transformMetricFormData } from './AddMetricForm.utils';

const reference = (
  ref: Partial<EntityReference> & { id: string }
): EntityReference => ({
  type: 'user',
  name: ref.id,
  ...ref,
});

const item = (value: EntityReference | string): MetricFormSelectItem => ({
  id: typeof value === 'string' ? value : value.id,
  value,
});

const baseValues = (
  overrides: Partial<MetricFormValues> = {}
): MetricFormValues => ({
  name: 'revenue',
  displayName: '',
  description: '',
  metricType: null,
  granularity: null,
  unitOfMeasurement: null,
  customUnitOfMeasurement: '',
  language: item(Language.SQL),
  code: 'SELECT 1',
  parentMetric: null,
  owners: [],
  reviewers: [],
  domains: [],
  relatedMetrics: [],
  ...overrides,
});

describe('transformMetricFormData', () => {
  const t = ((key: string) => key) as TFunction;

  it.each([undefined, { defaultUnit: 'removed' }, { defaultUnit: 'OTHER' }])(
    'leaves metric fields unset when preferences are absent or unusable (%j)',
    (settings) => {
      const payload = transformMetricFormData(
        baseValues(getMetricDefaults(t, settings))
      );

      expect(payload).not.toHaveProperty('unitOfMeasurement');
      expect(payload).not.toHaveProperty('customUnitOfMeasurement');
      expect(payload).not.toHaveProperty('metricType');
      expect(payload).not.toHaveProperty('granularity');
    }
  );

  it.each(['EUR', 'kWh', 'kg CO₂/m²'])(
    'preserves the reusable default %s when the unit picker is untouched',
    (defaultUnit) => {
      const defaults = getMetricDefaults(t, {
        customUnits: ['kWh', 'kg CO₂/m²'],
        defaultUnit,
      });
      const payload = transformMetricFormData(baseValues(defaults));

      expect(payload).toMatchObject({
        unitOfMeasurement: UnitOfMeasurement.Other,
        customUnitOfMeasurement: defaultUnit,
      });
    }
  );

  it.each(
    Object.values(UnitOfMeasurement).filter(
      (unit) => unit !== UnitOfMeasurement.Other
    )
  )(
    'keeps the built-in %s wire value when used as a default',
    (defaultUnit) => {
      const defaults = getMetricDefaults(t, { defaultUnit });
      const payload = transformMetricFormData(baseValues(defaults));

      expect(payload.unitOfMeasurement).toBe(defaultUnit);
      expect(payload).not.toHaveProperty('customUnitOfMeasurement');
    }
  );

  it('serializes typed intake fields and decodes names containing punctuation', () => {
    const customProperties = [
      { name: 'cost.€', propertyType: { name: 'integer' } },
      { name: 'risk', propertyType: { name: 'enum' } },
      { name: 'optional', propertyType: { name: 'string' } },
    ] as CustomProperty[];
    const payload = transformMetricFormData(
      baseValues({
        extensionFormValues: {
          [getExtensionFormKey('cost.€')]: '0',
          [getExtensionFormKey('risk')]: 'low',
          [getExtensionFormKey('optional')]: '',
        },
      }),
      undefined,
      customProperties
    );

    expect(payload.extension).toEqual({ 'cost.€': 0, risk: ['low'] });
  });

  it('omits extension from existing metric create requests without intake values', () => {
    expect(transformMetricFormData(baseValues())).not.toHaveProperty(
      'extension'
    );
  });

  it('should send owners and reviewers as EntityReference arrays', () => {
    const owner = reference({ id: 'u1', type: 'user', name: 'alice' });
    const reviewer = reference({ id: 't1', type: 'team', name: 'team-a' });

    const payload = transformMetricFormData(
      baseValues({ owners: [item(owner)], reviewers: [item(reviewer)] })
    );

    expect(payload.owners).toEqual([owner]);
    expect(payload.reviewers).toEqual([reviewer]);
  });

  it('should send domains and relatedMetrics as name arrays', () => {
    const domain = reference({
      id: 'd1',
      type: 'domain',
      name: 'sales',
      fullyQualifiedName: 'Sales.Domain',
    });
    const related = reference({
      id: 'm1',
      type: 'metric',
      name: 'cost',
      fullyQualifiedName: 'group.cost',
    });

    const payload = transformMetricFormData(
      baseValues({
        domains: [item(domain)],
        relatedMetrics: [item(related)],
      })
    );

    expect(payload.domains).toEqual(['Sales.Domain']);
    expect(payload.relatedMetrics).toEqual(['group.cost']);
  });

  it('should map enum selects to their raw value', () => {
    const payload = transformMetricFormData(
      baseValues({
        metricType: item(MetricType.Count),
        granularity: item(MetricGranularity.Day),
      })
    );

    expect(payload.metricType).toBe(MetricType.Count);
    expect(payload.granularity).toBe(MetricGranularity.Day);
  });

  it('should include customUnitOfMeasurement only when the unit is Other', () => {
    const withOther = transformMetricFormData(
      baseValues({
        unitOfMeasurement: item(UnitOfMeasurement.Other),
        customUnitOfMeasurement: 'widgets',
      })
    );

    expect(withOther.unitOfMeasurement).toBe(UnitOfMeasurement.Other);
    expect(withOther.customUnitOfMeasurement).toBe('widgets');

    const withDollars = transformMetricFormData(
      baseValues({
        unitOfMeasurement: item(UnitOfMeasurement.Dollars),
        customUnitOfMeasurement: 'widgets',
      })
    );

    expect(withDollars.customUnitOfMeasurement).toBeUndefined();
  });

  it('should prefer the explicit parent FQN over the selected parent metric', () => {
    const payload = transformMetricFormData(
      baseValues({
        parentMetric: {
          id: 'ignored',
          label: 'ignored',
          value: {
            id: 'ignored',
            type: 'metric',
            name: 'ignored',
            fullyQualifiedName: 'ignored.metric',
          },
        },
      }),
      'parent.metric.fqn'
    );

    expect(payload.metricGroup).toBeUndefined();
    expect(payload.parent).toBe('parent.metric.fqn');
  });

  it('should set parent from the selected metric when there is no parent FQN', () => {
    const payload = transformMetricFormData(
      baseValues({
        parentMetric: {
          id: 'growth',
          label: 'Growth',
          value: {
            id: 'growth',
            type: 'metric',
            name: 'growth',
            fullyQualifiedName: 'growth',
          },
        },
      })
    );

    expect(payload.metricGroup).toBeUndefined();
    expect(payload.parent).toBe('growth');
  });

  it('should build the metric expression from language and trimmed code', () => {
    const payload = transformMetricFormData(
      baseValues({ language: item(Language.Java), code: '  return 1;  ' })
    );

    expect(payload.metricExpression).toEqual({
      language: Language.Java,
      code: 'return 1;',
    });
  });
});
