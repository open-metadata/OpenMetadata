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
  Breadcrumbs,
  Button,
  Dialog,
  Modal,
  ModalOverlay,
  Typography,
} from '@openmetadata/ui-core-components';
import { useMutation } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { lazy, ReactNode, useCallback, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { ROUTES } from '../../../../constants/constants';
import { BusinessProcessLinkChange } from '../../../../generated/api/data/businessProcessLinkChange';
import { BusinessProcessLinks } from '../../../../generated/api/data/businessProcessLinks';
import { useXmlHistory } from '../../../../hooks/useXmlHistory';
import { putBusinessProcessDocument } from '../../../../rest/businessProcessAPI';
import { downloadFile } from '../../../../utils/Export/ExportUtils';
import { showErrorToast, showWarningToast } from '../../../../utils/ToastUtils';
import withSuspenseFallback, {
  TAB_CONTENT_FALLBACK,
} from '../../../AppRouter/withSuspenseFallback';
import { NavigationBlocker } from '../../../common/NavigationBlocker/NavigationBlocker';
import {
  BPMN_MEDIA_TYPE,
  PRECONDITION_STATUSES,
} from '../BusinessProcessDiagram/BusinessProcessDiagram.constants';
import {
  CONNECTION_REFUSAL_MESSAGES,
  Routing,
} from '../ProcessCanvas/bpmnEdit.constants';
import {
  addElement,
  appendElement,
  blankDiagramXml,
  connect,
  connectionRefusal,
  deleteElement,
  editXml,
  moveShape,
  nudgeShape,
  rename,
  rerouteAll,
} from '../ProcessCanvas/bpmnEdit.utils';
import { parseBpmnXml } from '../ProcessCanvas/bpmnParse.utils';
import type { ProcessCanvasEdit } from '../ProcessCanvas/ProcessCanvas';
import { defaultElementName } from '../ProcessCanvas/ProcessCanvas.utils';
import ProcessElementPanel from '../ProcessElementPanel/ProcessElementPanel';
import FileDropTarget from './FileDropTarget';

const ProcessCanvas = withSuspenseFallback(
  lazy(() => import('../ProcessCanvas/ProcessCanvas')),
  TAB_CONTENT_FALLBACK
);

const NUDGE_KEY = 'nudge';

interface ProcessDesignerProps {
  id: string;
  name: string;
  title: string;
  /** the document to open; absent when drawing from a blank diagram */
  xml?: string;
  sha256?: string;
  /** without EditAll the designer shows the diagram and nothing that edits it */
  canEdit: boolean;
  fullyQualifiedName: string;
  links?: BusinessProcessLinks;
  /**
   * the buttons after Save in the header: whether there are unsaved edits, the diagram as it stands,
   * and a way to swap it for another document as one undoable step
   */
  renderActions?: (state: {
    isDirty: boolean;
    xml: string;
    replaceXml: (next: string) => void;
  }) => ReactNode;
  /** a file dropped on the canvas; without it the canvas takes no drops */
  onDropFile?: (file: File) => void;
  onChangeLinks: (change: BusinessProcessLinkChange) => Promise<void>;
  /** called once the edits are saved, so the owner can reload the business process and its document */
  onSaved: () => void;
}

const refusalOf = (xml: string, args: { sourceId: string; targetId: string }) =>
  connectionRefusal(
    new DOMParser().parseFromString(xml, 'application/xml'),
    args
  );

const ProcessDesigner = ({
  id,
  name,
  title,
  xml: initialXml,
  sha256,
  canEdit,
  fullyQualifiedName,
  links,
  renderActions,
  onDropFile,
  onChangeLinks,
  onSaved,
}: ProcessDesignerProps) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [start] = useState(() => initialXml ?? blankDiagramXml());
  const { xml, canUndo, canRedo, push, undo, redo } = useXmlHistory(start);
  const [selectedId, setSelectedId] = useState<string>();
  const [routing, setRouting] = useState<Routing>('orthogonal');
  const [isConflict, setIsConflict] = useState(false);
  const isDirty = xml !== start;

  const save = useMutation({
    mutationFn: () => putBusinessProcessDocument(id, xml, sha256),
    onSuccess: onSaved,
    onError: (error: AxiosError) =>
      PRECONDITION_STATUSES.includes(error.response?.status ?? 0)
        ? setIsConflict(true)
        : showErrorToast(error),
  });

  const parsed = useMemo(() => parseBpmnXml(xml), [xml]);
  const model = parsed.ok ? parsed.model : undefined;
  const element = selectedId
    ? model?.shapes.get(selectedId) ?? model?.edges.get(selectedId)
    : undefined;
  const activeId = element ? selectedId : undefined;
  const flowCount = model
    ? [...model.edges.values()].filter(
        ({ kind }) => kind === 'sequenceFlow' || kind === 'messageFlow'
      ).length
    : 0;
  const linkedElementIds = useMemo(
    () => [
      ...new Set(
        (links?.links ?? [])
          .filter(({ dangling }) => !dangling)
          .map(({ elementId }) => elementId)
      ),
    ],
    [links]
  );

  const apply = useCallback(
    <T,>(change: (doc: XMLDocument) => T, coalesceKey?: string) => {
      const { xml: next, result } = editXml(xml, change);
      if (result) {
        push(next, coalesceKey);
      }

      return result;
    },
    [xml, push]
  );

  const selectOrWarn = useCallback(
    (elementId?: string) =>
      elementId
        ? setSelectedId(elementId)
        : showWarningToast(t('message.business-process-edit-not-possible')),
    [t]
  );

  const edit: ProcessCanvasEdit | undefined = useMemo(
    () =>
      canEdit
        ? {
            canRedo,
            canUndo,
            routing,
            onAdd: (kind, at, containerId) =>
              selectOrWarn(
                apply((doc) =>
                  addElement(doc, {
                    kind,
                    at,
                    containerId,
                    name: defaultElementName(kind, t),
                  })
                )
              ),
            onAppend: (sourceId, kind) =>
              selectOrWarn(
                apply((doc) =>
                  appendElement(
                    doc,
                    { sourceId, kind, name: defaultElementName(kind, t) },
                    routing
                  )
                )
              ),
            onConnect: (sourceId, targetId) => {
              const refusal = refusalOf(xml, { sourceId, targetId });
              if (refusal) {
                showWarningToast(t(CONNECTION_REFUSAL_MESSAGES[refusal]));
              } else {
                selectOrWarn(
                  apply((doc) => connect(doc, { sourceId, targetId }, routing))
                );
              }
            },
            onDelete: (elementId) => {
              apply((doc) => deleteElement(doc, { id: elementId }));
              setSelectedId(undefined);
            },
            onMove: (moves) =>
              apply((doc) =>
                moves.map((move) => moveShape(doc, move, routing)).find(Boolean)
              ),
            onNudge: (elementId, dx, dy) =>
              apply(
                (doc) => nudgeShape(doc, { id: elementId, dx, dy }, routing),
                `${NUDGE_KEY}:${elementId}`
              ),
            onRedo: redo,
            onRename: (elementId, newName) =>
              apply((doc) => rename(doc, { id: elementId, name: newName })),
            onRoutingChange: (next) => {
              setRouting(next);
              apply((doc) => rerouteAll(doc, next));
            },
            onUndo: undo,
          }
        : undefined,
    [
      apply,
      canEdit,
      canRedo,
      canUndo,
      redo,
      routing,
      selectOrWarn,
      t,
      undo,
      xml,
    ]
  );

  const handleSave = () =>
    save.mutateAsync().then(
      () => undefined,
      () => undefined
    );

  return (
    <NavigationBlocker enabled={isDirty} onConfirm={handleSave}>
      <Box
        className="tw:h-[calc(100vh-var(--navbar-height))] tw:min-h-96 tw:bg-primary"
        data-testid="process-designer"
        direction="col">
        <Box
          align="center"
          className="tw:border-b tw:border-secondary tw:px-4 tw:py-3"
          gap={4}
          justify="between"
          wrap="nowrap">
          <Box className="tw:min-w-0" direction="col" gap={1}>
            <Breadcrumbs
              items={[
                { id: 'list', label: t('label.business-process-plural') },
                { id: 'current', label: title },
              ]}
              size="sm"
              onAction={() => navigate(ROUTES.BUSINESS_PROCESSES)}
            />
            <Typography
              ellipsis
              as="h1"
              data-testid="process-designer-title"
              size="text-lg"
              weight="semibold">
              {title}
            </Typography>
          </Box>
          <Box data-testid="process-designer-actions" gap={2}>
            {canEdit && (
              <Button
                color="primary"
                data-testid="business-process-save"
                isDisabled={!isDirty}
                isLoading={save.isPending}
                size="sm"
                onPress={handleSave}>
                {t('label.save')}
              </Button>
            )}
            {renderActions?.({ isDirty, xml, replaceXml: push })}
          </Box>
        </Box>
        <Box className="tw:min-h-0 tw:flex-1" wrap="nowrap">
          <FileDropTarget
            className="tw:min-w-0 tw:flex-1"
            onDropFile={onDropFile}>
            <ProcessCanvas
              edit={edit}
              linkedElementIds={linkedElementIds}
              selectedElementId={activeId}
              xml={xml}
              onSelectElement={setSelectedId}
            />
          </FileDropTarget>
          <div
            className="tw:w-80 tw:shrink-0 tw:overflow-y-auto tw:border-l tw:border-secondary tw:p-4"
            data-testid="process-designer-panel">
            <ProcessElementPanel
              businessProcessFqn={fullyQualifiedName}
              canEdit={canEdit && !isDirty}
              element={element}
              links={links}
              onChangeLinks={onChangeLinks}
            />
          </div>
        </Box>
        <Box
          align="center"
          className="tw:border-t tw:border-secondary tw:px-4 tw:py-2"
          data-testid="process-designer-status"
          justify="between">
          <Typography color="secondary" size="text-xs">
            {t('message.bpmn-elements-and-flows', {
              elements: model?.shapes.size ?? 0,
              flows: flowCount,
            })}
          </Typography>
          <Typography color="secondary" size="text-xs">
            {t('label.bpmn-version')}
          </Typography>
        </Box>
      </Box>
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
                  onPress={onSaved}>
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

export default ProcessDesigner;
