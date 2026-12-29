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
import {
  Documents,
  Stars01,
  UploadCloud01,
} from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import FeaturesPlaceholder from '../../common/EmptyPlaceholder/FeaturesPlaceholder';

interface DocumentsEmptyStateProps {
  hasCreatePermission: boolean;
  onUploadFile: () => void;
}

const DocumentsEmptyState: FC<DocumentsEmptyStateProps> = ({
  hasCreatePermission,
  onUploadFile,
}) => {
  const { t } = useTranslation();

  return (
    <div className="tw:relative tw:flex-1 tw:min-h-0 tw:overflow-hidden tw:rounded-xl">
      <FeaturesPlaceholder
        actions={
          hasCreatePermission
            ? [
                {
                  color: 'primary',
                  key: 'upload-file',
                  label: t('label.upload-file'),
                  onClick: onUploadFile,
                },
              ]
            : []
        }
        description={t('message.context-center-documents-empty-subtitle')}
        features={[
          {
            key: 'upload',
            icon: <UploadCloud01 className="tw:text-fg-brand-primary" />,
            title: t('label.upload-files'),
            description: t(
              'message.context-center-documents-empty-feature-upload'
            ),
          },
          {
            key: 'organize',
            icon: <Documents className="tw:text-fg-warning-primary" />,
            title: t('label.organize-with-folders'),
            description: t(
              'message.context-center-documents-empty-feature-organize'
            ),
          },
          {
            key: 'retrieve',
            icon: <Stars01 className="tw:text-fg-success-primary" />,
            title: t('label.ai-retrieves-the-rest'),
            description: t(
              'message.context-center-documents-empty-feature-retrieve'
            ),
          },
        ]}
        title={t('label.your-files-ready-for-ai-retrieval')}
      />
    </div>
  );
};

export default DocumentsEmptyState;
