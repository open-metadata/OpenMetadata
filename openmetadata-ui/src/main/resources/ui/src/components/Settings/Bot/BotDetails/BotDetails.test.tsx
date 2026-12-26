/*
 *  Copyright 2022 Collate.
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

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, render, screen } from '@testing-library/react';
import { ReactNode, useState } from 'react';
import { MemoryRouter } from 'react-router-dom';
import { OperationPermission } from '../../../../context/PermissionProvider/PermissionProvider.interface';
import { searchRoles } from '../../../../rest/rolesAPIV1';
import { getAuthMechanismForBotUser } from '../../../../rest/userAPI';
import AccessTokenCard from '../../Users/AccessTokenCard/AccessTokenCard.component';
import BotDetails from './BotDetails.component';

// RolesCard searches roles through React Query.
const Wrapper = ({ children }: { children: ReactNode }) => {
  const [queryClient] = useState(() => new QueryClient());

  return (
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>{children}</MemoryRouter>
    </QueryClientProvider>
  );
};

const revokeTokenHandler = jest.fn();
const updateBotsDetails = jest.fn();
const onEmailChange = jest.fn();
const updateUserDetails = jest.fn();

const botUserData = {
  id: 'ea09aed1-0251-4a75-b92a-b65641610c53',
  name: 'sachinchaurasiyachotey87',
  fullyQualifiedName: 'sachinchaurasiyachotey87',
  displayName: 'Sachin Chaurasiya',
  version: 0.2,
  updatedAt: 1652699178358,
  updatedBy: 'anonymous',
  email: 'sachinchaurasiyachotey87@gmail.com',
  href: 'http://localhost:8585/api/v1/users/ea09aed1-0251-4a75-b92a-b65641610c53',
  isBot: true,
  isAdmin: false,
  deleted: false,
};

const botData = {
  id: '4755f87d-2a53-4376-97e6-fc072f29cf5a',
  name: 'ingestion-bot',
  fullyQualifiedName: 'ingestion-bot',
  displayName: 'ingestion-bot',
  botUser: {
    id: 'b91d42cb-2a02-4364-ae80-db08b77f1b0c',
    type: 'user',
    name: 'ingestion-bot',
    fullyQualifiedName: 'ingestion-bot',
    deleted: false,
    href: 'http://localhost:8585/api/v1/users/b91d42cb-2a02-4364-ae80-db08b77f1b0c',
  },
  version: 0.1,
  updatedAt: 1664267598781,
  updatedBy: 'ingestion-bot',
  href: 'http://localhost:8585/api/v1/bots/4755f87d-2a53-4376-97e6-fc072f29cf5a',
  deleted: false,
};

const mockAuthMechanism = {
  config: {
    JWTToken:
      // eslint-disable-next-line max-len
      'eyJraWQiOiJHYjM4OWEtOWY3Ni1nZGpzLWE5MmotMDI0MmJrOTQzNTYiLCJ0eXAiOiJKV1QiLCJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJzYWNoaW5jaGF1cmFzaXlhY2hvdGV5ODciLCJpc0JvdCI6dHJ1ZSwiaXNzIjoib3Blbi1tZXRhZGF0YS5vcmciLCJleHAiOjE2NjY3OTE5NjAsImlhdCI6MTY2NDE5OTk2MCwiZW1haWwiOiJzYWNoaW5jaGF1cmFzaXlhY2hvdGV5ODdAZ21haWwuY29tIn0.e5y5hh61EksbcWlLet_GpE84raDYvMho6OXAOLe5MCKrimHYj1roqoY54PFlJDSdrPWJOOeAFsTOxlqnMB_FGhOIufNW9yJwlkIOspWCusNJisLpv8_oYw9ZbrB5ATKyDz9MLTaZRZptx3JirA7s6tV-DJZId-mNzQejW2kiecYZeLZ-ipHqQeVxfzryfxUqcBUGTv-_de0uxlPdklqBuwt24bCy29qVIGxUweFDhrstmdRx_ZyQdrRvmeMHifUB6FCB1OBbII8mKYvF2P0CWF_SsxVLlRHUeOsxKeAeUk1MAA1mHm4UYdMD9OAuFMTZ10gpiELebVWiKrFYYjdICA',
    JWTTokenExpiry: '30',
    JWTTokenExpiresAt: 1666791960664,
  },
  authType: 'JWT',
};

const mockProp = {
  botUserData,
  botData,
  isAdminUser: true,
  isAuthDisabled: false,
  botPermission: {
    Create: true,
    Delete: true,
    ViewAll: true,
    EditAll: true,
    EditDescription: true,
    EditDisplayName: true,
    EditCustomFields: true,
  } as OperationPermission,
  revokeTokenHandler,
  updateBotsDetails,
  onEmailChange,
  updateUserDetails,
};

jest.mock('../../../../utils/PermissionsUtils', () => ({
  // getDerivedPermissionFlags (used by the converted BotDetails component) calls into
  // getPrioritizedEditPermission/getPrioritizedViewPermission internally — a blanket mock of
  // this module without requireActual breaks that call, so only checkPermission is overridden.
  ...jest.requireActual('../../../../utils/PermissionsUtils'),
  checkPermission: jest.fn().mockReturnValue(true),
}));

jest.mock('../../../../rest/rolesAPIV1', () => ({
  searchRoles: jest.fn().mockResolvedValue([]),
}));

const mockGetResourceLimit = jest.fn().mockResolvedValue({
  configuredLimit: { disabledFields: [] },
});

jest.mock('../../../../rest/userAPI', () => {
  return {
    createUserWithPut: jest
      .fn()
      .mockImplementation(() => Promise.resolve(botUserData)),
    getAuthMechanismForBotUser: jest
      .fn()
      .mockImplementation(() => Promise.resolve(mockAuthMechanism)),
    getRoles: jest.fn().mockImplementation(() => Promise.resolve({ data: [] })),
  };
});

jest.mock('../../../common/EntityDescription/Description', () => {
  return jest.fn().mockReturnValue(<p>Description Component</p>);
});

jest.mock('./AuthMechanismForm', () =>
  jest
    .fn()
    .mockReturnValue(
      <div data-testid="AuthMechanismForm">AuthMechanismForm</div>
    )
);

jest.mock('../../../PageLayoutV1/PageLayoutV1', () =>
  jest
    .fn()
    .mockImplementation(({ children, leftPanel, rightPanel, header }) => (
      <div>
        <div>{leftPanel}</div>
        {header}
        {children}
        <div>{rightPanel}</div>
      </div>
    ))
);

jest.mock('../../Users/AccessTokenCard/AccessTokenCard.component', () => {
  return jest.fn().mockReturnValue(<>AccessTokenCard</>);
});

jest.mock('../../../../context/LimitsProvider/useLimitsStore', () => ({
  useLimitStore: jest.fn().mockImplementation(() => ({
    getResourceLimit: mockGetResourceLimit,
    config: { enable: true },
  })),
}));

describe('Test BotsDetail Component', () => {
  beforeEach(() => {
    (searchRoles as jest.Mock).mockResolvedValue([]);
  });

  it('Should render all child elements', async () => {
    await act(async () => {
      render(<BotDetails {...mockProp} />, {
        wrapper: Wrapper,
      });
    });

    const breadCrumb = await screen.findByTestId('breadcrumb');

    const leftPanel = await screen.findByTestId('left-panel');
    const rightPanel = await screen.findByTestId('right-panel');

    expect(breadCrumb).toBeInTheDocument();
    expect(leftPanel).toBeInTheDocument();
    expect(rightPanel).toBeInTheDocument();
    expect(AccessTokenCard).toHaveBeenCalledWith(
      {
        botData,
        isBot: true,
        botUserData,
        disabled: false,
        revokeTokenHandlerBot: mockProp.revokeTokenHandler,
      },
      {}
    );
  });

  it('should call accessTokenCard with disabled, if limit has `token` as disabledFields', async () => {
    mockGetResourceLimit.mockResolvedValueOnce({
      configuredLimit: { disabledFields: ['token'] },
    });
    (getAuthMechanismForBotUser as jest.Mock).mockImplementationOnce(() => {
      return Promise.resolve(undefined);
    });

    await act(async () => {
      render(<BotDetails {...mockProp} />, {
        wrapper: Wrapper,
      });
    });

    expect(mockGetResourceLimit).toHaveBeenCalledWith('bot', false);

    expect(AccessTokenCard).toHaveBeenCalledWith(
      expect.objectContaining({ disabled: true }),
      {}
    );
  });

  // Task 8 Batch 3: the displayName edit affordance's raw
  // `displayNamePermission || editAllPermission` -> canEditDisplayName
  // (getDerivedPermissionFlags). Documented explicit-deny-wins behavior change (Task 6
  // Finding 1 / Task 8 Batch 2 precedent): an explicit `EditDisplayName: false` now wins over
  // a bare `EditAll: true` grant, where the old raw OR granted regardless.
  describe('displayName edit affordance (explicit-deny-wins)', () => {
    it('grants the edit-displayName affordance via EditAll when EditDisplayName is not present', async () => {
      await act(async () => {
        render(
          <BotDetails
            {...mockProp}
            botPermission={{ EditAll: true } as OperationPermission}
          />,
          { wrapper: Wrapper }
        );
      });

      expect(await screen.findByTestId('edit-displayName')).toBeInTheDocument();
    });

    it('denies the edit-displayName affordance when EditDisplayName is explicitly false, even with EditAll true', async () => {
      await act(async () => {
        render(
          <BotDetails
            {...mockProp}
            botPermission={
              {
                EditAll: true,
                EditDisplayName: false,
              } as OperationPermission
            }
          />,
          { wrapper: Wrapper }
        );
      });

      await screen.findByTestId('left-panel');

      expect(screen.queryByTestId('edit-displayName')).not.toBeInTheDocument();
    });
  });
});
