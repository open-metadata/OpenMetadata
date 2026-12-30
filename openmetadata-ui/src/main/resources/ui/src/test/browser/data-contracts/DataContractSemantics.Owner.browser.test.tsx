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

describeSemanticRules('Owners', [
  {
    spec: 'Validate Owner Rule Is',
    operator: 'Is',
    pick: 'PW Team 1',
    rule: {
      and: [
        {
          some: [
            { var: 'owners' },
            { '==': [{ var: 'fullyQualifiedName' }, 'pw_team_1'] },
          ],
        },
      ],
    },
  },
  {
    spec: 'Validate Owner Rule Is_Not',
    operator: 'Is Not',
    pick: 'PW Owner 1',
    rule: {
      and: [
        {
          '!': {
            some: [
              { var: 'owners' },
              { '==': [{ var: 'fullyQualifiedName' }, 'pw_owner_1'] },
            ],
          },
        },
      ],
    },
  },
  {
    spec: 'Validate Owner Rule Any_In',
    operator: 'Any in',
    pick: 'PW Owner 1',
    rule: {
      and: [
        {
          some: [
            { var: 'owners' },
            { in: [{ var: 'fullyQualifiedName' }, ['pw_owner_1']] },
          ],
        },
      ],
    },
  },
  {
    spec: 'Validate Owner Rule Not_In',
    operator: 'Not in',
    pick: 'PW Owner 1',
    rule: {
      and: [
        {
          '!': {
            some: [
              { var: 'owners' },
              { in: [{ var: 'fullyQualifiedName' }, ['pw_owner_1']] },
            ],
          },
        },
      ],
    },
  },
  {
    spec: 'Validate Owner Rule Is_Set',
    operator: 'Is Set',
    rule: {
      and: [
        {
          some: [
            { var: 'owners' },
            { '!=': [{ var: 'fullyQualifiedName' }, null] },
          ],
        },
      ],
    },
  },
  {
    spec: 'Validate Owner Rule Is_Not_Set',
    operator: 'Is Not Set',
    rule: {
      and: [
        {
          '!': {
            some: [
              { var: 'owners' },
              { '!=': [{ var: 'fullyQualifiedName' }, null] },
            ],
          },
        },
      ],
    },
  },
]);
