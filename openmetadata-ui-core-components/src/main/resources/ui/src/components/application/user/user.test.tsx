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
import {
  getUserColorClasses,
  getUserInitials,
  UserAvatar,
} from './user-avatar';
import { UserAvatarStack } from './user-avatar-stack';
import { UserBadge } from './user-badge';

describe('getUserInitials', () => {
  it('takes the first letters of the first and last word', () => {
    expect(getUserInitials('Pere Miquel Brull')).toBe('PB');
    expect(getUserInitials('Karthick Sharan')).toBe('KS');
  });

  it('takes one letter from a one-word name, in capitals', () => {
    expect(getUserInitials('Keya')).toBe('K');
    expect(getUserInitials('admin')).toBe('A');
  });
});

describe('getUserColorClasses', () => {
  it('gives a name one design colour: 100/700, with 950/300 in dark mode', () => {
    const colour = getUserColorClasses('Karthick Sharan');

    expect(getUserColorClasses('Karthick Sharan')).toBe(colour);
    expect(colour).toMatch(
      /tw:bg-([a-z-]+)-100 tw:text-\1-700 .*tw:dark:bg-\1-950 tw:dark:text-\1-300/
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

  it('names the user on hover and shows their initials', () => {
    render(<UserAvatar name="Karthick Sharan" />);

    const avatar = screen.getByRole('img', { name: 'Karthick Sharan' });

    expect(avatar).toHaveAttribute('title', 'Karthick Sharan');
    expect(avatar).toHaveTextContent(/^KS$/);
  });

  it('shows the agent icon instead of an initial', () => {
    render(
      <UserAvatar data-testid="avatar" name="Glossary Agent" variant="agent" />
    );

    const avatar = screen.getByTestId('avatar');

    expect(avatar).not.toHaveTextContent('G');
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

    const avatar = screen.getByTestId('avatar');

    expect(avatar).toHaveClass(
      'tw:bg-utility-gray-100',
      'tw:text-utility-gray-600'
    );
  });
});

describe('UserBadge', () => {
  afterEach(() => setOwnerRenderer(undefined));

  it("shows a person's initial and full name, with no native tooltip", () => {
    render(<UserBadge data-testid="badge" name="Karthick Sharan" />);

    const badge = screen.getByTestId('badge');

    expect(badge).toHaveTextContent('KSKarthick Sharan');
    expect(badge).not.toHaveAttribute('title');
  });

  it.each([
    ['sm', 'tw:size-5'],
    ['md', 'tw:size-6'],
    ['lg', 'tw:size-8'],
  ] as const)(
    'uses the matching avatar for the %s size',
    (size, avatarClass) => {
      render(<UserBadge data-testid="badge" name="Keya" size={size} />);

      expect(
        screen.getByTestId('badge').querySelector(`.${CSS.escape(avatarClass)}`)
      ).toBeInTheDocument();
    }
  );

  it('opens the registered user card for a person with a user reference', () => {
    setOwnerRenderer((owner, chip) => (
      <div data-testid={`card-${owner.id}-${owner.name}`}>{chip}</div>
    ));
    render(
      <UserBadge
        name="Karthick Sharan"
        user={{ id: 'u1', name: 'karthick.sharan' }}
      />
    );

    expect(screen.getByTestId('card-u1-karthick.sharan')).toHaveTextContent(
      'Karthick Sharan'
    );
  });

  it.each([
    ['an agent', { variant: 'agent' as const }],
    ['a deactivated account', { variant: 'deactivated' as const }],
    ['a non-interactive badge', { interactive: false }],
    ['a badge without a user reference', { user: undefined }],
  ])('opens no user card for %s', (_, props) => {
    setOwnerRenderer((_owner, chip) => <div data-testid="card">{chip}</div>);
    render(
      <UserBadge
        name="Someone"
        user={{ id: 'u2', name: 'someone' }}
        {...props}
      />
    );

    expect(screen.queryByTestId('card')).not.toBeInTheDocument();
  });
});

describe('UserAvatarStack', () => {
  const people = ['Shrabanti Paul', 'Karthick Sharan', 'Vishnu Jain'].map(
    (name) => ({ name })
  );

  it('shows up to three avatars with no count', () => {
    render(<UserAvatarStack data-testid="stack" users={people} />);

    expect(screen.getAllByRole('img')).toHaveLength(3);
    expect(
      screen.queryByTestId('user-avatar-stack-count')
    ).not.toBeInTheDocument();
  });

  it('collapses the rest into a count', () => {
    render(
      <UserAvatarStack
        users={[...people, { name: 'Karan Hotchandani' }, { name: 'Keya' }]}
      />
    );

    expect(screen.getAllByRole('img')).toHaveLength(3);
    expect(screen.getByTestId('user-avatar-stack-count')).toHaveTextContent(
      '+2'
    );
  });

  it('puts agents first and deactivated accounts last', () => {
    render(
      <UserAvatarStack
        users={[
          { name: 'Former Member', variant: 'deactivated' },
          { name: 'Shrabanti Paul' },
          { name: 'Glossary Agent', variant: 'agent' },
        ]}
      />
    );

    expect(
      screen.getAllByRole('img').map((avatar) => avatar.getAttribute('title'))
    ).toEqual(['Glossary Agent', 'Shrabanti Paul', 'Former Member']);
  });
});
