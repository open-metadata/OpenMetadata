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

/** "Errors: 1 · Warnings: 2", or "Valid BPMN" when there is nothing to report. */
export const issueSummary = (
  issues: readonly Issue[],
  t: TFunction
): string => {
  const { errors, warnings } = countIssues(issues);
  const parts = [
    errors > 0 && t('label.errors-count', { value: errors }),
    warnings > 0 && t('label.warnings-count', { value: warnings }),
  ].filter(Boolean);

  return parts.length > 0 ? parts.join(' · ') : t('label.valid-bpmn');
};
