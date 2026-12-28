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

import { fireEvent, render, screen, within } from '@testing-library/react';
import { getPolicies, getRoles } from '../../../../../../rest/rolesAPIV1';
import AccessControlLanding from './AccessControlLanding';

jest.mock('../../../../../../hooks/authHooks', () => ({
  useAuth: () => ({ isAdminUser: true }),
}));
jest.mock('../../../../../../rest/rolesAPIV1', () => ({
  getPolicies: jest.fn(),
  getRoles: jest.fn(),
}));
jest.mock('./PolicyEnforcementSection', () => () => null);

describe('AI settings landing', () => {
  afterEach(() => {
    document.documentElement.classList.remove('dark-mode');
  });

  it.each([
    ['light', 'Enter'],
    ['dark', ' '],
  ])(
    'opens the keyboard-selected card and links a saved finding in %s mode',
    async (theme, key) => {
      document.documentElement.classList.toggle('dark-mode', theme === 'dark');
      (getRoles as jest.Mock).mockResolvedValue({
        data: [],
        paging: { total: 0 },
      });
      (getPolicies as jest.Mock).mockResolvedValue({
        data: [
          {
            name: 'Global',
            id: 'p',
            teams: [{ name: 'Organization' }],
            rules: [
              { operations: ['ViewAll'], effect: 'allow', resources: ['all'] },
            ],
          },
        ],
        paging: { total: 1 },
      });
      const navigate = jest.fn();
      render(<AccessControlLanding onNavigate={navigate} />);
      const cards = within(
        screen.getByTestId('access-control-landing')
      ).getAllByRole('button');

      expect(cards).toHaveLength(4);

      cards[0].focus();

      expect(cards[0]).toHaveFocus();

      fireEvent.keyDown(cards[0], { key });

      expect(navigate).toHaveBeenCalledWith({ type: 'permission-debugger' });

      fireEvent.click(await screen.findByText('Global'));

      expect(navigate).toHaveBeenCalledWith({
        type: 'policies-detail',
        fqn: 'Global',
        name: 'Global',
      });
    }
  );
});
