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
import { createRef } from 'react';
import { describe, expect, it } from 'vitest';
import { Input } from './input';
import { PasswordInput } from './password-input';

describe('Input', () => {
  it('drops its own border when borderless', () => {
    const { rerender } = render(<Input label="Search" />);
    // The border is drawn on the group that wraps the input.
    const group = () =>
      screen
        .getByRole('textbox', { name: /Search/ })
        .closest('[role="presentation"]');

    expect(group()).not.toHaveClass('tw:outline-0');

    rerender(<Input borderless label="Search" />);

    expect(group()).toHaveClass('tw:outline-0', 'tw:bg-transparent');
  });

  it('keeps the focus outline on a borderless field for keyboard focus', async () => {
    render(<Input borderless label="Search" />);
    const group = screen
      .getByRole('textbox', { name: /Search/ })
      .closest('[role="presentation"]');

    await userEvent.tab();

    expect(group).not.toHaveClass('tw:outline-0');
    expect(group).toHaveClass('tw:outline-brand');
  });

  it('greys the input text when the field is disabled', () => {
    render(<Input isDisabled label="Service name" value="mysql_sample" />);

    expect(screen.getByRole('textbox', { name: /Service name/ })).toHaveClass(
      'tw:text-disabled'
    );
  });

  it('marks an invalid field on the input and shows the invalid icon', () => {
    const { container } = render(<Input isInvalid label="Display name" />);

    expect(
      screen.getByRole('textbox', { name: /Display name/ })
    ).toHaveAttribute('aria-invalid', 'true');
    expect(
      container.querySelector('.tw\\:text-fg-error-secondary')
    ).not.toBeNull();
  });

  it('keeps the help tooltip beside the invalid icon', () => {
    const { container } = render(
      <Input isInvalid label="Display name" tooltip="Shown to every user" />
    );

    const errorIcon = container.querySelector('.tw\\:text-fg-error-secondary');
    const helpTrigger = container.querySelector('.tw\\:right-9');

    expect(errorIcon).not.toBeNull();
    expect(helpTrigger).not.toBeNull();
    expect(helpTrigger?.querySelector('svg')).not.toBeNull();
    expect(screen.getByRole('textbox', { name: /Display name/ })).toHaveClass(
      'tw:pr-15'
    );
  });

  it('forwards its ref to the native input', () => {
    const ref = createRef<HTMLInputElement>();
    render(<Input label="Display name" ref={ref} />);

    expect(ref.current).toBe(
      screen.getByRole('textbox', { name: /Display name/ })
    );
  });

  it('keeps the placeholder as the name when aria-label is passed as undefined', () => {
    render(<Input aria-label={undefined} placeholder="Search" />);

    expect(screen.getByRole('textbox', { name: 'Search' })).toBeInTheDocument();
  });
});

describe('PasswordInput', () => {
  it('forwards its ref to the native input', () => {
    const ref = createRef<HTMLInputElement>();
    render(<PasswordInput label="Password" ref={ref} />);

    expect(ref.current).toBeInstanceOf(HTMLInputElement);
    expect(ref.current).toHaveAttribute('type', 'password');
  });

  it('names the field by its visible label', () => {
    render(<PasswordInput label="Password" />);

    expect(screen.getByLabelText(/^Password/)).toHaveAttribute(
      'type',
      'password'
    );
  });

  it('uses an explicit aria-label alone, not joined with its visible label', () => {
    render(<PasswordInput aria-label="Secret" label="Client Secret" />);

    expect(
      screen.getByLabelText('Secret', { exact: true })
    ).not.toHaveAttribute('aria-labelledby');
  });

  it('keeps the placeholder as the name when aria-label is passed as undefined', () => {
    render(<PasswordInput aria-label={undefined} placeholder="Secret" />);

    expect(screen.getByLabelText('Secret')).toHaveAttribute('type', 'password');
  });
});
