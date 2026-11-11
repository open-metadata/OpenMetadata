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
  Button,
  TextArea,
  Typography,
} from '@openmetadata/ui-core-components';
import { Copy01 } from '@openmetadata/ui-core-components/icons';
import { TFunction } from 'i18next';
import { useTranslation } from 'react-i18next';
import { copyText } from '../BusinessProcessExchange/bpmnExport.actions';
import { xmlParseError } from '../ProcessCanvas/bpmnEdit.utils';
import { parseBpmnXml } from '../ProcessCanvas/bpmnParse.utils';
import { parseFailureText } from '../ProcessCanvas/ProcessCanvas.utils';

/** The XML tab's text while it differs from the diagram, and what is wrong with it once checked. */
export interface XmlEdit {
  text: string;
  /** the diagram's document the edit started from */
  base: string;
  problem?: string;
}

/** The diagram changed after the edit started, so applying it would undo that change. */
export const isStale = (edit: XmlEdit, xml: string) => edit.base !== xml;

interface ProcessXmlPanelProps {
  xml: string;
  canEdit: boolean;
  /** absent while the tab shows the diagram's document */
  edit?: XmlEdit;
  onEditChange: (edit?: XmlEdit) => void;
  /** replaces the diagram with the edit, or sets its problem; the owner records it as one undo step */
  onApply: () => void;
}

/** What is wrong with `xml` as a BPMN document, or undefined when it can replace the diagram. */
export const xmlProblem = (xml: string, t: TFunction): string | undefined => {
  const problem = xmlParseError(xml);
  if (problem) {
    return problem;
  }
  const parsed = parseBpmnXml(xml);

  return parsed.ok ? undefined : parseFailureText(parsed, t);
};

const ProcessXmlPanel = ({
  xml,
  canEdit,
  edit,
  onEditChange,
  onApply,
}: ProcessXmlPanelProps) => {
  const { t } = useTranslation();
  const edited = edit?.text;
  const problem = edit?.problem;
  const text = edited ?? xml;

  return (
    <Box data-testid="process-xml-panel" direction="col" gap={3}>
      <Box align="center" justify="between">
        <Typography
          color={edited === undefined ? 'secondary' : 'warning'}
          data-testid="process-xml-status"
          size="text-xs">
          {edited === undefined
            ? t('message.bpmn-xml-live-status', {
                count: text.split('\n').length,
              })
            : t('label.edited')}
        </Typography>
        <Button
          color="tertiary"
          data-testid="process-xml-copy"
          iconLeading={Copy01}
          size="sm"
          onPress={() => copyText(text, t)}>
          {t('label.copy')}
        </Button>
      </Box>
      <TextArea
        aria-label={t('label.bpmn-xml')}
        data-testid="process-xml-editor"
        isReadOnly={!canEdit}
        rows={20}
        spellCheck="false"
        textAreaClassName="tw:font-mono tw:whitespace-pre"
        value={text}
        onChange={(value) =>
          onEditChange({ text: value, base: edit?.base ?? xml })
        }
      />
      {edit && isStale(edit, xml) && (
        <Typography
          color="warning"
          data-testid="process-xml-stale"
          role="status"
          size="text-xs">
          {t('message.bpmn-xml-edit-stale')}
        </Typography>
      )}
      {problem && (
        <Typography
          color="danger"
          data-testid="process-xml-error"
          role="alert"
          size="text-xs">
          {t('message.bpmn-xml-invalid', { error: problem })}
        </Typography>
      )}
      {edited !== undefined && (
        <Box gap={2} justify="end">
          <Button
            color="secondary"
            data-testid="process-xml-discard"
            size="sm"
            onPress={() => onEditChange(undefined)}>
            {t('label.discard')}
          </Button>
          <Button
            color="primary"
            data-testid="process-xml-apply"
            size="sm"
            onPress={onApply}>
            {t('label.apply')}
          </Button>
        </Box>
      )}
    </Box>
  );
};

export default ProcessXmlPanel;
