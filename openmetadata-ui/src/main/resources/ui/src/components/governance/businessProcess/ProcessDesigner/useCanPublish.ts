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

import { useQueries } from '@tanstack/react-query';
import { useMemo } from 'react';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import { useAuth } from '../../../../hooks/authHooks';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { getDomainByName } from '../../../../rest/domainAPI';
import { hasEditAccess } from '../../../../utils/EntityPermissionUtils';

/**
 * Who may publish: admins, owners of the business process (directly or through a team) and owners of
 * one of its domains. The server decides in the end and answers 403 to anyone else.
 */
export const useCanPublish = ({
  owners = [],
  domains = [],
}: Pick<BusinessProcess, 'owners' | 'domains'>) => {
  const { isAdminUser } = useAuth();
  const { currentUser } = useApplicationStore();
  const isOwner = Boolean(currentUser && hasEditAccess(owners, currentUser));
  const needsDomains = Boolean(currentUser && !isAdminUser && !isOwner);
  const domainOwners = useQueries({
    queries: domains.map(({ fullyQualifiedName = '' }) => ({
      queryKey: ['domain-owners', fullyQualifiedName],
      queryFn: () => getDomainByName(fullyQualifiedName, { fields: 'owners' }),
      enabled: needsDomains && Boolean(fullyQualifiedName),
      staleTime: 60_000,
    })),
  });

  return useMemo(
    () =>
      Boolean(isAdminUser) ||
      isOwner ||
      domainOwners.some(
        ({ data }) =>
          currentUser && data?.owners && hasEditAccess(data.owners, currentUser)
      ),
    [currentUser, domainOwners, isAdminUser, isOwner]
  );
};
