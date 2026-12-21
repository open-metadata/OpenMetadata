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
import { useMemo } from 'react';
import { useNodes, useViewport } from 'reactflow';
import { useArchitectureLayers } from '../../../../hooks/lineage/useArchitectureLayers';
import { useLineageStore } from '../../../../hooks/useLineageStore';
import { getArchitectureLayerBands } from '../../../../utils/Lineage/architectureLayerLayout.utils';
import { ArchitectureLayerTag } from '../ArchitectureLayerTag/ArchitectureLayerTag.component';
import { ARCHITECTURE_LAYER_BAND_CLASS_NAME } from './ArchitectureLayerBands.constants';
import { getBandStyle, getViewportStyle } from './ArchitectureLayerBands.utils';

/**
 * Draws a tinted column behind each architecture layer while the canvas is
 * grouped by layer. It sits under the edges and nodes, and follows the
 * viewport as the canvas pans and zooms. The PNG export draws the same bands
 * itself (drawArchitectureLayerBandsForExport).
 */
export const ArchitectureLayerBands = () => {
  const { isEnabled, layers, matchLayer } = useArchitectureLayers();
  const isGrouped = useLineageStore((s) => s.isGroupedByArchitectureLayer);
  const partitions = useLineageStore((s) => s.architectureLayerPartitions);
  const nodes = useNodes();
  const viewport = useViewport();

  const bands = useMemo(
    () =>
      isEnabled && isGrouped
        ? getArchitectureLayerBands(nodes, partitions, layers, matchLayer)
        : [],
    [isEnabled, isGrouped, nodes, partitions, layers, matchLayer]
  );
  const viewportStyle = useMemo(() => getViewportStyle(viewport), [viewport]);

  if (bands.length === 0) {
    return null;
  }

  return (
    <div
      aria-hidden
      // Under the canvas edges (`.lineage-canvas-container`, mounted after
      // this) and the nodes.
      className="tw:pointer-events-none tw:absolute tw:inset-0 tw:z-0 tw:overflow-hidden"
      data-testid="architecture-layer-bands">
      <div
        className="tw:absolute tw:top-0 tw:left-0 tw:origin-top-left"
        style={viewportStyle}>
        {bands.map((band) => (
          <div
            className={ARCHITECTURE_LAYER_BAND_CLASS_NAME}
            data-testid={`architecture-layer-band-${band.index}`}
            key={band.index}
            style={getBandStyle(band)}>
            <div className="tw:absolute tw:top-3 tw:left-4">
              <ArchitectureLayerTag match={band} />
            </div>
          </div>
        ))}
      </div>
    </div>
  );
};
