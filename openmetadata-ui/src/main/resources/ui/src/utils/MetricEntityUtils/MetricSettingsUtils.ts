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
import type { MetricSettings } from '../../generated/api/configuration/appConfiguration';
import {
  UnitOfMeasurement,
  type Metric,
} from '../../generated/entity/data/metric';
import { getMetricEnumLabel } from './MetricDisplayUtils';

export const metricOption = (t: TFunction, value: string) => ({
  id: value,
  value,
  label: getMetricEnumLabel(t, value),
});

const builtInUnits = Object.values(UnitOfMeasurement);

export const getUnitChoices = (t: TFunction, customUnits: string[] = []) => {
  const options = builtInUnits
    .filter((unit) => unit !== UnitOfMeasurement.Other)
    .map((unit) => metricOption(t, unit));
  options.splice(builtInUnits.indexOf(UnitOfMeasurement.Dollars) + 1, 0, {
    id: 'EUR',
    value: 'EUR',
    label: t('label.euros'),
  });
  const other = metricOption(t, UnitOfMeasurement.Other);
  const names = new Set([
    ...builtInUnits.map((unit) => unit.toLowerCase()),
    'euros',
    'euros (eur)',
    'eur',
    '__none__',
  ]);
  let duplicate: string | undefined;
  for (const name of customUnits) {
    const value = name.trim();
    if (value && !names.has(value.toLowerCase())) {
      options.push({ id: value, value, label: value });
      names.add(value.toLowerCase());
    } else {
      duplicate = value;
    }
  }

  return { options: [...options, other], duplicate };
};

export const getUnitOptions = (t: TFunction, customUnits?: string[]) =>
  getUnitChoices(t, customUnits).options;

export const getSelectedUnit = (
  metric: Metric,
  options: ReturnType<typeof getUnitOptions>
) => {
  const custom = metric.customUnitOfMeasurement;
  if (
    metric.unitOfMeasurement === UnitOfMeasurement.Other &&
    custom &&
    !builtInUnits.some((value) => value === custom) &&
    options.some((option) => option.value === custom)
  ) {
    return custom;
  }

  return metric.unitOfMeasurement;
};

export const getMetricDefaults = (t: TFunction, settings?: MetricSettings) => ({
  metricType: settings?.defaultType
    ? metricOption(t, settings.defaultType)
    : null,
  granularity: settings?.defaultGranularity
    ? metricOption(t, settings.defaultGranularity)
    : null,
  unitOfMeasurement:
    getUnitOptions(t, settings?.customUnits).find(
      ({ value }) =>
        value !== UnitOfMeasurement.Other && value === settings?.defaultUnit
    ) ?? null,
});

export const getUnitPayload = (
  value: string | undefined,
  customUnit: string
) => {
  const builtIn = builtInUnits.find((unit) => unit === value);

  if (value && !builtIn) {
    return {
      unitOfMeasurement: UnitOfMeasurement.Other,
      customUnitOfMeasurement: value,
    };
  }

  return {
    unitOfMeasurement: builtIn,
    customUnitOfMeasurement:
      builtIn === UnitOfMeasurement.Other
        ? customUnit.trim() || undefined
        : undefined,
  };
};
