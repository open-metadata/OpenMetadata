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
import { ImportedAsset } from './bpmnImport.utils';
import { ImportReport } from './businessProcessCreate.utils';

const AssetGroup = ({
  assets,
  messageKey,
}: {
  assets: ImportedAsset[];
  messageKey: string;
}) => {
  const { t } = useTranslation();

  return assets.length > 0 ? (
    <Box direction="col" gap={1}>
      <Typography size="text-sm" weight="medium">
        {t(messageKey, { count: assets.length })}
      </Typography>
      {assets.map(({ elementId, fullyQualifiedName }) => (
        <Typography
          color="secondary"
          key={`${elementId}:${fullyQualifiedName}`}
          size="text-xs">
          {`${elementId} · ${fullyQualifiedName}`}
        </Typography>
      ))}
    </Box>
  ) : null;
};

/** What an import could not apply, shown before the user continues to the new draft. */
const BusinessProcessImportReport = ({ report }: { report: ImportReport }) => {
  const { t } = useTranslation();

  return (
    <Box data-testid="business-process-import-report" direction="col" gap={3}>
      {report.unresolvedOwner !== undefined && (
        <Typography as="p" size="text-sm">
          {t('message.business-process-import-owner-unresolved', {
            name: report.unresolvedOwner,
          })}
        </Typography>
      )}
      {report.unresolved.length + report.refused.length > 0 && (
        <Typography as="p" size="text-sm">
          {t('message.business-process-import-links-not-applied')}
        </Typography>
      )}
      <AssetGroup
        assets={report.unresolved}
        messageKey="message.business-process-import-links-unresolved"
      />
      <AssetGroup
        assets={report.refused}
        messageKey="message.business-process-import-links-refused"
      />
    </Box>
  );
};

export default BusinessProcessImportReport;
