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
import type { Node } from 'reactflow';
import {
  ArchitectureLayerBand,
  getArchitectureLayerBands,
} from '../../utils/Lineage/architectureLayerLayout.utils';
import { useLineageStore } from '../useLineageStore';
import { useArchitectureLayers } from './useArchitectureLayers';

const NO_BANDS: ArchitectureLayerBand[] = [];

/**
 * The layer columns to draw on the lineage canvas: one per layer that has
 * nodes, while the Architecture Layer overlay is on and the canvas is grouped
 * by layer. Otherwise none.
 */
export const useArchitectureLayerBands = (
  nodes: Node[],
  enabled: boolean
): ArchitectureLayerBand[] => {
  const { isEnabled, layers, matchLayer } = useArchitectureLayers();
  const isGrouped = useLineageStore((s) => s.isGroupedByArchitectureLayer);
  const partitions = useLineageStore((s) => s.architectureLayerPartitions);

  return useMemo(
    () =>
      enabled && isEnabled && isGrouped
        ? getArchitectureLayerBands(nodes, partitions, layers, matchLayer)
        : NO_BANDS,
    [enabled, isEnabled, isGrouped, nodes, partitions, layers, matchLayer]
  );
};
