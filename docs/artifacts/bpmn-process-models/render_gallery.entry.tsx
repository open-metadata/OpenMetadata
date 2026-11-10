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
import BpmnSvg from '../../../openmetadata-ui/src/main/resources/ui/src/components/governance/businessProcess/ProcessCanvas/BpmnSvg';
import { parseBpmnXml } from '../../../openmetadata-ui/src/main/resources/ui/src/components/governance/businessProcess/ProcessCanvas/bpmnParse.utils';

export interface GalleryRender {
  error?: string;
  generatedLayout: boolean;
  warnings: string[];
  svgs: string[];
}

/** Needs a global DOMParser; render_gallery.mjs installs jsdom's. */
export const renderBpmn = (xml: string): GalleryRender => {
  const result = parseBpmnXml(xml);
  if (!result.ok) {
    return { error: result.error, generatedLayout: false, warnings: [], svgs: [] };
  }
  const { model } = result;

  return {
    generatedLayout: model.generatedLayout,
    warnings: model.warnings.map((w) => w.message),
    svgs: model.diagrams.map((_, diagramIndex) =>
      renderToStaticMarkup(<BpmnSvg diagramIndex={diagramIndex} model={model} />)
    ),
  };
};
