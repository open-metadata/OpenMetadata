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

describeSemanticRules('Version', [
  {
    spec: 'Validate Entity Version Is',
    operator: 'Is',
    number: '99.9',
    rule: { and: [{ '==': [{ var: 'version' }, 99.9] }] },
    edit: {
      number: '0.2',
      rule: { and: [{ '==': [{ var: 'version' }, 0.2] }] },
    },
  },
  {
    spec: 'Validate Entity Version Is Not',
    operator: 'Is Not',
    number: '99.9',
    rule: { and: [{ '!=': [{ var: 'version' }, 99.9] }] },
    edit: {
      number: '0.3',
      rule: { and: [{ '!=': [{ var: 'version' }, 0.3] }] },
    },
  },
  {
    spec: 'Validate Entity Version Less than <',
    operator: '<',
    number: '99.9',
    rule: { and: [{ '<': [{ var: 'version' }, 99.9] }] },
    edit: {
      number: '0.01',
      rule: { and: [{ '<': [{ var: 'version' }, 0.01] }] },
    },
  },
  {
    spec: 'Validate Entity Version Greater than >',
    operator: '>',
    number: '99.9',
    rule: { and: [{ '>': [{ var: 'version' }, 99.9] }] },
    edit: {
      number: '0.01',
      rule: { and: [{ '>': [{ var: 'version' }, 0.01] }] },
    },
  },
  {
    spec: 'Validate Entity Version Less than equal <=',
    operator: '<=',
    number: '99.9',
    rule: { and: [{ '<=': [{ var: 'version' }, 99.9] }] },
    edit: {
      number: '0.01',
      rule: { and: [{ '<=': [{ var: 'version' }, 0.01] }] },
    },
  },
  {
    spec: 'Validate Entity Version Greater than equal >=',
    operator: '>=',
    number: '99.9',
    rule: { and: [{ '>=': [{ var: 'version' }, 99.9] }] },
    edit: {
      number: '0.01',
      rule: { and: [{ '>=': [{ var: 'version' }, 0.01] }] },
    },
  },
]);
