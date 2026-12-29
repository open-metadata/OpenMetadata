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

import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { useIsAiMode } from '../../../../../../hooks/useAppMode';
import {
  getRbacPreferences,
  setPolicyEnforcement,
} from '../../../../../../rest/rbacPreferencesAPI';
import { showErrorToast } from '../../../../../../utils/ToastUtils';
import PolicyEnforcementSection from './PolicyEnforcementSection';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string, params?: Record<string, unknown>) =>
      params ? `${key} ${JSON.stringify(params)}` : key,
  }),
}));

jest.mock('../../../../../../rest/rbacPreferencesAPI', () => ({
  getRbacPreferences: jest.fn(),
  setPolicyEnforcement: jest.fn(),
}));

jest.mock('../../../../../../hooks/useAppMode', () => ({
  useIsAiMode: jest.fn(),
}));

jest.mock('../../../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

const input = (surface: string) =>
  screen
    .getByTestId(`policy-enforcement-${surface}-switch`)
    .querySelector('input') as HTMLInputElement;

describe('PolicyEnforcementSection', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (useIsAiMode as jest.Mock).mockReturnValue(true);
    (getRbacPreferences as jest.Mock).mockResolvedValue({
      policyEnforcement: {
        search: { enabled: true },
        knowledgeGraph: { enabled: false },
        listApis: { enabled: false },
      },
    });
  });

  it('shows the stored toggles and counts the enforced surfaces', async () => {
    render(<PolicyEnforcementSection />);

    await waitFor(() => expect(input('search')).toBeChecked());

    expect(input('knowledgeGraph')).not.toBeChecked();
    expect(input('listApis')).not.toBeChecked();
    expect(
      screen.queryByTestId('policy-enforcement-search-status')
    ).not.toBeInTheDocument();
    expect(screen.getByTestId('policy-enforcement-count')).toHaveTextContent(
      'message.n-of-m-enforced {"count":1,"total":3}'
    );
  });

  it('preserves classic status badges and endpoint references', async () => {
    (useIsAiMode as jest.Mock).mockReturnValue(false);
    render(<PolicyEnforcementSection />);
    await waitFor(() => expect(input('search')).toBeChecked());

    expect(
      screen.getByTestId('policy-enforcement-search-status')
    ).toHaveTextContent('label.enforced');
    expect(screen.getByTestId('policy-enforcement-search')).toHaveTextContent(
      '/api/v1/search/query'
    );
  });

  it.each([
    { isAiMode: true, searchEnforced: false, warnings: 1 },
    { isAiMode: true, searchEnforced: true, warnings: 0 },
    { isAiMode: false, searchEnforced: false, warnings: 0 },
  ])(
    'warns in AI mode while search is not enforced: %o',
    async ({ isAiMode, searchEnforced, warnings }) => {
      (useIsAiMode as jest.Mock).mockReturnValue(isAiMode);
      (getRbacPreferences as jest.Mock).mockResolvedValue({
        policyEnforcement: { search: { enabled: searchEnforced } },
      });
      render(<PolicyEnforcementSection />);
      await waitFor(() => expect(input('search')).toBeEnabled());

      expect(
        screen.queryAllByText('message.search-enforcement-off')
      ).toHaveLength(warnings);
    }
  );

  it('keeps every toggle disabled until the preferences load', () => {
    (getRbacPreferences as jest.Mock).mockReturnValue(new Promise(() => {}));
    render(<PolicyEnforcementSection />);

    expect(input('search')).toBeDisabled();
    expect(input('listApis')).toBeDisabled();
  });

  it('switches only the surface that was toggled', async () => {
    (setPolicyEnforcement as jest.Mock).mockResolvedValue({
      policyEnforcement: {
        search: { enabled: true },
        knowledgeGraph: { enabled: false },
        listApis: { enabled: true },
      },
    });
    render(<PolicyEnforcementSection />);
    await waitFor(() => expect(input('listApis')).toBeEnabled());

    fireEvent.click(input('listApis'));

    await waitFor(() => expect(input('listApis')).toBeChecked());

    expect(setPolicyEnforcement).toHaveBeenCalledWith('listApis', true);
    expect(screen.getByTestId('policy-enforcement-count')).toHaveTextContent(
      '{"count":2,"total":3}'
    );
  });

  it('toasts and keeps the stored value when a switch fails', async () => {
    (setPolicyEnforcement as jest.Mock).mockRejectedValue(new Error('boom'));
    render(<PolicyEnforcementSection />);
    await waitFor(() => expect(input('knowledgeGraph')).toBeEnabled());

    fireEvent.click(input('knowledgeGraph'));

    await waitFor(() => expect(showErrorToast).toHaveBeenCalled());

    expect(input('knowledgeGraph')).not.toBeChecked();
  });
});
