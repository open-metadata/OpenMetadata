/*
 *  Copyright 2023 Collate.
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

import { Box, Grid, Typography } from '@openmetadata/ui-core-components';
import { getLayoutGutter } from '../../../../../utils/common/layout.utils';

import { useTranslation } from 'react-i18next';
import { MAX_CHAR_LIMIT_ENTITY_SUMMARY } from '../../../../../constants/constants';
import { isTierTag } from '../../../../../utils/TablePureUtils';
import { prepareConstraintIcon } from '../../../../../utils/TableUtils';
import { getTagValue } from '../../../../../utils/TagsPureUtils';
import AppBadge from '../../../../common/Badge/Badge.component';
import RichTextEditorPreviewerV1 from '../../../../common/RichTextEditor/RichTextEditorPreviewerV1';
import TagsViewer from '../../../../Tag/TagsViewer/TagsViewer';
import { SummaryListItemProps } from './SummaryListItems.interface';

function SummaryListItem({
  entityDetails,
  isColumnsData,
}: SummaryListItemProps) {
  const { t } = useTranslation();

  return (
    <Grid.Item
      className="layout-column"
      data-testid="summary-list-item"
      key={entityDetails.name}
      span={24}>
      <div className="summary-list-item-container tw:mb-4 tw:rounded-xl tw:bg-primary_alt tw:p-4">
        <Grid className="layout-row layout-grid" style={getLayoutGutter(0, 8)}>
          <Grid.Item
            className="layout-column d-flex items-baseline"
            data-testid="title-container"
            span={24}>
            {isColumnsData &&
              prepareConstraintIcon({
                columnName: entityDetails.name,
                columnConstraint: entityDetails.columnConstraint,
                tableConstraints: entityDetails.tableConstraints,
                iconClassName: 'm-r-xss',
                iconWidth: '14px',
              })}
            <Typography
              className="m-r-xs"
              ellipsis={{ tooltip: entityDetails.title }}>
              {entityDetails.title}
            </Typography>

            {entityDetails.type && (
              <AppBadge
                bgColor="#E6DDFF80"
                className="m-l-auto"
                color="#703EFD"
                data-testid="entity-type"
                label={entityDetails.type}
              />
            )}
          </Grid.Item>

          {entityDetails.algorithm && (
            <Grid.Item className="layout-column" span={24}>
              <Box
                inline
                align="center"
                className="layout-space layout-space-horizontal h-6"
                gap={1}
                itemClassName="layout-space-item">
                <Typography color="secondary">{`${t(
                  'label.algorithm'
                )}:`}</Typography>
                <Typography
                  className="font-medium text-grey-body"
                  data-testid="algorithm">
                  {entityDetails.algorithm}
                </Typography>
              </Box>
            </Grid.Item>
          )}

          <Grid.Item className="layout-column" span={24}>
            <Typography as="div" className="text-grey-body m-y-0">
              {entityDetails.description ? (
                <RichTextEditorPreviewerV1
                  markdown={entityDetails.description || ''}
                  maxLength={MAX_CHAR_LIMIT_ENTITY_SUMMARY}
                />
              ) : (
                <Typography className="text-sm no-data-chip-placeholder">
                  {t('label.no-entity', { entity: t('label.description') })}
                </Typography>
              )}
            </Typography>
          </Grid.Item>
          {entityDetails.tags && entityDetails.tags.length !== 0 && (
            <Grid.Item
              className="layout-column flex-grow"
              data-testid="tags-viewer"
              span={24}>
              <TagsViewer
                sizeCap={2}
                tags={(entityDetails.tags || [])
                  .filter((tag) => !isTierTag(tag.tagFQN))
                  .map((tag) => getTagValue(tag))}
              />
            </Grid.Item>
          )}
        </Grid>
      </div>
    </Grid.Item>
  );
}

export default SummaryListItem;
