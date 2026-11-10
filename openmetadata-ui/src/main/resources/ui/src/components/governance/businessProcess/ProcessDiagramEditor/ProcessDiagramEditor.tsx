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
  Dialog,
  Modal,
  ModalOverlay,
  Typography,
} from '@openmetadata/ui-core-components';
import { useMutation } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { lazy, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useXmlHistory } from '../../../../hooks/useXmlHistory';
import { putBusinessProcessDocument } from '../../../../rest/businessProcessAPI';
import { downloadFile } from '../../../../utils/Export/ExportUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import withSuspenseFallback, {
  TAB_CONTENT_FALLBACK,
} from '../../../AppRouter/withSuspenseFallback';
import { NavigationBlocker } from '../../../common/NavigationBlocker/NavigationBlocker';
import { UnsavedChangesModal } from '../../../Modals/UnsavedChangesModal/UnsavedChangesModal.component';
import {
  BPMN_MEDIA_TYPE,
  PRECONDITION_STATUSES,
} from '../BusinessProcessDiagram/BusinessProcessDiagram.constants';
import {
  addElement,
  blankDiagramXml,
  connect,
  deleteElement,
  editXml,
  moveShape,
  rename,
} from '../ProcessCanvas/bpmnEdit.utils';
import type { ProcessCanvasEdit } from '../ProcessCanvas/ProcessCanvas';

const ProcessCanvas = withSuspenseFallback(
  lazy(() => import('../ProcessCanvas/ProcessCanvas')),
  TAB_CONTENT_FALLBACK
);

const TYPING_TARGETS = 'input, textarea, [contenteditable], [role="dialog"]';

interface ProcessDiagramEditorProps {
  id: string;
  name: string;
  /** the document being edited, absent when drawing from a blank diagram */
  xml?: string;
  sha256?: string;
  /** `refresh` asks the owner to reload the business process and its document */
  onClose: (refresh: boolean) => void;
}

const ProcessDiagramEditor = ({
  id,
  name,
  xml: initialXml,
  sha256,
  onClose,
}: ProcessDiagramEditorProps) => {
  const { t } = useTranslation();
  const [start] = useState(() => initialXml ?? blankDiagramXml());
  const { xml, canUndo, canRedo, push, undo, redo } = useXmlHistory(start);
  const [selectedId, setSelectedId] = useState<string>();
  const [isConflict, setIsConflict] = useState(false);
  const [isLeaving, setIsLeaving] = useState(false);
  const isDirty = xml !== start;

  const save = useMutation({
    mutationFn: () => putBusinessProcessDocument(id, xml, sha256),
    onSuccess: () => onClose(true),
    onError: (error: AxiosError) =>
      PRECONDITION_STATUSES.includes(error.response?.status ?? 0)
        ? setIsConflict(true)
        : showErrorToast(error),
  });

  const apply = useCallback(
    (edit: (doc: XMLDocument) => string | undefined) => {
      const { xml: next, result } = editXml(xml, edit);
      if (result) {
        push(next);
      }

      return result;
    },
    [xml, push]
  );

  const selectOrWarn = useCallback(
    (elementId?: string) =>
      elementId
        ? setSelectedId(elementId)
        : showErrorToast(t('message.business-process-edit-not-possible')),
    [t]
  );

  const edit: ProcessCanvasEdit = useMemo(
    () => ({
      canRedo,
      canUndo,
      onAdd: (kind, at, containerId) =>
        selectOrWarn(
          apply((doc) => addElement(doc, { kind, at, containerId }))
        ),
      onConnect: (sourceId, targetId) =>
        selectOrWarn(apply((doc) => connect(doc, { sourceId, targetId }))),
      onMove: (moves) =>
        apply((doc) => moves.map((move) => moveShape(doc, move)).find(Boolean)),
      onRedo: redo,
      onRename: (elementId, newName) =>
        apply((doc) => rename(doc, { id: elementId, name: newName })),
      onUndo: undo,
    }),
    [apply, canRedo, canUndo, redo, selectOrWarn, undo]
  );

  useEffect(() => {
    const handleKeyDown = (event: KeyboardEvent) => {
      if ((event.target as HTMLElement).closest(TYPING_TARGETS)) {
        return;
      }
      if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'z') {
        event.preventDefault();
        (event.shiftKey ? redo : undo)();
      } else if (
        selectedId &&
        (event.key === 'Delete' || event.key === 'Backspace')
      ) {
        event.preventDefault();
        apply((doc) => deleteElement(doc, { id: selectedId }));
        setSelectedId(undefined);
      }
    };
    document.addEventListener('keydown', handleKeyDown);

    return () => document.removeEventListener('keydown', handleKeyDown);
  }, [apply, redo, selectedId, undo]);

  const handleSave = () =>
    save.mutateAsync().then(
      () => undefined,
      () => undefined
    );

  return (
    <NavigationBlocker enabled={isDirty} onConfirm={handleSave}>
      <Box data-testid="process-diagram-editor" direction="col" gap={3}>
        <Box gap={2} justify="end">
          <Button
            color="secondary"
            data-testid="business-process-cancel-edit"
            size="sm"
            onPress={() => (isDirty ? setIsLeaving(true) : onClose(false))}>
            {t('label.cancel')}
          </Button>
          <Button
            color="primary"
            data-testid="business-process-save"
            isDisabled={!isDirty}
            isLoading={save.isPending}
            size="sm"
            onPress={handleSave}>
            {t('label.save')}
          </Button>
        </Box>
        <div className="tw:h-[70vh]">
          <ProcessCanvas
            edit={edit}
            selectedElementId={selectedId}
            xml={xml}
            onSelectElement={setSelectedId}
          />
        </div>
      </Box>
      <UnsavedChangesModal
        loading={save.isPending}
        open={isLeaving}
        onCancel={() => setIsLeaving(false)}
        onDiscard={() => onClose(false)}
        onSave={handleSave}
      />
      {isConflict && (
        <ModalOverlay
          isOpen
          onOpenChange={(open) => !open && setIsConflict(false)}>
          <Modal>
            <Dialog
              showCloseButton
              data-testid="business-process-conflict-dialog"
              onClose={() => setIsConflict(false)}>
              <Dialog.Content>
                <Typography as="p" size="text-sm">
                  {t('message.business-process-saved-by-someone-else')}
                </Typography>
              </Dialog.Content>
              <Dialog.Footer>
                <Button
                  color="secondary"
                  data-testid="business-process-download-mine"
                  onPress={() =>
                    downloadFile(xml, `${name}.bpmn`, BPMN_MEDIA_TYPE)
                  }>
                  {t('label.download-my-version')}
                </Button>
                <Button
                  color="primary"
                  data-testid="business-process-reload"
                  onPress={() => onClose(true)}>
                  {t('label.reload')}
                </Button>
              </Dialog.Footer>
            </Dialog>
          </Modal>
        </ModalOverlay>
      )}
    </NavigationBlocker>
  );
};

export default ProcessDiagramEditor;
