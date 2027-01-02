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
import type { Node, Viewport } from 'reactflow';
import { LineageLayer } from '../../generated/configuration/lineageSettings';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import { useLineageStore } from '../../hooks/useLineageStore';
import { resolveCssColor } from '../common/cssColor.utils';
import {
  getArchitectureLayerColor,
  getArchitectureLayerMatcher,
} from './architectureLayer.utils';
import {
  ArchitectureLayerBand,
  getArchitectureLayerBands,
} from './architectureLayerLayout.utils';

// Each layer column: a light tint of the layer colour, a dashed border, and
// a label with a dot in the layer colour and the layer name.
const BAND_RADIUS = 16;
const BAND_FILL_ALPHA = 0.08;
const BAND_BORDER_ALPHA = 0.4;
const BAND_BORDER_DASH = [6, 4];
const LABEL_LEFT = 16;
const LABEL_TOP = 12;
const LABEL_LINE_HEIGHT = 18;
const LABEL_DOT_RADIUS = 4;
const LABEL_GAP = 8;
const LABEL_FONT_SIZE = 12;
const LABEL_TEXT_COLOR = 'var(--tw-text-color-secondary)';
const LABEL_TEXT_FALLBACK = '#414651'; // style-guard-allow: canvas needs a literal fallback
const LAYER_COLOR_FALLBACK = '#717680'; // style-guard-allow: canvas needs a literal fallback

/**
 * The bands the canvas draws for the PNG export: none unless the canvas is
 * grouped by architecture layer.
 */
export const getArchitectureLayerBandsForExport = (
  nodes: Node[]
): ArchitectureLayerBand[] => {
  const {
    activeLayer,
    isGroupedByArchitectureLayer,
    architectureLayerPartitions,
  } = useLineageStore.getState();
  const layers =
    useApplicationStore.getState().appPreferences?.lineageConfig
      ?.architectureLayers ?? [];

  if (
    !isGroupedByArchitectureLayer ||
    !activeLayer?.includes(LineageLayer.ArchitectureLayer) ||
    layers.length === 0
  ) {
    return [];
  }

  return getArchitectureLayerBands(
    nodes,
    architectureLayerPartitions,
    layers,
    getArchitectureLayerMatcher(layers)
  );
};

const drawBand = (
  ctx: CanvasRenderingContext2D,
  band: ArchitectureLayerBand,
  fontFamily: string,
  textColor: string
) => {
  ctx.save();
  const color = resolveCssColor(
    getArchitectureLayerColor(band),
    LAYER_COLOR_FALLBACK
  );

  ctx.beginPath();
  if (typeof ctx.roundRect === 'function') {
    ctx.roundRect(band.x, band.y, band.width, band.height, BAND_RADIUS);
  } else {
    ctx.rect(band.x, band.y, band.width, band.height);
  }
  ctx.fillStyle = color;
  ctx.globalAlpha = BAND_FILL_ALPHA;
  ctx.fill();
  ctx.strokeStyle = color;
  ctx.globalAlpha = BAND_BORDER_ALPHA;
  ctx.lineWidth = 1;
  ctx.setLineDash(BAND_BORDER_DASH);
  ctx.stroke();
  ctx.setLineDash([]);
  ctx.globalAlpha = 1;

  // The label: a dot in the layer colour and the layer name, as on the canvas.
  const centerY = band.y + LABEL_TOP + LABEL_LINE_HEIGHT / 2;
  const dotX = band.x + LABEL_LEFT + LABEL_DOT_RADIUS;
  ctx.beginPath();
  ctx.arc(dotX, centerY, LABEL_DOT_RADIUS, 0, 2 * Math.PI);
  ctx.fillStyle = color;
  ctx.fill();
  ctx.font = `600 ${LABEL_FONT_SIZE}px ${fontFamily}`;
  ctx.textBaseline = 'middle';
  ctx.fillStyle = textColor;
  ctx.fillText(band.layer.name, dotX + LABEL_DOT_RADIUS + LABEL_GAP, centerY);
  ctx.restore();
};

/**
 * Draws the layer columns in canvas coordinates: the caller has already set
 * the viewport transform. The lineage canvas calls it before the edges, so
 * the columns sit under the edges and nodes; the PNG export uses it too.
 */
export const drawArchitectureLayerBands = (
  ctx: CanvasRenderingContext2D,
  bands: ArchitectureLayerBand[]
) => {
  if (bands.length === 0) {
    return;
  }

  const fontFamily = getComputedStyle(document.body).fontFamily;
  const textColor = resolveCssColor(LABEL_TEXT_COLOR, LABEL_TEXT_FALLBACK);
  bands.forEach((band) => drawBand(ctx, band, fontFamily, textColor));
};

/**
 * Returns the export's edge layer with the bands drawn under it, in the same
 * frame as the nodes and edges. With no bands, returns the edge layer as is.
 */
export const drawArchitectureLayerBandsUnder = (
  edgesCanvas: HTMLCanvasElement,
  bands: ArchitectureLayerBand[],
  viewport: Viewport,
  padding: number,
  pixelRatio: number
): HTMLCanvasElement => {
  if (bands.length === 0) {
    return edgesCanvas;
  }

  const canvas = document.createElement('canvas');
  canvas.width = edgesCanvas.width;
  canvas.height = edgesCanvas.height;
  const ctx = canvas.getContext('2d');
  if (!ctx) {
    return edgesCanvas;
  }

  ctx.save();
  ctx.scale(pixelRatio, pixelRatio);
  ctx.translate(viewport.x + padding, viewport.y + padding);
  ctx.scale(viewport.zoom, viewport.zoom);
  drawArchitectureLayerBands(ctx, bands);
  ctx.restore();

  ctx.drawImage(edgesCanvas, 0, 0);

  return canvas;
};
