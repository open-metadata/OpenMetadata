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
import type { FC, ReactElement, ReactNode, SVGProps } from 'react';

export type IconComponent = FC<
  SVGProps<SVGSVGElement> & { color?: string; size?: number }
>;

type SvgElementProps = Record<string, unknown> & { children?: ReactNode };

// SVG attributes React spells in camelCase that keep that case in markup; every
// other camelCase prop (strokeWidth, stopColor...) is kebab-cased.
const CASE_SENSITIVE_ATTRIBUTES = new Set([
  'attributeName',
  'attributeType',
  'baseFrequency',
  'clipPathUnits',
  'diffuseConstant',
  'edgeMode',
  'filterUnits',
  'gradientTransform',
  'gradientUnits',
  'kernelMatrix',
  'kernelUnitLength',
  'keyPoints',
  'keySplines',
  'keyTimes',
  'lengthAdjust',
  'limitingConeAngle',
  'markerHeight',
  'markerUnits',
  'markerWidth',
  'maskContentUnits',
  'maskUnits',
  'numOctaves',
  'pathLength',
  'patternContentUnits',
  'patternTransform',
  'patternUnits',
  'pointsAtX',
  'pointsAtY',
  'pointsAtZ',
  'preserveAlpha',
  'preserveAspectRatio',
  'primitiveUnits',
  'refX',
  'refY',
  'repeatCount',
  'repeatDur',
  'specularConstant',
  'specularExponent',
  'spreadMethod',
  'startOffset',
  'stdDeviation',
  'stitchTiles',
  'surfaceScale',
  'systemLanguage',
  'tableValues',
  'targetX',
  'targetY',
  'textLength',
  'viewBox',
  'xChannelSelector',
  'yChannelSelector',
  'zoomAndPan',
]);

const NAMESPACED_ATTRIBUTES: Record<string, string> = {
  xlinkHref: 'xlink:href',
  xmlnsXlink: 'xmlns:xlink',
  xmlSpace: 'xml:space',
};

const NON_MARKUP_PROPS = new Set(['children', 'className', 'style', 'key']);

const toAttributeName = (prop: string) =>
  NAMESPACED_ATTRIBUTES[prop] ??
  (CASE_SENSITIVE_ATTRIBUTES.has(prop)
    ? prop
    : prop.replace(/[A-Z]/g, (letter) => `-${letter.toLowerCase()}`));

const escapeAttribute = (value: unknown) =>
  String(value)
    .replace(/&/g, '&amp;')
    .replace(/"/g, '&quot;')
    .replace(/</g, '&lt;');

const serialize = (node: ReactNode): string => {
  if (node === null || node === undefined || typeof node === 'boolean') {
    return '';
  }
  if (typeof node === 'string' || typeof node === 'number') {
    return String(node);
  }
  if (Array.isArray(node)) {
    return node.map(serialize).join('');
  }

  const element = node as ReactElement<SvgElementProps>;
  if (typeof element.type === 'function') {
    return serialize((element.type as FC<SvgElementProps>)(element.props));
  }

  const attributes = Object.entries(element.props)
    .filter(
      ([prop, value]) =>
        !NON_MARKUP_PROPS.has(prop) &&
        value !== undefined &&
        value !== null &&
        value !== false
    )
    .map(
      ([prop, value]) => `${toAttributeName(prop)}="${escapeAttribute(value)}"`
    )
    .join(' ');
  const tag = String(element.type);

  return `<${tag}${attributes ? ` ${attributes}` : ''}>${serialize(
    element.props.children
  )}</${tag}>`;
};

/**
 * Renders an icon component to an SVG data URL, for the places that need an image
 * URL rather than a React node: `<img src>` logos and canvas-drawn graph nodes.
 * An image cannot read theme tokens, so the colour is baked in. Pass
 * `dimensions` for a non-square mark (e.g. a wordmark) so the image keeps its
 * aspect ratio instead of being letterboxed into a square.
 */
export const getIconDataUrl = (
  Icon: IconComponent,
  color: string,
  size = 24,
  dimensions?: { width: number; height: number }
): string => {
  const markup = serialize(Icon({ color, size, ...dimensions })).replace(
    '<svg',
    '<svg xmlns="http://www.w3.org/2000/svg"'
  );

  return `data:image/svg+xml,${encodeURIComponent(markup)}`;
};
