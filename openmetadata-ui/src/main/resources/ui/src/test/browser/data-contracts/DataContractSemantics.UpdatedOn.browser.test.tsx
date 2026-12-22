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

const [PAST, FUTURE, RANGE_END] = ['2026-01-10', '2026-01-14', '2026-01-17'];

/** A date-only value is sent as that day's UTC midnight, in milliseconds. */
const utc = (day: string) => Date.parse(`${day}T00:00:00Z`);

describeSemanticRules('Updated on', [
  {
    spec: 'Validate UpdatedOn Rule Between',
    operator: 'Between',
    range: [PAST, RANGE_END],
    rule: {
      and: [{ '<=': [utc(PAST), { var: 'updatedAt' }, utc(RANGE_END)] }],
    },
    edit: {
      range: [FUTURE, RANGE_END],
      rule: {
        and: [{ '<=': [utc(FUTURE), { var: 'updatedAt' }, utc(RANGE_END)] }],
      },
    },
  },
  {
    spec: 'Validate UpdatedOn Rule Not_Between',
    operator: 'Not between',
    range: [PAST, RANGE_END],
    rule: {
      and: [
        { '!': { '<=': [utc(PAST), { var: 'updatedAt' }, utc(RANGE_END)] } },
      ],
    },
    edit: {
      range: [FUTURE, RANGE_END],
      rule: {
        and: [
          {
            '!': { '<=': [utc(FUTURE), { var: 'updatedAt' }, utc(RANGE_END)] },
          },
        ],
      },
    },
  },
  {
    spec: 'Validate UpdatedOn Rule Less than',
    operator: '<',
    date: PAST,
    rule: { and: [{ '<': [{ var: 'updatedAt' }, utc(PAST)] }] },
    edit: {
      date: FUTURE,
      rule: { and: [{ '<': [{ var: 'updatedAt' }, utc(FUTURE)] }] },
    },
  },
  {
    spec: 'Validate UpdatedOn Rule Greater than',
    operator: '>',
    date: PAST,
    rule: { and: [{ '>': [{ var: 'updatedAt' }, utc(PAST)] }] },
    edit: {
      date: FUTURE,
      rule: { and: [{ '>': [{ var: 'updatedAt' }, utc(FUTURE)] }] },
    },
  },
  {
    spec: 'Validate UpdatedOn Rule Less than Equal',
    operator: '<=',
    date: PAST,
    rule: { and: [{ '<=': [{ var: 'updatedAt' }, utc(PAST)] }] },
    edit: {
      date: FUTURE,
      rule: { and: [{ '<=': [{ var: 'updatedAt' }, utc(FUTURE)] }] },
    },
  },
  {
    spec: 'Validate UpdatedOn Rule Greater Than Equal',
    operator: '>=',
    date: PAST,
    rule: { and: [{ '>=': [{ var: 'updatedAt' }, utc(PAST)] }] },
    edit: {
      date: FUTURE,
      rule: { and: [{ '>=': [{ var: 'updatedAt' }, utc(FUTURE)] }] },
    },
  },
]);
