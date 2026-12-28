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

import { useQuery } from '@tanstack/react-query';
import { AccessPrincipal } from '../../../../../../generated/api/permissions/accessEvaluation';
import { ResourceDescriptor } from '../../../../../../generated/entity/policies/accessControl/resourceDescriptor';
import { evaluateResources } from './Debugger.api';
import { DebuggerStatus } from './DebuggerStatus';
import { PermissionMatrix } from './PermissionMatrix';

export function DebuggerMatrix({
  principal,
  resources,
}: {
  principal: AccessPrincipal;
  resources: ResourceDescriptor[];
}) {
  const query = useQuery({
    queryKey: ['debugger-matrix', principal, resources],
    retry: false,
    gcTime: 0,
    queryFn: ({ signal }) => evaluateResources(principal, resources, signal),
  });

  return query.data && !query.isError ? (
    <PermissionMatrix rows={query.data} />
  ) : (
    <DebuggerStatus query={query} />
  );
}
