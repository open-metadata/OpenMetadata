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
import {
  getArchitectureLayerColor,
  MatchedArchitectureLayer,
} from '../../../../utils/Lineage/architectureLayer.utils';

/** The architecture layer a lineage node belongs to, in the layer's colour. */
export const ArchitectureLayerTag = ({
  match,
}: {
  match?: MatchedArchitectureLayer;
}) => {
  const { t } = useTranslation();

  if (!match) {
    return null;
  }

  const color = getArchitectureLayerColor(match);

  return (
    <Box
      align="center"
      aria-label={`${t('label.architecture-layer')}: ${match.layer.name}`}
      className="architecture-layer-tag"
      data-testid="architecture-layer-tag"
      gap={2}>
      <span
        aria-hidden="true"
        className="tw:size-2 tw:shrink-0 tw:rounded-full"
        style={{ backgroundColor: color }} // style-guard-allow: user-picked layer colour
      />
      <Typography
        as="span"
        className="tw:truncate tw:text-secondary"
        size="text-xs"
        weight="semibold">
        {match.layer.name}
      </Typography>
    </Box>
  );
};
