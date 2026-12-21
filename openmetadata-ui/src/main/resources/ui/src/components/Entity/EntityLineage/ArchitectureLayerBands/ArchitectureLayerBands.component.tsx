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
import { Typography } from '@openmetadata/ui-core-components';
import { CSSProperties, useMemo } from 'react';
import { useNodes, useViewport } from 'reactflow';
import { useArchitectureLayers } from '../../../../hooks/lineage/useArchitectureLayers';
import { useLineageStore } from '../../../../hooks/useLineageStore';
import { getArchitectureLayerColor } from '../../../../utils/Lineage/architectureLayer.utils';
import {
  ArchitectureLayerBand,
  getArchitectureLayerBands,
} from '../../../../utils/Lineage/architectureLayerLayout.utils';

// A light tint and a dashed border in the layer colour.
const BAND_CLASS_NAME = [
  'tw:absolute tw:rounded-2xl tw:border tw:border-dashed',
  'tw:border-[color-mix(in_srgb,var(--architecture-layer-color)_40%,transparent)]',
  'tw:bg-[color-mix(in_srgb,var(--architecture-layer-color)_8%,transparent)]',
].join(' ');

/** Places a column on the canvas, in canvas coordinates, in its layer colour. */
const getBandStyle = (band: ArchitectureLayerBand): CSSProperties =>
  ({
    left: band.x,
    top: band.y,
    width: band.width,
    height: band.height,
    '--architecture-layer-color': getArchitectureLayerColor(band),
  } as CSSProperties);

const Band = ({ band }: { band: ArchitectureLayerBand }) => {
  const style = useMemo(() => getBandStyle(band), [band]);

  return (
    <div
      className={BAND_CLASS_NAME}
      data-testid={`architecture-layer-band-${band.index}`}
      style={style}>
      <Typography
        as="span"
        className="tw:absolute tw:top-3 tw:left-4 tw:text-(--architecture-layer-color)"
        size="text-sm"
        weight="semibold">
        {band.layer.name}
      </Typography>
    </div>
  );
};

/**
 * Draws a tinted column behind each architecture layer while the canvas is
 * grouped by layer. It sits under the edges and nodes, and follows the
 * viewport as the canvas pans and zooms.
 */
export const ArchitectureLayerBands = () => {
  const { isEnabled, layers, matchLayer } = useArchitectureLayers();
  const isGrouped = useLineageStore((s) => s.isGroupedByArchitectureLayer);
  const partitions = useLineageStore((s) => s.architectureLayerPartitions);
  const nodes = useNodes();
  const { x, y, zoom } = useViewport();

  const bands = useMemo(
    () =>
      isEnabled && isGrouped
        ? getArchitectureLayerBands(nodes, partitions, layers, matchLayer)
        : [],
    [isEnabled, isGrouped, nodes, partitions, layers, matchLayer]
  );
  const viewportStyle = useMemo(
    () => ({ transform: `translate(${x}px, ${y}px) scale(${zoom})` }),
    [x, y, zoom]
  );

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
          <Band band={band} key={band.index} />
        ))}
      </div>
    </div>
  );
};
