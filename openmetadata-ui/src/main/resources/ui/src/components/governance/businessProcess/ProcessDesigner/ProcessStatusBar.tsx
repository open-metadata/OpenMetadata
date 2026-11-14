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

import { Typography } from '@openmetadata/ui-core-components';
import {
  AlertCircle,
  CheckCircle,
} from '@openmetadata/ui-core-components/icons';
import { TFunction } from 'i18next';
import { useEffect, useId, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import {
  Issue,
  Severity,
} from '../../../../generated/api/data/businessProcessDraft';
import {
  issueSummaryParts,
  issueText,
  SummaryPart,
} from './ProcessIssues.utils';

interface ProcessStatusBarProps {
  elementCount: number;
  flowCount: number;
  /** from the last draft save; absent until the draft has been validated once */
  issues?: readonly Issue[];
  nameOf: (elementId?: string) => string | undefined;
  savedAt?: number;
  isIssueListOpen: boolean;
  onIssueListOpenChange: (isOpen: boolean) => void;
  onSelectIssue: (elementId?: string) => void;
}

const formatTime = (millis: number) =>
  new Date(millis).toLocaleTimeString([], {
    hour: 'numeric',
    minute: '2-digit',
  });

/** One colour for the whole summary: the worst severity it counts. */
const SUMMARY_COLORS: Record<SummaryPart['kind'], string> = {
  error: 'tw:text-utility-error-600',
  warning: 'tw:text-utility-warning-600',
  valid: 'tw:text-utility-success-600',
};

const DOT_COLORS: Record<Severity, string> = {
  [Severity.Error]: 'tw:bg-utility-error-500',
  [Severity.Warning]: 'tw:bg-utility-warning-500',
};

/** Only for a catalog whose message lost a placeholder, so the counts still read apart. */
const FALLBACK_SEPARATOR = ' · ';

const BAR_CLASS = [
  'tw:relative tw:flex tw:h-9 tw:shrink-0 tw:items-center tw:gap-4 tw:border-t tw:border-secondary',
  'tw:bg-primary tw:px-4 tw:text-xs tw:leading-[normal] tw:text-tertiary',
].join(' ');

const TOGGLE_CLASS = [
  'tw:-ml-2 tw:flex tw:cursor-pointer tw:items-center tw:gap-1.5 tw:rounded-md tw:px-2 tw:py-[3px]',
  'tw:text-xs tw:leading-[normal] tw:font-medium tw:outline-focus-ring tw:hover:bg-secondary tw:focus-visible:outline-2',
].join(' ');

const LIST_CLASS = [
  'tw:absolute tw:bottom-[calc(100%+6px)] tw:left-2 tw:z-41 tw:m-0 tw:flex tw:max-h-80 tw:w-95 tw:max-w-full',
  'tw:list-none tw:flex-col tw:overflow-y-auto tw:rounded-[10px] tw:border tw:border-secondary',
  'tw:bg-floating tw:p-1.5 tw:leading-[normal] tw:shadow-lg',
].join(' ');

const ISSUE_CLASS = [
  'tw:flex tw:w-full tw:cursor-pointer tw:items-start tw:gap-2 tw:rounded-md tw:px-2.5 tw:py-2',
  'tw:text-left tw:text-[13px] tw:text-secondary tw:outline-focus-ring tw:hover:bg-secondary',
  'tw:focus-visible:outline-2 tw:disabled:cursor-default',
].join(' ');

const summaryOf = (issues: readonly Issue[], t: TFunction) => {
  const parts = issueSummaryParts(issues, t);
  const placed =
    parts.length > 1
      ? t('message.bpmn-issue-summary', {
          errors: parts[0].text,
          warnings: parts[1].text,
        })
      : parts[0].text;

  return {
    kind: parts[0].kind,
    text: parts.every(({ text }) => placed.includes(text))
      ? placed
      : parts.map(({ text }) => text).join(FALLBACK_SEPARATOR),
  };
};

/** Two issues can share a code and an element, so the repeat number keeps their keys apart. */
const issueKeys = (issues: readonly Issue[]) => {
  const seen = new Map<string, number>();

  return issues.map((issue) => {
    const base = `${issue.code}-${issue.elementId ?? ''}`;
    const repeat = seen.get(base) ?? 0;
    seen.set(base, repeat + 1);

    return { issue, key: `${base}-${repeat}` };
  });
};

interface IssueListProps extends Pick<ProcessStatusBarProps, 'nameOf'> {
  id: string;
  issues: readonly Issue[];
  onClose: () => void;
  onSelect: (elementId?: string) => void;
}

const IssueList = ({
  id,
  issues,
  nameOf,
  onClose,
  onSelect,
}: IssueListProps) => {
  const { t } = useTranslation();
  const listRef = useRef<HTMLUListElement>(null);

  useEffect(() => {
    const list = listRef.current;
    const first = list?.querySelector<HTMLButtonElement>('button:enabled');
    (first ?? list)?.focus();
  }, []);

  useEffect(() => {
    const close = (event: KeyboardEvent) => event.key === 'Escape' && onClose();
    document.addEventListener('keydown', close);

    return () => document.removeEventListener('keydown', close);
  }, [onClose]);

  return (
    <>
      <div
        aria-hidden
        className="tw:fixed tw:inset-0 tw:z-40"
        onClick={onClose}
      />
      <ul
        aria-label={t('label.issue-plural')}
        className={LIST_CLASS}
        data-testid="process-issue-list"
        id={id}
        ref={listRef}
        tabIndex={-1}>
        <li className="tw:px-2.5 tw:py-2">
          <Typography
            className="tw:text-[13px] tw:leading-[normal]"
            size="text-sm"
            weight="semibold">
            {t('label.validation')}
          </Typography>
        </li>
        {issueKeys(issues).map(({ issue, key }, index) => (
          <li key={key}>
            <button
              className={ISSUE_CLASS}
              data-testid={`process-issue-${index}`}
              disabled={!issue.elementId}
              type="button"
              onClick={() => onSelect(issue.elementId)}>
              <span
                aria-hidden
                className={`tw:mt-1.25 tw:size-2 tw:shrink-0 tw:rounded-full ${
                  DOT_COLORS[issue.severity]
                }`}
              />
              <span className="tw:sr-only">
                {issue.severity === Severity.Error
                  ? t('label.error')
                  : t('label.warning')}
                {': '}
              </span>
              {issueText(issue, nameOf(issue.elementId), t)}
            </button>
          </li>
        ))}
        {issues.length === 0 && (
          <li className="tw:px-2.5 tw:pt-2 tw:pb-3">
            <Typography
              className="tw:text-[13px] tw:leading-[normal]"
              color="secondary"
              size="text-sm">
              {t('message.bpmn-no-issues')}
            </Typography>
          </li>
        )}
      </ul>
    </>
  );
};

const ProcessStatusBar = ({
  elementCount,
  flowCount,
  issues,
  nameOf,
  savedAt,
  isIssueListOpen,
  onIssueListOpenChange,
  onSelectIssue,
}: ProcessStatusBarProps) => {
  const { t } = useTranslation();
  const Icon = issues?.length ? AlertCircle : CheckCircle;
  const summary = issues && summaryOf(issues, t);
  const listId = useId();
  const toggleRef = useRef<HTMLButtonElement>(null);
  const closeList = () => {
    onIssueListOpenChange(false);
    toggleRef.current?.focus();
  };

  return (
    <div className={BAR_CLASS} data-testid="process-designer-status">
      {summary && (
        <button
          aria-controls={isIssueListOpen ? listId : undefined}
          aria-expanded={isIssueListOpen}
          className={`${TOGGLE_CLASS} ${SUMMARY_COLORS[summary.kind]}`}
          data-testid="process-validation-toggle"
          ref={toggleRef}
          type="button"
          onClick={() => onIssueListOpenChange(!isIssueListOpen)}>
          <Icon aria-hidden className="tw:size-3.5" />
          {summary.text}
        </button>
      )}
      <span>
        {t('message.bpmn-elements-and-flows', {
          elements: t('message.bpmn-element-count', { count: elementCount }),
          flows: t('message.bpmn-flow-count', { count: flowCount }),
        })}
      </span>
      <span className="tw:flex-1" />
      {savedAt !== undefined && (
        <span data-testid="process-saved-at">
          {t('label.saved-at-time', { time: formatTime(savedAt) })}
        </span>
      )}
      <span className="tw:font-mono">{t('label.bpmn-version')}</span>
      {issues && isIssueListOpen && (
        <IssueList
          id={listId}
          issues={issues}
          nameOf={nameOf}
          onClose={closeList}
          onSelect={onSelectIssue}
        />
      )}
    </div>
  );
};

export default ProcessStatusBar;
