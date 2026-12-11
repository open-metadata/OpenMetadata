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

import { RJSFSchema } from '@rjsf/utils';
import { render, screen } from '@testing-library/react';
import FormBuilderV1 from './FormBuilderV1';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

const schema: RJSFSchema = {
  type: 'object',
  definitions: {
    mapping: {
      type: 'object',
      properties: {
        sourceType: { type: 'string' },
        targetService: { type: 'string' },
      },
    },
  },
  properties: {
    tags: { type: 'array', items: { type: 'string' } },
    mappings: { type: 'array', items: { $ref: '#/definitions/mapping' } },
  },
};

describe('FormBuilderV1 array fields', () => {
  it('edits a list of objects item by item and a list of strings as chips', () => {
    render(
      <FormBuilderV1
        hideFooter
        formData={{
          tags: ['pii'],
          mappings: [{ sourceType: 'sql_table', targetService: 'warehouse' }],
        }}
        idSeparator="/"
        schema={schema}
      />
    );

    expect(screen.getByDisplayValue('sql_table')).toBeInTheDocument();
    expect(screen.getByDisplayValue('warehouse')).toBeInTheDocument();
    expect(screen.getByText('pii')).toBeInTheDocument();
  });
});
