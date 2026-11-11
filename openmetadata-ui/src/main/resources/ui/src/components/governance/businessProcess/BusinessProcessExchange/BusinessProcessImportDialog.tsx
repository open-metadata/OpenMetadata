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
  Button,
  Dialog,
  FileUploadDropZone,
  Modal,
  ModalOverlay,
  TextArea,
  Typography,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { DragEvent, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { bytesToSize } from '../../../../utils/StringUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { BPMN_FILE_TYPES, MAX_IMPORT_BYTES } from './bpmnExchange.constants';
import {
  ImportedProcess,
  ImportInput,
  readImportFile,
  resultOf,
} from './bpmnImport.utils';
import { hasImportIssues, ImportReport } from './businessProcessCreate.utils';
import BusinessProcessImportPreview from './BusinessProcessImportPreview';
import BusinessProcessImportReport from './BusinessProcessImportReport';
import BusinessProcessImportTemplates from './BusinessProcessImportTemplates';

/** An import that did not reach the draft; its caller has said why, so the dialog stays open. */
export const NOT_IMPORTED = 'notImported';

interface BusinessProcessImportDialogProps {
  /** `new` adds a draft to the list; `replace` swaps the open diagram for the file's */
  mode: 'new' | 'replace';
  /** a file dropped on the canvas or picked on the empty state, read when the dialog opens */
  initialFile?: File;
  /**
   * Applies the import; the outcome lists links that did not make it, which the dialog shows before
   * `onDone`, or is {@link NOT_IMPORTED} when nothing was applied.
   */
  onImport: (
    imported: ImportedProcess
  ) => Promise<ImportReport | typeof NOT_IMPORTED | undefined>;
  /** Called once the import is applied and any link report has been read. */
  onDone: () => void;
  onClose: () => void;
}

const BusinessProcessImportDialog = ({
  mode,
  initialFile,
  onImport,
  onDone,
  onClose,
}: BusinessProcessImportDialogProps) => {
  const { t } = useTranslation();
  const [input, setInput] = useState<ImportInput>({ text: '' });
  const [fileLabel, setFileLabel] = useState<string>();
  const [isImporting, setIsImporting] = useState(false);
  const [report, setReport] = useState<ImportReport>();
  const result = useMemo(() => resultOf(input), [input]);

  const readFile = useCallback(async (file: File) => {
    setFileLabel(`${file.name} · ${bytesToSize(file.size)}`);
    setInput(await readImportFile(file));
  }, []);

  useEffect(() => {
    if (initialFile) {
      readFile(initialFile);
    }
  }, [initialFile, readFile]);

  const handleImport = async (imported: ImportedProcess) => {
    setIsImporting(true);
    try {
      const outcome = await onImport(imported);
      if (outcome === NOT_IMPORTED) {
        return;
      }
      if (outcome && hasImportIssues(outcome)) {
        setReport(outcome);
      } else {
        onDone();
      }
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsImporting(false);
    }
  };

  const handleDrop = (event: DragEvent) => {
    const file = event.dataTransfer.files.item(0);
    event.preventDefault();
    if (file) {
      readFile(file);
    }
  };

  // a save on the wire still lands, so leaving now would hide a draft the server holds
  const close = () => {
    if (!isImporting) {
      onClose();
    }
  };

  const error = result.ok ? undefined : result.error;
  const summary = result.ok ? result.process.summary : undefined;
  const pastedText = 'text' in input && !fileLabel ? input.text : '';

  return (
    <ModalOverlay
      isOpen
      isDismissable={!isImporting}
      isKeyboardDismissDisabled={isImporting}
      onOpenChange={(open) => !open && close()}>
      <Modal>
        <Dialog
          showCloseButton
          data-testid="business-process-import-dialog"
          dividers="scroll"
          title={
            mode === 'new'
              ? t('label.import-business-process')
              : t('label.replace-diagram')
          }
          onClose={close}>
          <Dialog.Content>
            {report ? (
              <BusinessProcessImportReport report={report} />
            ) : (
              <div
                className="tw:flex tw:flex-col tw:gap-4"
                role="presentation"
                onDragOver={(event) => event.preventDefault()}
                onDrop={handleDrop}>
                <Typography as="p" color="secondary" size="text-sm">
                  {mode === 'new'
                    ? t('message.business-process-import-new-description')
                    : t('message.business-process-import-replace-description')}
                </Typography>
                <FileUploadDropZone
                  accept={BPMN_FILE_TYPES.join(',')}
                  allowsMultiple={false}
                  clickToUploadLabel={t('label.upload')}
                  data-testid="business-process-import-dropzone"
                  hint={
                    fileLabel ?? t('message.business-process-import-file-types')
                  }
                  input-data-testid="business-process-import-input"
                  maxSize={MAX_IMPORT_BYTES}
                  orDragAndDropLabel={t('label.or-drag-and-drop')}
                  onDropFiles={(files) => {
                    const file = files.item(0);
                    if (file) {
                      readFile(file);
                    }
                  }}
                  onSizeLimitExceed={() => {
                    setFileLabel(undefined);
                    setInput({ error: { code: 'tooLarge' } });
                  }}
                />
                <TextArea
                  data-testid="business-process-import-text"
                  label={t('label.or-paste-xml-or-json')}
                  placeholder="<bpmn:definitions …>"
                  rows={5}
                  value={pastedText}
                  onChange={(text) => {
                    setFileLabel(undefined);
                    setInput({ text });
                  }}
                />
                <BusinessProcessImportPreview error={error} summary={summary} />
                <BusinessProcessImportTemplates
                  isDisabled={isImporting}
                  onPick={handleImport}
                />
              </div>
            )}
          </Dialog.Content>
          <Dialog.Footer>
            {report ? (
              <Button
                color="primary"
                data-testid="business-process-import-continue"
                onPress={onDone}>
                {t('label.continue')}
              </Button>
            ) : (
              <>
                <Button
                  color="secondary"
                  isDisabled={isImporting}
                  onPress={close}>
                  {t('label.cancel')}
                </Button>
                <Button
                  color="primary"
                  data-testid="business-process-import-submit"
                  isDisabled={!result.ok}
                  isLoading={isImporting}
                  onPress={() => result.ok && handleImport(result.process)}>
                  {t('label.import')}
                </Button>
              </>
            )}
          </Dialog.Footer>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
};

export default BusinessProcessImportDialog;
