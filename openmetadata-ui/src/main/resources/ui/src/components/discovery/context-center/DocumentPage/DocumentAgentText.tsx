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
import { FC, useEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { ContextMemory } from '../../../../generated/entity/context/contextMemory';
import { ContextFile } from '../../../../generated/entity/data/contextFile';
import Loader from '../../../common/Loader/Loader';
import {
  DocumentPageState,
  getDocumentPageState,
  getMarkedText,
} from './documentPage.utils';
import { useDocumentText } from './useDocumentPage';

const UNREAD_MESSAGE_KEYS: Partial<Record<DocumentPageState, string>> = {
  [DocumentPageState.NotProcessed]: 'message.document-text-not-processed',
  [DocumentPageState.Processing]: 'message.document-text-processing',
  [DocumentPageState.Failed]: 'message.document-text-failed',
  [DocumentPageState.Unsupported]: 'message.document-text-unsupported',
};

interface DocumentAgentTextProps {
  file: ContextFile;
  /** The memory whose passage is marked in the text. */
  selectedMemory?: ContextMemory;
}

const DocumentAgentText: FC<DocumentAgentTextProps> = ({
  file,
  selectedMemory,
}) => {
  const { t } = useTranslation();
  const markRef = useRef<HTMLElement>(null);
  const { text, isLoading, isFindingPassage, passageRange } = useDocumentText(
    file,
    selectedMemory
  );

  useEffect(() => {
    if (passageRange) {
      markRef.current?.scrollIntoView({ block: 'center' });
    }
  }, [passageRange]);

  const unreadMessageKey = UNREAD_MESSAGE_KEYS[getDocumentPageState(file)];

  if (isLoading) {
    return <Loader />;
  }

  if (unreadMessageKey || !text) {
    return (
      <Typography
        as="p"
        className="tw:p-8 tw:text-center"
        color="secondary"
        data-testid="document-text-unread">
        {t(unreadMessageKey ?? 'message.document-text-empty')}
      </Typography>
    );
  }

  const { before, marked, after, isTruncated } = getMarkedText(
    text,
    passageRange
  );
  const isPassageMissing =
    Boolean(selectedMemory) && !isFindingPassage && !passageRange;

  return (
    <div className="tw:h-full tw:overflow-auto tw:p-4">
      {isPassageMissing ? (
        <Typography
          as="p"
          className="tw:pb-3"
          color="secondary"
          data-testid="passage-not-found"
          size="text-sm">
          {t('message.memory-passage-not-found')}
        </Typography>
      ) : null}
      <pre
        className="tw:font-sans tw:text-sm tw:break-words tw:whitespace-pre-wrap tw:text-primary"
        data-testid="document-text">
        {before}
        {marked ? (
          <mark
            className="tw:bg-utility-yellow-100 tw:text-primary"
            data-testid="memory-passage"
            ref={markRef}>
            {marked}
          </mark>
        ) : null}
        {after}
      </pre>
      {isTruncated ? (
        <Typography
          as="p"
          className="tw:p-4 tw:text-center"
          color="secondary"
          size="text-sm">
          {t('message.file-preview-text-truncated')}
        </Typography>
      ) : null}
    </div>
  );
};

export default DocumentAgentText;
