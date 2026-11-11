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

import { TFunction } from 'i18next';
import {
  Code,
  Issue,
  Severity,
} from '../../../../generated/api/data/businessProcessDraft';
import {
  mockCatalogTranslation,
  restoreKeyTranslation,
} from '../../../../test/unit/catalogTranslation';
import {
  countIssues,
  issueSummaryParts,
  issueText,
} from './ProcessIssues.utils';

let t: TFunction;

beforeAll(async () => {
  t = await mockCatalogTranslation('en-US');
});

afterAll(restoreKeyTranslation);

const error = (code: Code, elementId?: string): Issue => ({
  code,
  elementId,
  message: 'server wording',
  severity: Severity.Error,
});
const warning = (code: Code, elementId?: string): Issue => ({
  ...error(code, elementId),
  severity: Severity.Warning,
});

describe('issueText', () => {
  it.each([
    [error(Code.NoStartEvent), undefined, 'The process needs a start event.'],
    [error(Code.NoIncomingFlow, 'T'), 'Review', '“Review” is unreachable.'],
    [warning(Code.NoEndEvent), undefined, 'The process has no end event.'],
    [
      warning(Code.NoOutgoingFlow, 'T'),
      'Review',
      '“Review” has no outgoing flow.',
    ],
    [
      warning(Code.MissingCondition, 'G'),
      'Credit check',
      '“Credit check” has flows without a condition.',
    ],
    [
      warning(Code.DeletedAsset, 'T'),
      'Review',
      '“Review” links to a deleted asset.',
    ],
    [
      warning(Code.DanglingLink, 'Gone'),
      'Gone',
      '“Gone” was removed but still has links.',
    ],
  ])('words %j for element %s', (issue, name, expected) => {
    expect(issueText(issue, name, t)).toBe(expected);
  });
});

describe('issueSummaryParts', () => {
  const texts = (issues: Issue[], translate: TFunction) =>
    issueSummaryParts(issues, translate).map(({ text }) => text);

  it('says the diagram is valid when there are no issues', () => {
    expect(texts([], t)).toEqual(['Valid BPMN']);
  });

  it('counts errors and warnings and leaves out a zero count', () => {
    const issues = [
      error(Code.NoIncomingFlow, 'A'),
      error(Code.NoIncomingFlow, 'B'),
      warning(Code.NoEndEvent),
    ];

    expect(countIssues(issues)).toEqual({ errors: 2, warnings: 1 });
    expect(texts(issues, t)).toEqual(['2 errors', '1 warning']);
    expect(texts([warning(Code.NoEndEvent)], t)).toEqual(['1 warning']);
    expect(texts([error(Code.NoStartEvent)], t)).toEqual(['1 error']);
  });

  it.each([
    ['ru-RU', 1, 1, ['1 ошибка', '1 предупреждение']],
    ['ru-RU', 2, 3, ['2 ошибки', '3 предупреждения']],
    ['ru-RU', 5, 11, ['5 ошибок', '11 предупреждений']],
    ['ru-RU', 21, 22, ['21 ошибка', '22 предупреждения']],
  ] as const)(
    'reads %s with %i errors and %i warnings as %j',
    async (language, errors, warnings, expected) => {
      const localT = await mockCatalogTranslation(language);
      const issues = [
        ...Array.from({ length: errors }, () => error(Code.NoIncomingFlow)),
        ...Array.from({ length: warnings }, () => warning(Code.NoEndEvent)),
      ];

      expect(texts(issues, localT)).toEqual(expected);
    }
  );
});
