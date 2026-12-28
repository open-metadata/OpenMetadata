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
  Card,
  Toggle,
  Typography,
} from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { useArchitectureLayers } from '../../../../hooks/lineage/useArchitectureLayers';
import { useLineageStore } from '../../../../hooks/useLineageStore';
import { ArchitectureLayerTag } from '../ArchitectureLayerTag/ArchitectureLayerTag.component';

/**
 * The legend of the Architecture Layer overlay: each layer with its colour, in
 * layer order, and the "Group by layer" toggle. Shown only while the overlay
 * is on.
 */
export const ArchitectureLayerLegend = () => {
  const { t } = useTranslation();
  const { isEnabled, layers } = useArchitectureLayers();
  const isGrouped = useLineageStore((s) => s.isGroupedByArchitectureLayer);
  const setGrouped = useLineageStore((s) => s.setGroupedByArchitectureLayer);

  if (!isEnabled) {
    return null;
  }

  return (
    <Card data-testid="architecture-layer-legend" size="sm">
      <Card.Content>
        <Box direction="col" gap={2}>
          <Typography size="text-xs" weight="semibold">
            {t('label.architecture-layer-plural')}
          </Typography>
          <Box direction="col" gap={1}>
            {layers.map((layer, index) => (
              <ArchitectureLayerTag key={layer.name} match={{ layer, index }} />
            ))}
          </Box>
          <Toggle
            isSelected={isGrouped}
            label={t('label.group-by-layer')}
            size="sm"
            onChange={setGrouped}
          />
        </Box>
      </Card.Content>
    </Card>
  );
};
