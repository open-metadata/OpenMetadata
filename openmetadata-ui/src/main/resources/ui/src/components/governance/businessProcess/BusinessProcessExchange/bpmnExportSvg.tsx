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

import { renderToStaticMarkup } from 'react-dom/server';
import { resolveCssColor } from '../../../../utils/common/cssColor.utils';
import { parseBpmnXml } from '../ProcessCanvas/bpmnParse.utils';
import BpmnSvg from '../ProcessCanvas/BpmnSvg';

const CSS_VARIABLE = /var\(--[\w-]+,\s*([^)]+)\)/g;
const resolveVariable = (variable: string, fallback: string) =>
  resolveCssColor(variable, fallback.trim());
const TEST_ID = / data-testid="[^"]*"/g;

/**
 * The static diagram as a standalone file: no selection or link badges, and
 * every theme variable resolved to the colour the canvas shows, or to its
 * fallback when the page cannot resolve it.
 */
export const toSvgFile = (xml: string): string | undefined => {
  const parsed = parseBpmnXml(xml);
  if (!parsed.ok) {
    return undefined;
  }
  const markup = renderToStaticMarkup(<BpmnSvg model={parsed.model} />);

  return `<?xml version="1.0" encoding="UTF-8"?>\n${markup
    .replace(CSS_VARIABLE, resolveVariable)
    .replace(TEST_ID, '')}`;
};
