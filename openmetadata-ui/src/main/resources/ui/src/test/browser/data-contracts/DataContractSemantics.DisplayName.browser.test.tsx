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
import { describeSemanticRules } from './semanticRules.contract';

describeSemanticRules('Display Name', [
  {
    spec: 'Validate DisplayName Rule Is',
    operator: 'Is',
    pick: 'Orders Daily',
    rule: { and: [{ '==': [{ var: 'displayName' }, 'Orders Daily'] }] },
  },
  {
    spec: 'Validate DisplayName Rule Is Not',
    operator: 'Is Not',
    pick: 'Orders Daily',
    rule: { and: [{ '!=': [{ var: 'displayName' }, 'Orders Daily'] }] },
  },
  {
    spec: 'Validate DisplayName Rule Any_In',
    operator: 'Any in',
    pick: 'Orders Daily',
    rule: { and: [{ in: [{ var: 'displayName' }, ['Orders Daily']] }] },
  },
  {
    spec: 'Validate DisplayName Rule Not_In',
    operator: 'Not in',
    pick: 'Orders Daily',
    rule: {
      and: [{ '!': { in: [{ var: 'displayName' }, ['Orders Daily']] } }],
    },
  },
  {
    spec: 'Validate DisplayName Rule Is_Set',
    operator: 'Is Set',
    rule: { and: [{ '!=': [{ var: 'displayName' }, null] }] },
  },
  {
    spec: 'Validate DisplayName Rule Is_Not_Set',
    operator: 'Is Not Set',
    rule: { and: [{ '==': [{ var: 'displayName' }, null] }] },
  },
]);
