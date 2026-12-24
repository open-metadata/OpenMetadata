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
import Form from '@rjsf/core';
import { RJSFSchema } from '@rjsf/utils';
import validator from '@rjsf/validator-ajv8';
import { describe, expect, it } from 'vitest';
import { render } from 'vitest-browser-react';
import { page } from 'vitest/browser';

// @rjsf merges allOf through json-schema-merge-allof, a CommonJS package that
// requires real lodash. When the build hands it lodash-es, the merge throws,
// @rjsf drops allOf, and these fields never render (#40809).
const schema: RJSFSchema = {
  type: 'object',
  allOf: [
    { properties: { clientId: { type: 'string', title: 'Client ID' } } },
    {
      properties: { authority: { type: 'string', title: 'Authority' } },
      required: ['authority'],
    },
  ],
};

describe('Schema form with allOf', () => {
  it('renders the fields of every allOf subschema', async () => {
    await render(<Form schema={schema} validator={validator} />);

    await expect.element(page.getByLabelText('Client ID')).toBeVisible();
    await expect.element(page.getByLabelText('Authority*')).toBeVisible();
  });
});
