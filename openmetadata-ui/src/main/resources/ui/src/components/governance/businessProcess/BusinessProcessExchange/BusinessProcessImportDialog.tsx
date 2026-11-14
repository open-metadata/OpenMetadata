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
  Modal,
  ModalOverlay,
} from '@openmetadata/ui-core-components';
import { Upload01, XClose } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import {
  DragEvent,
  useCallback,
  useEffect,
  useId,
  useMemo,
  useState,
} from 'react';
import classNames from 'classnames';
import { Heading } from 'react-aria-components';
import { useTranslation } from 'react-i18next';
import { bytesToSize } from '../../../../utils/StringUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { BPMN_FILE_TYPES } from './bpmnExchange.constants';
import {
  ImportedProcess,
  ImportInput,
  readImportFile,
  resultOf,
} from './bpmnImport.utils';
import { hasImportIssues, ImportReport } from './businessProcessCreate.utils';
import BusinessProcessImportDropZone from './BusinessProcessImportDropZone';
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
  const pasteId = useId();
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
          data-testid="business-process-import-dialog"
          width={560}
          onClose={close}>
          <div className="tw:flex tw:items-start tw:gap-3.5 tw:px-6 tw:pt-5.5">
            <div
              className={classNames(
                'tw:flex tw:size-11 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-[10px]',
                'tw:border tw:border-secondary tw:text-secondary tw:shadow-xs'
              )}>
              <Upload01 aria-hidden="true" className="tw:size-5.5" />
            </div>
            <div className="tw:flex tw:flex-1 tw:flex-col tw:gap-1">
              <Heading
                className="tw:text-lg tw:font-semibold tw:text-primary"
                data-testid="dialog-title"
                slot="title">
                {mode === 'new'
                  ? t('label.import-business-process')
                  : t('label.replace-diagram')}
              </Heading>
              <p className="tw:m-0 tw:text-sm tw:text-tertiary">
                {mode === 'new'
                  ? t('message.business-process-import-new-intro')
                  : t('message.business-process-import-replace-intro')}
              </p>
            </div>
            <button
              aria-label={t('label.close')}
              className={classNames(
                'tw:flex tw:size-9 tw:cursor-pointer tw:items-center tw:justify-center tw:rounded-lg tw:text-utility-gray-400',
                'tw:outline-focus-ring tw:hover:bg-secondary tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2'
              )}
              type="button"
              onClick={close}>
              <XClose aria-hidden="true" className="tw:size-5" />
            </button>
          </div>
          <Dialog.Content className="tw:gap-3.5">
            {report ? (
              <BusinessProcessImportReport report={report} />
            ) : (
              <div
                className="tw:flex tw:flex-col tw:gap-3.5"
                role="presentation"
                onDragOver={(event) => event.preventDefault()}
                onDrop={handleDrop}>
                <BusinessProcessImportDropZone
                  accept={BPMN_FILE_TYPES.join(',')}
                  hint={
                    fileLabel ?? t('message.business-process-import-file-types')
                  }
                  onFile={readFile}
                />
                <label
                  className="tw:flex tw:flex-col tw:gap-1.5"
                  htmlFor={pasteId}>
                  <span
                    className="tw:text-sm tw:font-medium tw:text-secondary"
                    id={`${pasteId}-label`}>
                    {t('label.or-paste-xml-slash-json')}
                  </span>
                  <textarea
                    aria-labelledby={`${pasteId}-label`}
                    className={classNames(
                      'tw:w-full tw:resize-y tw:rounded-lg tw:border tw:border-primary tw:bg-secondary_subtle',
                      'tw:px-3 tw:py-2.5 tw:font-mono tw:text-xs tw:leading-[17px] tw:whitespace-pre tw:text-primary',
                      'tw:outline-4 tw:outline-transparent tw:focus:border-utility-brand-300 tw:focus:outline-utility-brand-100'
                    )}
                    data-testid="business-process-import-text"
                    id={pasteId}
                    placeholder="<bpmn:definitions …>"
                    rows={7}
                    spellCheck={false}
                    value={pastedText}
                    onChange={(event) => {
                      setFileLabel(undefined);
                      setInput({ text: event.target.value });
                    }}
                  />
                </label>
                <BusinessProcessImportPreview error={error} summary={summary} />
                <BusinessProcessImportTemplates
                  isDisabled={isImporting}
                  onPick={handleImport}
                />
              </div>
            )}
          </Dialog.Content>
          <div className="tw:flex tw:gap-3 tw:px-6 tw:pb-5.5">
            {report ? (
              <Button
                className="tw:flex-1"
                color="primary"
                data-testid="business-process-import-continue"
                size="lg"
                onPress={onDone}>
                {t('label.continue')}
              </Button>
            ) : (
              <>
                <Button
                  className="tw:flex-1"
                  color="secondary"
                  isDisabled={isImporting}
                  size="lg"
                  onPress={close}>
                  {t('label.cancel')}
                </Button>
                <Button
                  className="tw:flex-1"
                  color="primary"
                  data-testid="business-process-import-submit"
                  isDisabled={!result.ok}
                  isLoading={isImporting}
                  size="lg"
                  onPress={() => result.ok && handleImport(result.process)}>
                  {t('label.import')}
                </Button>
              </>
            )}
          </div>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
};

export default BusinessProcessImportDialog;
