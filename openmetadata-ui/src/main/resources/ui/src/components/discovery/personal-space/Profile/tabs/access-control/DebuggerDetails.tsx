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

import { Box, Tabs } from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  AccessCheck,
  AccessPrincipal,
  AccessWhatIf,
  Type,
} from '../../../../../../generated/api/permissions/accessEvaluation';
import type { ResourceDescriptor } from '../../../../../../generated/entity/policies/accessControl/resourceDescriptor';
import {
  evaluateAccess,
  getPermissionDebugInfo,
  getTeamPermissionDebug,
} from '../../../../../../rest/permissionAPI';
import { DebuggerInheritance } from './DebuggerInheritance';
import { subjectLabel } from './Debugger.utils';
import { DebuggerMatrix } from './DebuggerMatrix';
import { DebuggerMembers } from './DebuggerMembers';
import type { DebuggerProps } from './DebuggerQuestion';
import { DebuggerRulesChecked } from './DebuggerRulesChecked';
import { DebuggerStatus } from './DebuggerStatus';
import { DebuggerVerdict } from './DebuggerVerdict';
import { DebuggerWhatIf } from './DebuggerWhatIf';
import { DebuggerWhoElse } from './DebuggerWhoElse';

interface DebuggerDetailsProps extends DebuggerProps {
  displayName?: string;
  onMember?: (item: AccessPrincipal, label: string) => void;
  principal: AccessPrincipal;
  check: AccessCheck;
  resources: ResourceDescriptor[];
}

export function DebuggerDetails({
  principal,
  displayName = principal.name,
  onMember,
  check,
  resources,
  resultActions: ResultActions,
}: DebuggerDetailsProps) {
  const { t } = useTranslation();
  const [whatIf, setWhatIf] = useState<AccessWhatIf>({});
  const target = Object.keys(whatIf).length ? { ...check, whatIf } : check;
  const query = useQuery({
    queryKey: ['debugger-verdict', principal, target],
    retry: false,
    gcTime: 0,
    queryFn: async ({ signal }) => {
      const { data } = await evaluateAccess(
        { principals: [principal], checks: [target], includeSteps: true },
        signal
      );
      const result = data.results[0];
      if (!result) {
        throw new Error('Missing access evaluation');
      }

      return result;
    },
  });
  const debug = useQuery({
    queryKey: ['debugger-inheritance', principal],
    retry: false,
    gcTime: 0,
    queryFn: async ({ signal }) =>
      (
        await (principal.type === Type.Team
          ? getTeamPermissionDebug(principal.name, signal)
          : getPermissionDebugInfo(encodeURIComponent(principal.name)))
      ).data,
  });
  const result = query.isFetching || query.isError ? undefined : query.data;

  return (
    <>
      <Box align="start" gap={6} wrap="wrap">
        <Box
          aria-live="polite"
          className="tw:min-w-0 tw:flex-1 tw:basis-80"
          direction="col"
          gap={4}>
          <DebuggerStatus query={query} />
          {result && (
            <>
              <DebuggerVerdict
                displayName={displayName}
                info={debug.data}
                result={result}
              />
              {principal.type === Type.Team && (
                <DebuggerMembers result={result} onMember={onMember} />
              )}
              {ResultActions && <ResultActions result={result} />}
            </>
          )}
        </Box>
        <DebuggerWhatIf
          displayName={subjectLabel(principal, displayName)}
          principal={principal}
          value={whatIf}
          onChange={setWhatIf}
        />
      </Box>
      {result && (
        <Tabs defaultSelectedKey="from">
          <Tabs.List aria-label={t('label.details')} size="sm" type="underline">
            <Tabs.Item id="from">{t('label.debug-from')}</Tabs.Item>
            <Tabs.Item id="why">{t('label.debug-rules')}</Tabs.Item>
            <Tabs.Item id="all">
              {t('label.debug-all', {
                name: subjectLabel(principal, displayName),
              })}
            </Tabs.Item>
            <Tabs.Item id="who">{t('label.debug-who')}</Tabs.Item>
          </Tabs.List>
          <Tabs.Panel className="tw:flex tw:flex-col tw:pt-4" id="from">
            <DebuggerStatus query={debug} />
            <DebuggerInheritance info={debug.data} result={result} />
          </Tabs.Panel>
          <Tabs.Panel className="tw:flex tw:flex-col tw:pt-4" id="why">
            <DebuggerStatus query={debug} />
            <DebuggerRulesChecked info={debug.data} result={result} />
          </Tabs.Panel>
          <Tabs.Panel className="tw:flex tw:flex-col tw:pt-4" id="all">
            <DebuggerMatrix principal={principal} resources={resources} />
          </Tabs.Panel>
          <Tabs.Panel className="tw:flex tw:flex-col tw:pt-4" id="who">
            <DebuggerWhoElse result={result} onSelect={onMember} />
          </Tabs.Panel>
        </Tabs>
      )}
    </>
  );
}
