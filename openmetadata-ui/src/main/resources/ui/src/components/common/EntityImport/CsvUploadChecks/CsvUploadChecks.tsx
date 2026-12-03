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
import { Alert, Box } from '@openmetadata/ui-core-components';
import { isEmpty } from 'lodash';
import { useTranslation } from 'react-i18next';
import { CSV_UPLOAD_VISIBLE_ISSUES } from '../../../../constants/BulkImport.constant';
import {
  getCsvUploadIssueText,
  getCsvUploadNoteText,
  NormalizedCsvUpload,
} from '../../../../utils/CSV/CsvUpload.utils';

interface CsvUploadChecksProps {
  upload?: NormalizedCsvUpload;
}

/**
 * What the browser changed in an uploaded CSV, and the rows it already knows will be skipped. Shared
 * by every CSV import page so a file is reported the same way wherever it is uploaded.
 */
const CsvUploadChecks = ({ upload }: CsvUploadChecksProps) => {
  const { t } = useTranslation();
  if (!upload || (isEmpty(upload.notes) && isEmpty(upload.issues))) {
    return null;
  }
  const issueLines = upload.issues
    .slice(0, CSV_UPLOAD_VISIBLE_ISSUES)
    .map((issue) => getCsvUploadIssueText(issue, t));
  const hiddenIssueCount = upload.issues.length - issueLines.length;

  return (
    <Box className="tw:mt-4" direction="col" gap={3}>
      {!isEmpty(upload.notes) && (
        <Alert
          data-testid="csv-upload-notes"
          title={t('message.csv-upload-prepared')}
          variant="gray">
          <ul className="tw:list-disc tw:pl-5">
            {upload.notes.map((note) => (
              <li key={note.kind}>{getCsvUploadNoteText(note, t)}</li>
            ))}
          </ul>
        </Alert>
      )}
      {upload.issueRowCount > 0 && (
        <Alert
          data-testid="csv-upload-issues"
          title={t('message.csv-upload-rows-with-problems', {
            count: upload.issueRowCount,
          })}
          variant="warning">
          <ul className="tw:list-disc tw:pl-5">
            {issueLines.map((line) => (
              <li key={line}>{line}</li>
            ))}
            {hiddenIssueCount > 0 && (
              <li>
                {t('message.csv-upload-more-problems', {
                  count: hiddenIssueCount,
                })}
              </li>
            )}
          </ul>
        </Alert>
      )}
    </Box>
  );
};

export default CsvUploadChecks;
