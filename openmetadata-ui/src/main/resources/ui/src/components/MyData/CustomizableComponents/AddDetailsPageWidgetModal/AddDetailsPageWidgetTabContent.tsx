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
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { GRID_SIZE_COLUMNS } from '../../../../constants/CustomizeWidgets.constants';
import { PageType } from '../../../../generated/system/ui/page';
import { useCustomizeStore } from '../../../../pages/CustomizablePage/CustomizeStore';
import customizeDetailPageClassBase from '../../../../utils/CustomizeDetailPage/CustomizeDetailPageClassBase';
import { AddDetailsPageWidgetTabContentProps } from './AddDetailsPageWidgetTabContent.interface';
import { AddWidgetPanel } from './AddWidgetPanel';

/** Pane of a plain widget: pick its size, preview it, add it. */
export const AddDetailsPageWidgetTabContent = ({
  maxGridSizeSupport,
  widget,
  onAdd,
  onCancel,
}: AddDetailsPageWidgetTabContentProps) => {
  const { t } = useTranslation();
  const { currentPageType } = useCustomizeStore();
  // Widgets with a style choice (Description, Custom properties) have their own panel.
  const widgetSize = GRID_SIZE_COLUMNS[widget.data.gridSizes[0]];
  const canAdd = widgetSize <= maxGridSizeSupport;

  const widgetImage = useMemo(
    () =>
      currentPageType === PageType.Glossary ||
      currentPageType === PageType.GlossaryTerm
        ? customizeDetailPageClassBase.getGlossaryWidgetImageFromKey(
            widget.fullyQualifiedName,
            widgetSize
          )
        : customizeDetailPageClassBase.getDetailPageWidgetImageFromKey(
            widget.fullyQualifiedName,
            widgetSize
          ),
    [currentPageType, widget.fullyQualifiedName, widgetSize]
  );

  return (
    <AddWidgetPanel
      canAdd={canAdd}
      summary={canAdd ? undefined : t('message.can-not-add-widget')}
      onAdd={() => onAdd(widget, widgetSize)}
      onCancel={onCancel}>
      <Box align="center" direction="col" gap={4}>
        {widgetImage && (
          <img
            alt={widget.name}
            className="tw:max-w-full tw:filter-(--widget-preview-filter)"
            data-testid="widget-image"
            src={widgetImage}
          />
        )}
        {widget.description && (
          <Typography
            className="tw:text-center tw:text-tertiary"
            data-testid="widget-description"
            size="text-sm">
            {widget.description}
          </Typography>
        )}
      </Box>
    </AddWidgetPanel>
  );
};
