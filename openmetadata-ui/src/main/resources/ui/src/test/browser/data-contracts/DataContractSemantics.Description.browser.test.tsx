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

describeSemanticRules('Description', [
  {
    spec: 'Validate Description Rule Contains',
    operator: 'Contains',
    text: 'description',
    rule: { and: [{ in: ['description', { var: 'description' }] }] },
  },
  {
    spec: 'Validate Description Rule Not Contains',
    operator: 'Not contains',
    text: 'description',
    rule: { and: [{ '!': { in: ['description', { var: 'description' }] } }] },
  },
  {
    spec: 'Validate Description Rule Is_Set',
    operator: 'Is Set',
    rule: { and: [{ '!=': [{ var: 'description' }, null] }] },
  },
  {
    spec: 'Validate Description Rule Is_Not_Set',
    operator: 'Is Not Set',
    rule: { and: [{ '==': [{ var: 'description' }, null] }] },
  },
]);
