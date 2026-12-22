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

describeSemanticRules('Domain', [
  {
    spec: 'Validate Domain Rule Is',
    operator: 'Is',
    pick: 'PW_Domain_1',
    rule: {
      and: [
        {
          some: [
            { var: 'domains' },
            { '==': [{ var: 'fullyQualifiedName' }, 'PW_Domain_1'] },
          ],
        },
      ],
    },
  },
  {
    spec: 'Validate Domain Rule Is Not',
    operator: 'Is Not',
    pick: 'PW_Domain_2',
    rule: {
      and: [
        {
          '!': {
            some: [
              { var: 'domains' },
              { '==': [{ var: 'fullyQualifiedName' }, 'PW_Domain_2'] },
            ],
          },
        },
      ],
    },
  },
  {
    spec: 'Validate Domain Rule Any_In',
    operator: 'Any in',
    pick: 'PW_Domain_1',
    rule: {
      and: [
        {
          some: [
            { var: 'domains' },
            { in: [{ var: 'fullyQualifiedName' }, ['PW_Domain_1']] },
          ],
        },
      ],
    },
  },
  {
    spec: 'Validate Domain Rule Not_In',
    operator: 'Not in',
    pick: 'PW_Domain_1',
    rule: {
      and: [
        {
          '!': {
            some: [
              { var: 'domains' },
              { in: [{ var: 'fullyQualifiedName' }, ['PW_Domain_1']] },
            ],
          },
        },
      ],
    },
  },
  {
    spec: 'Validate Domain Rule Is_Set',
    operator: 'Is Set',
    rule: {
      and: [
        {
          some: [
            { var: 'domains' },
            { '!=': [{ var: 'fullyQualifiedName' }, null] },
          ],
        },
      ],
    },
  },
  {
    spec: 'Validate Domain Rule Is_Not_Set',
    operator: 'Is Not Set',
    rule: {
      and: [
        {
          '!': {
            some: [
              { var: 'domains' },
              { '!=': [{ var: 'fullyQualifiedName' }, null] },
            ],
          },
        },
      ],
    },
  },
]);
