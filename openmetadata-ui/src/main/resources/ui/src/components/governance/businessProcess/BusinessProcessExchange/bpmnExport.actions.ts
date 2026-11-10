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

import { TFunction } from 'i18next';
import { downloadFile } from '../../../../utils/Export/ExportUtils';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import {
  BPMN_XML_MEDIA_TYPE,
  JSON_MEDIA_TYPE,
  SVG_MEDIA_TYPE,
} from './bpmnExchange.constants';
import {
  exportFileName,
  ExportSource,
  toBpmnFile,
  toJsonFile,
} from './bpmnExport.utils';
import { toSvgFile } from './bpmnExportSvg';

export type ExportKind = 'bpmn' | 'json' | 'svg' | 'copy';

const download = (
  source: ExportSource,
  extension: 'bpmn' | 'json' | 'svg',
  content: string,
  mediaType: string,
  t: TFunction
) => {
  downloadFile(
    content,
    exportFileName(source.businessProcess, extension),
    mediaType
  );
  showSuccessToast(t('message.export-successful'));
};

/** Copies `text` and says so; a page without clipboard access (an http origin) gets a message, not an exception. */
export const copyText = async (text: string, t: TFunction) => {
  try {
    await navigator.clipboard.writeText(text);
    showSuccessToast(t('message.business-process-xml-copied'));
  } catch {
    showErrorToast(t('message.business-process-clipboard-unavailable'));
  }
};

/** Writes the chosen export of `source` to a download, or to the clipboard for Copy XML. */
export const runExport = async (
  kind: ExportKind,
  source: ExportSource,
  t: TFunction
): Promise<void> => {
  switch (kind) {
    case 'bpmn':
      return download(
        source,
        'bpmn',
        toBpmnFile(source),
        BPMN_XML_MEDIA_TYPE,
        t
      );
    case 'json':
      return download(source, 'json', toJsonFile(source), JSON_MEDIA_TYPE, t);
    case 'svg': {
      const svg = toSvgFile(source.xml);

      return svg
        ? download(source, 'svg', svg, SVG_MEDIA_TYPE, t)
        : showErrorToast(t('message.business-process-nothing-to-export'));
    }
    case 'copy':
      return copyText(toBpmnFile(source), t);
  }
};
