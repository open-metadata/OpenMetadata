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

import { renderHook, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { createElement, ReactNode } from 'react';
import { useAuth } from '../../../../hooks/authHooks';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { getDomainByName } from '../../../../rest/domainAPI';
import { useCanPublish } from './useCanPublish';

jest.mock('../../../../hooks/authHooks', () => ({ useAuth: jest.fn() }));
jest.mock('../../../../hooks/useApplicationStore', () => ({
  useApplicationStore: jest.fn(),
}));
jest.mock('../../../../rest/domainAPI', () => ({ getDomainByName: jest.fn() }));

const me = { id: 'u-1', name: 'me', teams: [{ id: 'team-1' }] };
const wrapper = ({ children }: { children: ReactNode }) =>
  createElement(
    QueryClientProvider,
    {
      client: new QueryClient({
        defaultOptions: { queries: { retry: false } },
      }),
    },
    children
  );
const publisher = (props: Parameters<typeof useCanPublish>[0]) =>
  renderHook(() => useCanPublish(props), { wrapper });

describe('useCanPublish', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (useAuth as jest.Mock).mockReturnValue({ isAdminUser: false });
    (useApplicationStore as unknown as jest.Mock).mockReturnValue({
      currentUser: me,
    });
    (getDomainByName as jest.Mock).mockResolvedValue({ owners: [] });
  });

  it('lets an admin publish without looking up domains', () => {
    (useAuth as jest.Mock).mockReturnValue({ isAdminUser: true });

    const { result } = publisher({
      domains: [{ id: 'd', fullyQualifiedName: 'Sales', type: 'domain' }],
    });

    expect(result.current).toBe(true);
    expect(getDomainByName).not.toHaveBeenCalled();
  });

  it('lets a direct owner publish', () => {
    const { result } = publisher({
      owners: [{ id: 'u-1', type: 'user' }],
    });

    expect(result.current).toBe(true);
  });

  it('lets an owner through a team publish', () => {
    const { result } = publisher({
      owners: [{ id: 'team-1', type: 'team' }],
    });

    expect(result.current).toBe(true);
  });

  it('lets an owner of the process domain publish once the domain owners load', async () => {
    (getDomainByName as jest.Mock).mockResolvedValue({
      owners: [{ id: 'u-1', type: 'user' }],
    });

    const { result } = publisher({
      owners: [{ id: 'someone-else', type: 'user' }],
      domains: [{ id: 'd', fullyQualifiedName: 'Sales', type: 'domain' }],
    });

    expect(result.current).toBe(false);

    await waitFor(() => expect(result.current).toBe(true));

    expect(getDomainByName).toHaveBeenCalledWith('Sales', { fields: 'owners' });
  });

  it('refuses a user who owns neither the process nor its domain', async () => {
    const { result } = publisher({
      owners: [{ id: 'someone-else', type: 'user' }],
      domains: [{ id: 'd', fullyQualifiedName: 'Sales', type: 'domain' }],
    });

    await waitFor(() => expect(getDomainByName).toHaveBeenCalled());

    expect(result.current).toBe(false);
  });
});
