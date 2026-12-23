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

import { FieldProps, UiSchema } from '@rjsf/utils';
import { fireEvent, render, screen } from '@testing-library/react';
import LayoutGridField from './LayoutGridField';

const mockSchemaField = jest.fn();

describe('LayoutGridField', () => {
  const baseProps = {
    name: 'root',
    schema: {
      type: 'object' as const,
      properties: {
        firstName: { type: 'string' as const },
        lastName: { type: 'string' as const },
        age: { type: 'integer' as const },
      },
      required: ['firstName'],
    },
    uiSchema: {
      firstName: { 'ui:placeholder': 'First name' },
      'ui:options': {
        className: 'grid-wrapper',
        rowClassName: 'default-row',
        rows: [
          {
            className: 'identity-row',
            columns: [
              {
                className: 'first-column',
                name: 'firstName',
                uiSchema: { 'ui:widget': 'text' },
              },
              {
                name: 'lastName',
              },
            ],
          },
        ],
        unplacedFieldsClassName: 'unplaced-fields',
      },
    },
    formData: {
      firstName: 'Ada',
      lastName: 'Lovelace',
      age: 36,
    },
    errorSchema: {
      firstName: { __errors: ['Required'] },
    },
    fieldPathId: { $id: 'root', path: [] },
    registry: {
      fields: {
        SchemaField: (props: Record<string, unknown>) => {
          mockSchemaField(props);

          return (
            <div data-testid={`field-${props.name as string}`}>
              <span>{props.name as string}</span>
              <span>{JSON.stringify(props.uiSchema)}</span>
              <button
                type="button"
                onClick={() =>
                  (
                    props.onChange as (
                      value: unknown,
                      path: unknown,
                      errorSchemaValue?: unknown,
                      fieldId?: string
                    ) => void
                  )(
                    'updated',
                    (props.fieldPathId as { path: unknown }).path,
                    { __errors: [] },
                    `${props.name}-id`
                  )
                }>
                update-{props.name as string}
              </button>
            </div>
          );
        },
      },
      formContext: {},
      globalFormOptions: { idPrefix: 'root', idSeparator: '/' },
      globalUiOptions: {},
      schemaUtils: {
        retrieveSchema: jest.fn((schema) => schema),
      },
    },
    disabled: false,
    readonly: false,
    hideError: false,
    onBlur: jest.fn(),
    onFocus: jest.fn(),
    onChange: jest.fn(),
  };

  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('renders configured rows and remaining unplaced fields', () => {
    const { container } = render(
      <LayoutGridField {...(baseProps as unknown as FieldProps)} />
    );

    expect(container.firstChild).toHaveClass('grid-wrapper');
    expect(screen.getByTestId('field-firstName')).toBeInTheDocument();
    expect(screen.getByTestId('field-lastName')).toBeInTheDocument();
    expect(screen.getByTestId('field-age')).toBeInTheDocument();
    expect(container.querySelector('.identity-row')).toBeInTheDocument();
    expect(container.querySelector('.unplaced-fields')).toBeInTheDocument();

    const firstFieldProps = mockSchemaField.mock.calls[0][0];

    expect(firstFieldProps.required).toBe(true);
    expect(firstFieldProps.uiSchema).toEqual({
      'ui:placeholder': 'First name',
      'ui:widget': 'text',
    });
  });

  it('gives each field its own path and passes its changes on to the form', () => {
    render(<LayoutGridField {...(baseProps as unknown as FieldProps)} />);

    expect(mockSchemaField.mock.calls[0][0].fieldPathId).toEqual({
      $id: 'root/firstName',
      path: ['firstName'],
    });

    fireEvent.click(screen.getByRole('button', { name: 'update-firstName' }));

    expect(baseProps.onChange).toHaveBeenCalledWith(
      'updated',
      ['firstName'],
      { __errors: [] },
      'firstName-id'
    );
  });

  it('spans a row title across the whole grid so fields start on the next line', () => {
    render(
      <LayoutGridField
        {...(baseProps as unknown as FieldProps)}
        uiSchema={
          {
            'ui:options': {
              rows: [
                {
                  title: 'Identity',
                  columns: [{ name: 'firstName' }, { name: 'lastName' }],
                },
              ],
            },
          } as unknown as UiSchema
        }
      />
    );

    const row = screen.getByTestId('field-firstName').parentElement
      ?.parentElement as HTMLElement;
    const titleCell = row.firstElementChild as HTMLElement;

    expect(row).toHaveClass('tw:md:grid-cols-2');
    expect(titleCell).toHaveClass('tw:col-span-full');
    expect(titleCell).toContainElement(
      screen.getByRole('heading', { name: 'Identity' })
    );
  });

  it('skips fields without a schema', () => {
    render(
      <LayoutGridField
        {...(baseProps as unknown as FieldProps)}
        schema={{
          type: 'object' as const,
          properties: {
            firstName: { type: 'string' as const },
          },
        }}
        uiSchema={
          {
            'ui:options': {
              rows: [
                {
                  columns: [{ name: 'missing' }, { name: 'firstName' }],
                },
              ],
            },
          } as unknown as UiSchema
        }
      />
    );

    expect(screen.getByTestId('field-firstName')).toBeInTheDocument();
    expect(screen.queryByTestId('field-missing')).not.toBeInTheDocument();
  });
});
