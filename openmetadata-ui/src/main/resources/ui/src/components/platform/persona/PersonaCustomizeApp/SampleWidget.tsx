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

import { Box, Card, Typography } from '@openmetadata/ui-core-components';
import { startCase } from 'lodash';
import type { WidgetCommonProps } from '../../../../interface/customization.interface';
import customizeMyDataPageClassBase from '../../../../utils/CustomizeMyDataPageClassBase';
import { getMyDataWidgetBaseKey } from '../../../../utils/CustomizeMyDataPageWidgetUtils';
import TopicCardControls from '../../../MyData/Widgets/Common/TopicWidget/TopicCardControls';

/**
 * A Home widget as the picture the widget picker shows. It stands in for a
 * widget that would load, or act on, what the admin has access to.
 */
const SampleWidget = ({
  widgetKey,
  isEditView = false,
  handleRemoveWidget,
}: WidgetCommonProps) => {
  const baseKey = getMyDataWidgetBaseKey(widgetKey);
  const name = startCase(baseKey.split('.').pop());
  const image = customizeMyDataPageClassBase.getWidgetImageFromKey(baseKey);

  return (
    <Card
      className="tw:relative tw:h-full tw:overflow-hidden"
      data-testid={`sample-widget-${baseKey}`}>
      {image ? (
        <img
          alt={name}
          className="tw:h-full tw:w-full tw:object-cover tw:object-left-top tw:filter-(--widget-preview-filter)"
          src={image}
        />
      ) : (
        <Box className="tw:p-5">
          <Typography size="text-sm" weight="semibold">
            {name}
          </Typography>
        </Box>
      )}
      <Box className="tw:absolute tw:top-4 tw:right-4 tw:rounded-md tw:bg-primary">
        <TopicCardControls
          handleRemoveWidget={handleRemoveWidget}
          isEditView={isEditView}
          widgetKey={widgetKey}
        />
      </Box>
    </Card>
  );
};

export default SampleWidget;
