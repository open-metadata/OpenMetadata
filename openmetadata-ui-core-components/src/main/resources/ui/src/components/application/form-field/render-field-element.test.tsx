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
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ReactNode } from 'react';
import { FormProvider, useForm } from 'react-hook-form';
import { describe, expect, it, vi } from 'vitest';
import { Field } from './form-field';
import { FieldTypes } from './form-field.types';

const ITEMS = [{ id: 'alice', label: 'Alice' }];

const FormWrapper = ({ children }: { children: ReactNode }) => {
  const methods = useForm();

  return <FormProvider {...methods}>{children}</FormProvider>;
};

const renderAsyncSelect = (props: Record<string, unknown>) =>
  render(
    <FormWrapper>
      <Field
        field={{
          name: 'owner',
          label: 'Owner',
          type: FieldTypes.ASYNC_SELECT,
          props: { items: ITEMS, ...props },
        }}
      />
    </FormWrapper>
  );

describe('renderFieldElement – async select filtering', () => {
  it('keeps the loaded items while a remote search is typed', async () => {
    renderAsyncSelect({ onSearchChange: vi.fn() });

    await userEvent.type(screen.getByRole('combobox'), 'zzz');

    expect(
      await screen.findByRole('option', { name: 'Alice' })
    ).toBeInTheDocument();
  });

  it('filters locally when the field does not search remotely', async () => {
    renderAsyncSelect({});

    await userEvent.type(screen.getByRole('combobox'), 'zzz');

    expect(
      screen.queryByRole('option', { name: 'Alice' })
    ).not.toBeInTheDocument();
  });
});

describe('renderFieldElement – accessible name', () => {
  const renderField = (label: ReactNode, placeholder?: string) =>
    render(
      <FormWrapper>
        <Field
          field={{
            id: 'owner',
            name: 'owner',
            label,
            placeholder,
            type: FieldTypes.TEXT,
          }}
        />
      </FormWrapper>
    );

  it('names the field by a string label, not its placeholder', () => {
    renderField('Owner', 'Enter value');

    expect(screen.getByRole('textbox', { name: 'Owner' })).toBeInTheDocument();
  });

  it('names the field by its visible label when the label is not a string', () => {
    renderField(
      <>
        Owner <span>Team</span>
      </>,
      'Enter value'
    );

    expect(
      screen.getByRole('textbox', { name: 'Owner Team' })
    ).toBeInTheDocument();
  });

  it('falls back to the placeholder when the label is empty', () => {
    renderField('', 'Enter value');

    expect(
      screen.getByRole('textbox', { name: 'Enter value' })
    ).toBeInTheDocument();
  });
});
