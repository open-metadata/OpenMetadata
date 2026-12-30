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
  ArrowCircleBrokenUp,
  Article,
  Plus,
  Stars01,
} from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import FeaturesPlaceholder from '../../common/EmptyPlaceholder/FeaturesPlaceholder';

interface ArticlesEmptyStateProps {
  canCreate: boolean;
  onCreateArticle: () => void;
}

const ArticlesEmptyState: FC<ArticlesEmptyStateProps> = ({
  canCreate,
  onCreateArticle,
}) => {
  const { t } = useTranslation();

  return (
    <div className="tw:relative tw:flex-1 tw:min-h-0 tw:overflow-hidden tw:rounded-xl">
      <FeaturesPlaceholder
        actions={
          canCreate
            ? [
                {
                  color: 'primary',
                  iconLeading: Plus,
                  key: 'new-article',
                  label: t('label.new-article'),
                  onClick: onCreateArticle,
                },
              ]
            : []
        }
        description={t('message.context-center-articles-empty-subtitle')}
        features={[
          {
            key: 'create',
            icon: <Article className="tw:text-fg-brand-primary" />,
            title: t('label.create-an-article'),
            description: t(
              'message.context-center-articles-empty-feature-create'
            ),
          },
          {
            key: 'publish',
            icon: (
              <ArrowCircleBrokenUp className="tw:text-fg-warning-primary" />
            ),
            title: t('label.publish-and-version'),
            description: t(
              'message.context-center-articles-empty-feature-publish'
            ),
          },
          {
            key: 'ai',
            icon: <Stars01 className="tw:text-fg-success-primary" />,
            title: t('label.ai-takes-it-from-there'),
            description: t('message.context-center-articles-empty-feature-ai'),
          },
        ]}
        title={t('label.write-it-once-let-ai-answer-it-forever')}
      />
    </div>
  );
};

export default ArticlesEmptyState;
