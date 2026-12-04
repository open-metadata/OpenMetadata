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
import { afterEach, describe, expect, it } from 'vitest';
import { setOwnerRenderer } from '../owner/owner-renderer';
import { UserAvatar } from './user-avatar';
import { UserChip } from './user-chip';
import {
  DEACTIVATED_USER_COLOR,
  getUserColorClasses,
  getUserInitials,
} from './user.utils';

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
  it('gives the same key the same 100/700 colour', () => {
    const colour = getUserColorClasses('user-1');

    expect(getUserColorClasses('user-1')).toBe(colour);
    expect(colour).toMatch(
      /tw:bg-utility-[a-z-]+-100 tw:text-utility-[a-z-]+-700/
    );
  });
});

describe('UserAvatar', () => {
  it.each([
    [20, 'tw:size-5'],
    [24, 'tw:size-6'],
    [32, 'tw:size-8'],
  ] as const)('renders the %ipx size', (size, sizeClass) => {
    render(<UserAvatar data-testid="avatar" name="Keya" size={size} />);

    expect(screen.getByTestId('avatar')).toHaveClass(sizeClass);
  });

  it('names the user on hover', () => {
    render(<UserAvatar name="Karthick Sharan" />);

    const avatar = screen.getByRole('img', { name: 'Karthick Sharan' });

    expect(avatar).toHaveAttribute('title', 'Karthick Sharan');
    expect(avatar).toHaveTextContent('KS');
  });

  it('shows the agent icon instead of initials', () => {
    render(
      <UserAvatar data-testid="avatar" name="Glossary Agent" variant="agent" />
    );

    const avatar = screen.getByTestId('avatar');

    expect(avatar).not.toHaveTextContent('GA');
    expect(avatar.querySelector('svg')).toBeInTheDocument();
  });

  it('keeps a deactivated account grey', () => {
    render(
      <UserAvatar
        data-testid="avatar"
        name="Former Member"
        variant="deactivated"
      />
    );

    expect(screen.getByTestId('avatar').className).toContain(
      DEACTIVATED_USER_COLOR
    );
  });
});

describe('UserChip', () => {
  afterEach(() => setOwnerRenderer(undefined));

  it("shows a person's initials and full name", () => {
    render(<UserChip data-testid="chip" name="Karthick Sharan" />);

    const chip = screen.getByTestId('chip');

    expect(chip).toHaveTextContent('KS');
    expect(chip).toHaveTextContent('Karthick Sharan');
    expect(chip).toHaveAttribute('title', 'Karthick Sharan');
  });

  it.each([
    ['sm', 'tw:size-5'],
    ['md', 'tw:size-6'],
    ['lg', 'tw:size-8'],
  ] as const)(
    'uses the matching avatar for the %s size',
    (size, avatarClass) => {
      render(<UserChip data-testid="chip" name="Keya" size={size} />);

      expect(
        screen.getByTestId('chip').querySelector(`.${CSS.escape(avatarClass)}`)
      ).toBeInTheDocument();
    }
  );

  it('opens the registered user card for a person with a user name', () => {
    setOwnerRenderer((owner, chip) => (
      <div data-testid={`card-${owner.name}`}>{chip}</div>
    ));
    render(<UserChip name="Karthick Sharan" userName="karthick.sharan" />);

    expect(screen.getByTestId('card-karthick.sharan')).toHaveTextContent(
      'Karthick Sharan'
    );
  });

  it.each([
    ['an agent', { variant: 'agent' as const }],
    ['a deactivated account', { variant: 'deactivated' as const }],
    ['a non-interactive chip', { interactive: false }],
  ])('opens no user card for %s', (_, props) => {
    setOwnerRenderer((owner, chip) => <div data-testid="card">{chip}</div>);
    render(<UserChip name="Someone" userName="someone" {...props} />);

    expect(screen.queryByTestId('card')).not.toBeInTheDocument();
  });
});
