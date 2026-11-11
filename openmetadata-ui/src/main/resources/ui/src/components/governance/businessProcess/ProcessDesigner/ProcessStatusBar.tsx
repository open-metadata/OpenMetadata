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

import { Box, Button, Typography } from '@openmetadata/ui-core-components';
import {
  AlertCircle,
  CheckCircle,
} from '@openmetadata/ui-core-components/icons';
import { TFunction } from 'i18next';
import { Fragment } from 'react';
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
    hour: '2-digit',
    minute: '2-digit',
  });

const SUMMARY_COLORS: Record<
  SummaryPart['kind'],
  'danger' | 'success' | 'warning'
> = {
  error: 'danger',
  warning: 'warning',
  valid: 'success',
};

/** Only for a catalog whose message lost a placeholder, so the counts still read apart. */
const FALLBACK_SEPARATOR = ' · ';

interface SummarySegment {
  text: string;
  kind?: SummaryPart['kind'];
}

/**
 * The summary as the catalog words it, split so each count keeps its colour: with both an error and a
 * warning count the message places them and the separator, otherwise the one part stands alone.
 */
const summarySegments = (
  parts: SummaryPart[],
  t: TFunction
): SummarySegment[] => {
  if (parts.length < 2) {
    return parts;
  }
  const summary = t('message.bpmn-issue-summary', {
    errors: parts[0].text,
    warnings: parts[1].text,
  });
  if (parts.some((part) => !summary.includes(part.text))) {
    return parts.flatMap((part, index) =>
      index === 0 ? [part] : [{ text: FALLBACK_SEPARATOR }, part]
    );
  }
  const placed = parts
    .map((part) => ({ part, at: summary.indexOf(part.text) }))
    .sort((a, b) => a.at - b.at);

  return placed.flatMap(({ part, at }, index) => {
    const from =
      index === 0
        ? 0
        : placed[index - 1].at + placed[index - 1].part.text.length;

    return [
      ...(at > from ? [{ text: summary.slice(from, at) }] : []),
      part,
      ...(index === placed.length - 1
        ? [{ text: summary.slice(at + part.text.length) }]
        : []),
    ].filter(({ text }) => text !== '');
  });
};

const ISSUE_LIST_CLASS = [
  'tw:absolute tw:bottom-full tw:left-0 tw:z-10 tw:m-0 tw:max-h-64 tw:w-96 tw:max-w-full',
  'tw:list-none tw:overflow-y-auto tw:rounded-lg tw:border tw:border-secondary',
  'tw:bg-floating tw:p-2 tw:shadow-lg',
].join(' ');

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
  const hasIssues = (issues?.length ?? 0) > 0;
  const Icon = hasIssues ? AlertCircle : CheckCircle;

  return (
    <div
      className="tw:relative tw:border-t tw:border-secondary"
      data-testid="process-designer-status">
      {isIssueListOpen && hasIssues && (
        <ul
          aria-label={t('label.issue-plural')}
          className={ISSUE_LIST_CLASS}
          data-testid="process-issue-list">
          {issues?.map((issue, index) => (
            <li key={`${issue.code}-${issue.elementId ?? index}`}>
              <Button
                wrap
                color="link-gray"
                data-testid={`process-issue-${index}`}
                iconLeading={AlertCircle}
                isDisabled={!issue.elementId}
                size="sm"
                onPress={() => onSelectIssue(issue.elementId)}>
                {issue.severity === Severity.Error
                  ? t('label.error')
                  : t('label.warning')}
                {': '}
                {issueText(issue, nameOf(issue.elementId), t)}
              </Button>
            </li>
          ))}
        </ul>
      )}
      <Box align="center" className="tw:px-4 tw:py-2" gap={4} justify="between">
        <Box align="center" gap={4}>
          {issues && (
            <Button
              aria-expanded={isIssueListOpen}
              color="link-gray"
              data-testid="process-validation-toggle"
              iconLeading={Icon}
              isDisabled={!hasIssues}
              size="sm"
              onPress={() => onIssueListOpenChange(!isIssueListOpen)}>
              {summarySegments(issueSummaryParts(issues, t), t).map(
                ({ kind, text }) => (
                  <Fragment key={`${kind ?? 'text'}-${text}`}>
                    {kind ? (
                      <Typography color={SUMMARY_COLORS[kind]} size="text-sm">
                        {text}
                      </Typography>
                    ) : (
                      text
                    )}
                  </Fragment>
                )
              )}
            </Button>
          )}
          <Typography color="secondary" size="text-xs">
            {t('message.bpmn-elements-and-flows', {
              elements: t('message.bpmn-element-count', {
                count: elementCount,
              }),
              flows: t('message.bpmn-flow-count', { count: flowCount }),
            })}
          </Typography>
        </Box>
        <Box align="center" gap={4}>
          {savedAt !== undefined && (
            <Typography
              color="secondary"
              data-testid="process-saved-at"
              size="text-xs">
              {t('label.saved-at-time', { time: formatTime(savedAt) })}
            </Typography>
          )}
          <Typography color="secondary" size="text-xs">
            {t('label.bpmn-version')}
          </Typography>
        </Box>
      </Box>
    </div>
  );
};

export default ProcessStatusBar;
