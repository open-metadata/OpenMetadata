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

import { ADDITIONAL_PROPERTY_FLAG } from '@rjsf/utils';
import {
  getWidgetAriaProps,
  getWidgetHint,
  getWidgetLabel,
} from './coreWidgetUtils';

describe('coreWidgetUtils', () => {
  it('prefers raw errors over help text and schema description', () => {
    expect(
      getWidgetHint({
        options: {
          help: 'Helpful text',
        },
        rawErrors: ['Validation error'],
        schema: {
          description: 'Schema description',
        },
      } as never)
    ).toBe('Validation error');

    expect(
      getWidgetHint({
        options: {
          help: 'Helpful text',
        },
        rawErrors: [],
        schema: {
          description: 'Schema description',
        },
      } as never)
    ).toBe('Helpful text');

    expect(
      getWidgetHint({
        options: {},
        rawErrors: [],
        schema: {
          description: 'Schema description',
        },
      } as never)
    ).toBe('Schema description');
  });

  it('hides labels only when hideLabel is true', () => {
    expect(
      getWidgetLabel({
        hideLabel: true,
        label: 'rawFieldName',
      } as never)
    ).toBeUndefined();

    expect(
      getWidgetLabel({
        hideLabel: false,
        label: 'Raw Field Name',
      } as never)
    ).toBe('Raw Field Name');
  });

  it('hides the label of a map entry, whose key is already shown beside it', () => {
    expect(
      getWidgetLabel({
        hideLabel: false,
        label: 'bq_catalog',
        schema: { type: 'string', [ADDITIONAL_PROPERTY_FLAG]: true },
      } as never)
    ).toBeUndefined();
  });

  it('names a map entry value by its key and leaves other fields alone', () => {
    expect(
      getWidgetAriaProps({
        label: 'bq_catalog',
        schema: { type: 'string', [ADDITIONAL_PROPERTY_FLAG]: true },
      } as never)
    ).toEqual({ 'aria-label': 'bq_catalog' });

    expect(
      getWidgetAriaProps({
        label: 'catalogMapping',
        schema: { type: 'string' },
      } as never)
    ).toEqual({});
  });

  it('names a field whose visible label is hidden by its parent', () => {
    expect(
      getWidgetAriaProps({
        hideLabel: true,
        label: 'Client Secret',
        schema: { type: 'string' },
      } as never)
    ).toEqual({ 'aria-label': 'Client Secret' });

    expect(
      getWidgetAriaProps({
        hideLabel: true,
        label: 'clientSecret',
        schema: { type: 'string' },
      } as never)
    ).toEqual({ 'aria-label': 'Client Secret' });

    expect(
      getWidgetAriaProps({
        hideLabel: true,
        label: '',
        schema: { type: 'string' },
      } as never)
    ).toEqual({});
  });

  it('formats raw camelCase labels and preserves display labels', () => {
    expect(
      getWidgetLabel({
        hideLabel: false,
        label: 'storedProcedureFilterPattern',
      } as never)
    ).toBe('Stored Procedure Filter Pattern');

    expect(
      getWidgetLabel({
        hideLabel: false,
        label: 'label.stored-procedure-filter-pattern',
      } as never)
    ).toBe('label.stored-procedure-filter-pattern');

    expect(
      getWidgetLabel({
        hideLabel: false,
        label: 'Stored procedure filter pattern',
      } as never)
    ).toBe('Stored procedure filter pattern');
  });

  it('preserves connector acronyms in raw camelCase labels', () => {
    expect(
      getWidgetLabel({
        hideLabel: false,
        label: 's3Config',
      } as never)
    ).toBe('S3 Config');

    expect(
      getWidgetLabel({
        hideLabel: false,
        label: 'awsSecretAccessKey',
      } as never)
    ).toBe('AWS Secret Access Key');

    expect(
      getWidgetLabel({
        hideLabel: false,
        label: 'apiUrl',
      } as never)
    ).toBe('API URL');
  });
});
