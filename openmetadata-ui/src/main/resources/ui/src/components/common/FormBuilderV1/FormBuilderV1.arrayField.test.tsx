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

import { ArrayFieldTemplateProps, RJSFSchema } from '@rjsf/utils';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { readFileSync } from 'fs';
import { join } from 'path';
import FormBuilderV1 from './FormBuilderV1';

jest.mock('react-i18next', () => {
  const formats: Record<string, string> = {
    'label.entity-number': '{{entity}} {{number}}',
    'label.item-number': '#{{number}}',
  };

  return {
    useTranslation: () => ({
      t: (key: string, options: Record<string, unknown> = {}) =>
        (formats[key] ?? key).replace(/{{(\w+)}}/g, (_, name: string) =>
          String(options[name])
        ),
    }),
  };
});

const schema: RJSFSchema = {
  type: 'object',
  definitions: {
    mapping: {
      title: 'Mapping',
      type: 'object',
      description: 'Matches one source asset to a service.',
      properties: {
        sourceType: { type: 'string' },
        targetService: { type: 'string' },
      },
    },
  },
  properties: {
    tags: { type: 'array', items: { type: 'string' } },
    mappings: {
      title: 'Mappings',
      type: 'array',
      items: { $ref: '#/definitions/mapping' },
    },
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

  it('titles a list of objects once and each item by its number, with its own remove button', () => {
    render(
      <FormBuilderV1
        hideFooter
        formData={{
          mappings: [
            { sourceType: 'sql_table', targetService: 'warehouse' },
            { sourceType: 'redshift_table', targetService: 'lake' },
          ],
        }}
        idSeparator="/"
        schema={schema}
      />
    );

    expect(screen.getByText('Mappings')).toBeInTheDocument();
    expect(screen.getByText('Mapping 1')).toBeInTheDocument();
    expect(screen.getByText('Mapping 2')).toBeInTheDocument();
    // The item description is shown once, for the list, not repeated on every item.
    expect(
      screen.getAllByText('Matches one source asset to a service.')
    ).toHaveLength(1);
    expect(screen.getByTestId('remove-item-0')).toBeInTheDocument();
    expect(screen.getByTestId('remove-item-1')).toBeInTheDocument();
    expect(screen.getByTestId('add-item-Mappings')).toBeInTheDocument();
  });

  it('adds a numbered card and removes the one asked for', async () => {
    render(
      <FormBuilderV1
        hideFooter
        formData={{
          mappings: [
            { sourceType: 'sql_table', targetService: 'warehouse' },
            { sourceType: 'redshift_table', targetService: 'lake' },
          ],
        }}
        idSeparator="/"
        schema={schema}
      />
    );

    await act(async () => {
      fireEvent.click(screen.getByTestId('add-item-Mappings'));
    });

    expect(screen.getByTestId('array-item-2')).toBeInTheDocument();
    expect(screen.getByText('Mapping 3')).toBeInTheDocument();

    await act(async () => {
      fireEvent.click(screen.getByTestId('remove-item-0'));
    });

    expect(screen.queryByDisplayValue('sql_table')).not.toBeInTheDocument();
    expect(screen.getByDisplayValue('redshift_table')).toBeInTheDocument();
    expect(screen.queryByTestId('array-item-2')).not.toBeInTheDocument();
  });

  it('numbers the items of a list whose objects have no title', () => {
    render(
      <FormBuilderV1
        hideFooter
        formData={{ rules: [{ pattern: 'a' }, { pattern: 'b' }] }}
        idSeparator="/"
        schema={{
          type: 'object',
          properties: {
            rules: {
              title: 'Rules',
              type: 'array',
              items: {
                type: 'object',
                properties: { pattern: { type: 'string' } },
              },
            },
          },
        }}
      />
    );

    expect(screen.getByText('#1')).toBeInTheDocument();
    expect(screen.getByText('#2')).toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'Rules' })).toBeInTheDocument();
  });

  it('says so when a list of objects is empty', () => {
    render(
      <FormBuilderV1
        hideFooter
        formData={{ mappings: [] }}
        idSeparator="/"
        schema={schema}
      />
    );

    expect(screen.getByText('label.no-entity-added')).toBeInTheDocument();
    expect(screen.queryByTestId('array-item-0')).not.toBeInTheDocument();
  });

  it('edits the MCP connection servers, an existing list of objects, through the same cards', async () => {
    // The real connection schema, read from the spec: JSON imports are stubbed in unit tests.
    const mcp = JSON.parse(
      readFileSync(
        join(
          __dirname,
          '../../../../../../../../../openmetadata-spec/src/main/resources/json/schema/entity/services/connections/mcp/mcpConnection.json'
        ),
        'utf8'
      )
    );

    render(
      <FormBuilderV1
        hideFooter
        formData={{
          servers: [{ name: 'docs', url: 'https://mcp.example.com' }],
        }}
        idSeparator="/"
        schema={{
          type: 'object',
          definitions: mcp.definitions,
          properties: { servers: mcp.properties.servers },
        }}
      />
    );

    expect(
      screen.getByRole('region', { name: 'Direct Server Connections' })
    ).toBeInTheDocument();
    expect(screen.getByDisplayValue('docs')).toBeInTheDocument();
    expect(
      screen.getByDisplayValue('https://mcp.example.com')
    ).toBeInTheDocument();

    await act(async () => {
      fireEvent.click(screen.getByTestId('add-item-Direct Server Connections'));
    });

    expect(screen.getByTestId('array-item-1')).toBeInTheDocument();
    expect(screen.getByDisplayValue('docs')).toBeInTheDocument();
  });

  it('keeps item titles when a form brings its own array template', () => {
    const PlainArrayTemplate = ({ items }: ArrayFieldTemplateProps) => (
      <div>
        {items.map((element) => (
          <div key={element.key}>{element.children}</div>
        ))}
      </div>
    );

    render(
      <FormBuilderV1
        hideFooter
        formData={{ mappings: [{ sourceType: 'sql_table' }] }}
        idSeparator="/"
        schema={schema}
        templates={{ ArrayFieldTemplate: PlainArrayTemplate }}
      />
    );

    expect(screen.getByText('Mapping')).toBeInTheDocument();
    expect(screen.queryByText('Mapping 1')).not.toBeInTheDocument();
  });
});
