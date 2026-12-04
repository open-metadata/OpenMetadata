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
import { OwnerChip } from '../owner/owner-chip';
import { setOwnerRenderer } from '../owner/owner-renderer';
import { USER_AVATAR_CLASSES } from '../owner/owner-utils';
import { UserAvatar } from './user-avatar';
import { UserBadge } from './user-badge';

const avatarHue = (element: Element | null) =>
  (element as HTMLElement | null)?.style.getPropertyValue('--avatar-hue');

describe('UserAvatar', () => {
  it.each([
    [20, 'tw:size-5'],
    [24, 'tw:size-6'],
    [32, 'tw:size-8'],
  ] as const)('renders the %ipx size', (size, sizeClass) => {
    render(<UserAvatar data-testid="avatar" name="Keya" size={size} />);

    expect(screen.getByTestId('avatar')).toHaveClass(sizeClass);
  });

  it('names the user on hover and shows their initial', () => {
    render(<UserAvatar name="Karthick Sharan" />);

    const avatar = screen.getByRole('img', { name: 'Karthick Sharan' });

    expect(avatar).toHaveAttribute('title', 'Karthick Sharan');
    expect(avatar).toHaveTextContent(/^K$/);
  });

  it('gives a person the same colour and initial as their OwnerChip', () => {
    render(
      <>
        <UserAvatar data-testid="avatar" name="Karthick Sharan" />
        <OwnerChip
          interactive={false}
          owner={{
            id: 'u1',
            name: 'karthick',
            displayName: 'Karthick Sharan',
            type: 'user',
          }}
        />
      </>
    );

    const avatar = screen.getByTestId('avatar');
    const ownerAvatar = screen
      .getByTestId('Karthick Sharan')
      .querySelector('[style]');

    expect(avatar).toHaveClass(...USER_AVATAR_CLASSES.split(' '));
    expect(avatarHue(avatar)).toBe(avatarHue(ownerAvatar));
    expect(avatar).toHaveTextContent('K');
    expect(ownerAvatar).toHaveTextContent('K');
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
    expect(avatarHue(avatar)).toBe('');
  });
});

describe('UserBadge', () => {
  afterEach(() => setOwnerRenderer(undefined));

  it("shows a person's initial and full name, with no native tooltip", () => {
    render(<UserBadge data-testid="badge" name="Karthick Sharan" />);

    const badge = screen.getByTestId('badge');

    expect(badge).toHaveTextContent('KKarthick Sharan');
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
