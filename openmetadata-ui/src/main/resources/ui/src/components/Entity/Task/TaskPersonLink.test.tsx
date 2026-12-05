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
import { MemoryRouter } from 'react-router-dom';
import {
  AI_APP_MODE,
  DEFAULT_APP_MODE,
} from '../../../constants/appMode.constants';
import { useAppModeStore } from '../../../hooks/useAppMode';
import TaskPersonLink from './TaskPersonLink';

it('links a person and a team to their canonical profile routes', () => {
  render(
    <MemoryRouter>
      <TaskPersonLink
        reference={{
          id: 'one',
          type: 'user',
          name: 'governor',
          displayName: 'Governor',
        }}
      />
      <TaskPersonLink
        reference={{
          id: 'two',
          type: 'team',
          name: 'governance',
          fullyQualifiedName: 'governance',
          displayName: 'Governance',
        }}
      />
    </MemoryRouter>
  );

  expect(screen.getByRole('link', { name: 'Governor' })).toHaveAttribute(
    'href',
    '/users/governor'
  );
  expect(screen.getByRole('link', { name: 'Governance' })).toHaveAttribute(
    'href',
    '/settings/members/teams/governance'
  );
  expect(screen.getByRole('link', { name: 'Governor' })).not.toHaveAttribute(
    'target'
  );
  expect(screen.getByRole('link', { name: 'Governance' })).not.toHaveAttribute(
    'target'
  );
});

it('opens opted-in profile links in a new tab without copying the AI review route', () => {
  useAppModeStore.getState().setMode(AI_APP_MODE);

  try {
    render(
      <MemoryRouter initialEntries={['/tasks/task-one?fullscreen=true']}>
        <TaskPersonLink
          openInNewTab
          reference={{
            id: 'one',
            type: 'user',
            name: 'governor+review',
            displayName: 'Governor',
          }}
        />
      </MemoryRouter>
    );

    const link = screen.getByRole('link', { name: 'Governor' });

    expect(link).toHaveAttribute('href', '/#members/user/governor%2Breview');
    expect(link).toHaveAttribute('target', '_blank');
    expect(link).toHaveAttribute('rel', 'noopener noreferrer');
    expect(link).toHaveAttribute('aria-description');
  } finally {
    useAppModeStore.getState().setMode(DEFAULT_APP_MODE);
  }
});

it('does not link deleted references or references without an address', () => {
  render(
    <MemoryRouter>
      <TaskPersonLink
        reference={{
          id: 'one',
          type: 'user',
          name: 'governor',
          displayName: 'Deleted Governor',
          deleted: true,
        }}
      />
      <TaskPersonLink
        reference={{
          id: 'two',
          type: 'user',
          displayName: 'Unaddressable User',
        }}
      />
    </MemoryRouter>
  );

  expect(screen.getByText(/Deleted Governor/)).toBeInTheDocument();
  expect(screen.getByText(/Unaddressable User/)).toBeInTheDocument();
  expect(screen.queryByRole('link')).not.toBeInTheDocument();
});
