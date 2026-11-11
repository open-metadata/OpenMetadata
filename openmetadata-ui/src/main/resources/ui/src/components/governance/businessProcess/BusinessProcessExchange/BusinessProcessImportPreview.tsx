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
import { Box, Typography } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { ImportError } from './bpmnExchange.constants';
import { ImportSummary } from './bpmnImport.utils';

const ERROR_MESSAGES: Record<ImportError['code'], string> = {
  empty: '',
  tooLarge: 'message.business-process-import-too-large',
  malformedJson: 'message.business-process-import-invalid-json',
  jsonWithoutXml: 'message.business-process-import-json-without-xml',
  malformedXml: 'message.business-process-import-malformed-xml',
  notBpmn: 'message.business-process-import-not-bpmn',
  dtd: 'message.business-process-import-dtd',
};

interface BusinessProcessImportPreviewProps {
  error?: ImportError;
  summary?: ImportSummary;
}

/** What the input parsed to, or why it did not. */
const BusinessProcessImportPreview = ({
  error,
  summary,
}: BusinessProcessImportPreviewProps) => {
  const { t } = useTranslation();
  const errorKey = error ? ERROR_MESSAGES[error.code] : '';

  if (error && errorKey) {
    return (
      <Typography
        as="p"
        color="danger"
        data-testid="business-process-import-error"
        size="text-sm">
        {t(errorKey, { detail: error.detail })}
      </Typography>
    );
  }
  if (!summary) {
    return null;
  }

  return (
    <Box data-testid="business-process-import-preview" direction="col" gap={1}>
      <Typography color="success" size="text-sm">
        {t('message.business-process-import-preview', {
          elements: t('message.bpmn-element-count', {
            count: summary.elements,
          }),
          flows: t('message.bpmn-flow-count', { count: summary.flows }),
          layout: summary.hasLayout
            ? t('message.business-process-layout-included')
            : t('message.business-process-auto-layout'),
        })}
      </Typography>
      {summary.keptElements > 0 && (
        <Typography color="secondary" size="text-xs">
          {t('message.business-process-import-kept', {
            count: summary.keptElements,
          })}
        </Typography>
      )}
    </Box>
  );
};

export default BusinessProcessImportPreview;
