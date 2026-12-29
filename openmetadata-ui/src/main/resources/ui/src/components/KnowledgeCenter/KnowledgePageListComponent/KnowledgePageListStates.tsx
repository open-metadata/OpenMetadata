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
  Box,
  Grid,
  Skeleton,
  SkeletonParagraph,
} from '@openmetadata/ui-core-components';
import { Lock01, NoSearch } from '@openmetadata/ui-core-components/icons';
import { uniqueId } from 'lodash';
import { useTranslation } from 'react-i18next';
import NoSearchResultsPlaceholder from '../../common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import PermissionPlaceholder from '../../common/EmptyPlaceholder/PermissionPlaceholder';
import SomethingWentWrongPlaceholder from '../../common/EmptyPlaceholder/SomethingWentWrongPlaceholder';

/** The listing's loading placeholder — four skeleton knowledge cards. */
export const KnowledgePageListSkeleton = () => (
  <Grid className="tw:gap-y-14" data-testid="knowledge-page-skeleton">
    {Array.from({ length: 4 }).map(() => (
      <Grid.Item className="knowledge-card-col" key={uniqueId()} span={24}>
        <Grid rowGap="4">
          <Grid.Item span={24}>
            <Box
              inline
              align="center"
              className="layout-space layout-space-horizontal"
              gap={2}
              itemClassName="layout-space-item">
              <div className="tw:flex tw:items-center tw:gap-4">
                <Skeleton animation={false} variant="circular" width={40} />
                <Skeleton animation={false} height={16} width={100} />
              </div>
              <Skeleton animation={false} height={16} width={150} />
            </Box>
          </Grid.Item>
          <Grid.Item span={24}>
            <SkeletonParagraph className="m-b-sm" rows={1} title={false} />
            <SkeletonParagraph rows={2} title={false} />
          </Grid.Item>
          <Grid.Item span={24}>
            <Box
              inline
              align="center"
              className="layout-space layout-space-horizontal"
              gap={2}
              itemClassName="layout-space-item">
              <Skeleton height={16} width={100} />
              <Skeleton height={16} width={100} />
              <Skeleton height={16} width={100} />
            </Box>
          </Grid.Item>
        </Grid>
      </Grid.Item>
    ))}
  </Grid>
);

export const KnowledgePageAccessDenied = () => {
  const { t } = useTranslation();

  return (
    <div className="tw:relative tw:flex-1 tw:min-h-0">
      <PermissionPlaceholder
        description={t('message.no-access-placeholder', {
          entity: t('label.view-entity', {
            entity: t('label.article-plural'),
          }),
        })}
        icon={<Lock01 />}
        title={t('label.access-denied')}
      />
    </div>
  );
};

export const KnowledgePageNoSearchResults = () => {
  const { t } = useTranslation();

  return (
    <div className="tw:relative tw:min-h-[320px] tw:py-12">
      <NoSearchResultsPlaceholder
        description={t('message.check-spelling-or-try-different-term')}
        icon={<NoSearch />}
        title={t('label.no-matching-results')}
      />
    </div>
  );
};

export const KnowledgePageListErrorState = ({
  onReload,
}: {
  onReload: () => void;
}) => (
  <div className="tw:relative tw:flex-1 tw:min-h-[320px]">
    <SomethingWentWrongPlaceholder onReload={onReload} />
  </div>
);
