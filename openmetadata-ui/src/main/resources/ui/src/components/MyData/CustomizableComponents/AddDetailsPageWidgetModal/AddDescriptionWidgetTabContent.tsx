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
import { Box, Divider, Typography } from '@openmetadata/ui-core-components';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { GRID_SIZE_COLUMNS } from '../../../../constants/CustomizeWidgets.constants';
import { WidgetStylePicker } from '../../../common/WidgetSettings/WidgetStylePicker';
import {
  DESCRIPTION_WIDGET_STYLES,
  DESCRIPTION_WIDGET_STYLE_GRID_SIZE,
  DESCRIPTION_WIDGET_STYLE_TEXT_KEYS,
} from './AddDescriptionWidgetTabContent.constants';
import { DescriptionWidgetStyle } from './AddDescriptionWidgetTabContent.interface';
import { AddDetailsPageWidgetTabContentProps } from './AddDetailsPageWidgetTabContent.interface';
import { AddWidgetPanel } from './AddWidgetPanel';
import { DescriptionStyleIllustration } from './DescriptionStyleIllustration';
import { DescriptionWidgetPreview } from './DescriptionWidgetPreview';

export const AddDescriptionWidgetTabContent = ({
  maxGridSizeSupport,
  widget,
  onAdd,
  onCancel,
}: AddDetailsPageWidgetTabContentProps) => {
  const { t } = useTranslation();
  const [style, setStyle] = useState<DescriptionWidgetStyle>('compact');
  const widgetSize =
    GRID_SIZE_COLUMNS[DESCRIPTION_WIDGET_STYLE_GRID_SIZE[style]];
  const canAdd = widgetSize <= maxGridSizeSupport;
  const styleLabel = t(DESCRIPTION_WIDGET_STYLE_TEXT_KEYS[style].label);

  return (
    <AddWidgetPanel
      canAdd={canAdd}
      summary={canAdd ? undefined : t('message.can-not-add-widget')}
      onAdd={() => onAdd(widget, widgetSize)}
      onCancel={onCancel}>
      <Box direction="col" gap={6}>
        <Box direction="col" gap={4}>
          <Box direction="col" gap={1}>
            <Typography
              as="h3"
              className="not-prose tw:m-0 tw:text-primary"
              size="text-sm"
              weight="semibold">
              {t('label.widget-style')}
            </Typography>
            <Typography color="secondary" size="text-sm">
              {t('message.description-widget-style-description')}
            </Typography>
          </Box>
          <WidgetStylePicker
            options={DESCRIPTION_WIDGET_STYLES.map((id) => ({
              id,
              label: t(DESCRIPTION_WIDGET_STYLE_TEXT_KEYS[id].label),
              description: t(
                DESCRIPTION_WIDGET_STYLE_TEXT_KEYS[id].description
              ),
              hint: t(DESCRIPTION_WIDGET_STYLE_TEXT_KEYS[id].hint),
            }))}
            renderIllustration={(id, isSelected) => (
              <DescriptionStyleIllustration
                isSelected={isSelected}
                style={id}
              />
            )}
            value={style}
            onChange={setStyle}
          />
        </Box>
        <Divider />
        <Box direction="col" gap={3}>
          <Box align="center" justify="between">
            <Typography
              as="span"
              className="tw:text-primary"
              size="text-sm"
              weight="semibold">
              {t('label.preview')}
            </Typography>
            <Typography className="tw:text-tertiary" size="text-xs">
              {styleLabel}
            </Typography>
          </Box>
          <DescriptionWidgetPreview style={style} />
        </Box>
      </Box>
    </AddWidgetPanel>
  );
};
