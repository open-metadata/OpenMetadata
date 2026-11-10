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
import en from '../../../../locale/languages/en-us.json';
import { countIssues, issueSummary, issueText } from './ProcessIssues.utils';

const flat = (namespace: 'label' | 'message') =>
  Object.fromEntries(
    Object.entries(en[namespace]).map(([key, value]) => [
      `${namespace}.${key}`,
      value as string,
    ])
  );
const EN: Record<string, string> = { ...flat('label'), ...flat('message') };
const t = ((key: string, options?: Record<string, unknown>) =>
  EN[key].replace(/{{(\w+)}}/g, (_, name) =>
    String(options?.[name])
  )) as TFunction;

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

describe('issueSummary', () => {
  it('says the diagram is valid when there are no issues', () => {
    expect(issueSummary([], t)).toBe('Valid BPMN');
  });

  it('counts errors and warnings and leaves out a zero count', () => {
    const issues = [
      error(Code.NoIncomingFlow, 'A'),
      error(Code.NoIncomingFlow, 'B'),
      warning(Code.NoEndEvent),
    ];

    expect(countIssues(issues)).toEqual({ errors: 2, warnings: 1 });
    expect(issueSummary(issues, t)).toBe('Errors: 2 · Warnings: 1');
    expect(issueSummary([warning(Code.NoEndEvent)], t)).toBe('Warnings: 1');
  });
});
