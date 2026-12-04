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
import { describe, expect, it } from 'vitest';
import { getUserColorClasses, getUserInitials, UserChip } from './user-chip';

describe('getUserInitials', () => {
  it('takes the first letters of the first and last word', () => {
    expect(getUserInitials('Pere Miquel Brull')).toBe('PB');
    expect(getUserInitials('Karthick Sharan')).toBe('KS');
  });

  it('takes one letter from a one-word name, in capitals', () => {
    expect(getUserInitials('Keya')).toBe('K');
    expect(getUserInitials('admin')).toBe('A');
  });

  it('returns nothing for a blank name', () => {
    expect(getUserInitials('  ')).toBe('');
  });
});

describe('getUserColorClasses', () => {
  it('gives the same key the same colour', () => {
    expect(getUserColorClasses('user-1')).toBe(getUserColorClasses('user-1'));
  });

  it('uses a 100 background with 700 text', () => {
    expect(getUserColorClasses('user-1')).toMatch(
      /tw:bg-utility-[a-z-]+-100 tw:text-utility-[a-z-]+-700/
    );
  });
});

describe('UserChip', () => {
  it("shows a person's initials and full name", () => {
    render(<UserChip data-testid="chip" name="Karthick Sharan" />);

    const chip = screen.getByTestId('chip');

    expect(chip).toHaveTextContent('KS');
    expect(chip).toHaveTextContent('Karthick Sharan');
    expect(chip).toHaveAttribute('title', 'Karthick Sharan');
  });

  it('shows the agent icon instead of initials for an agent', () => {
    render(
      <UserChip data-testid="chip" name="Glossary Agent" variant="agent" />
    );

    const chip = screen.getByTestId('chip');

    expect(chip).toHaveTextContent('Glossary Agent');
    expect(chip).not.toHaveTextContent('GA');
    expect(chip.querySelector('svg')).toBeInTheDocument();
  });
});
