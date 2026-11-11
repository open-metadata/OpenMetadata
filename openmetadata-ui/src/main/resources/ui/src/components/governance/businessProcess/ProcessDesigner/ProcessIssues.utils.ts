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

const ISSUE_MESSAGES: Record<Code, string> = {
  [Code.NoStartEvent]: 'message.bpmn-issue-no-start-event',
  [Code.NoIncomingFlow]: 'message.bpmn-issue-no-incoming-flow',
  [Code.NoEndEvent]: 'message.bpmn-issue-no-end-event',
  [Code.NoOutgoingFlow]: 'message.bpmn-issue-no-outgoing-flow',
  [Code.MissingCondition]: 'message.bpmn-issue-missing-condition',
  [Code.DeletedAsset]: 'message.bpmn-issue-deleted-asset',
  [Code.DanglingLink]: 'message.bpmn-issue-dangling-link',
};

/** An issue in the user's language, from its code and the name of the element it is about. */
export const issueText = (
  issue: Issue,
  elementName: string | undefined,
  t: TFunction
): string => t(ISSUE_MESSAGES[issue.code], { name: elementName ?? '' });

export const countIssues = (issues: readonly Issue[]) => {
  const errors = issues.filter(({ severity }) => severity === Severity.Error);

  return { errors: errors.length, warnings: issues.length - errors.length };
};

export type SummaryPart = {
  /** which severity the text counts, or the all-clear */
  kind: 'error' | 'warning' | 'valid';
  text: string;
};

/** "1 error", "2 warnings", or "Valid BPMN" when there is nothing to report, one part each. */
export const issueSummaryParts = (
  issues: readonly Issue[],
  t: TFunction
): SummaryPart[] => {
  const { errors, warnings } = countIssues(issues);
  const parts: SummaryPart[] = [];
  if (errors > 0) {
    parts.push({
      kind: 'error',
      text: t('label.bpmn-error-count', { count: errors }),
    });
  }
  if (warnings > 0) {
    parts.push({
      kind: 'warning',
      text: t('label.bpmn-warning-count', { count: warnings }),
    });
  }

  return parts.length > 0
    ? parts
    : [{ kind: 'valid', text: t('label.valid-bpmn') }];
};

/** "1 error · 2 warnings", or "Valid BPMN". */
export const issueSummary = (issues: readonly Issue[], t: TFunction): string =>
  issueSummaryParts(issues, t)
    .map(({ text }) => text)
    .join(' · ');
