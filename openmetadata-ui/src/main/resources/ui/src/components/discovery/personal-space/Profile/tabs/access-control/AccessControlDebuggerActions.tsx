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

import { useContext } from 'react';
import type { AccessResult } from '../../../../../../generated/api/permissions/accessEvaluation';
import { AccessControlExtensionsContext } from './AccessControlExtensions.context';

export function AccessControlDebuggerActions({
  result,
}: {
  result: AccessResult;
}) {
  const extensions = useContext(AccessControlExtensionsContext);

  return (
    extensions?.actions
      .filter(({ placement }) => placement === 'debugger-result')
      .map(({ component: Action, key }) => (
        <Action
          context={{
            result,
            question: {
              principals: [result.principal],
              checks: [result.check],
              includeSteps: true,
            },
          }}
          key={key}
          onNavigate={extensions.onNavigate}
        />
      )) ?? null
  );
}
