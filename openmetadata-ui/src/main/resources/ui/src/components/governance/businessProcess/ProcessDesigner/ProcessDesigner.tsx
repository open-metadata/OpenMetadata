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
import { AxiosError } from 'axios';
import { lazy, ReactNode, useCallback, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { ROUTES } from '../../../../constants/constants';
import { Severity } from '../../../../generated/api/data/businessProcessDraft';
import { BusinessProcessLinkChange } from '../../../../generated/api/data/businessProcessLinkChange';
import { BusinessProcessLinks } from '../../../../generated/api/data/businessProcessLinks';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import { useXmlHistory } from '../../../../hooks/useXmlHistory';
import { publishBusinessProcess } from '../../../../rest/businessProcessAPI';
import { declareUtf8 } from '../../../../utils/BpmnDocumentUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { downloadFile } from '../../../../utils/Export/ExportUtils';
import { DerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
import {
  showErrorToast,
  showSuccessToast,
  showWarningToast,
} from '../../../../utils/ToastUtils';
import withSuspenseFallback, {
  TAB_CONTENT_FALLBACK,
} from '../../../AppRouter/withSuspenseFallback';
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
import {
  applyChange,
  coalesceKeyOf,
  isIdInUse,
  PropertyChange,
  setProcessMeta,
} from '../ProcessCanvas/bpmnProperties.utils';
import type { ProcessCanvasEdit } from '../ProcessCanvas/ProcessCanvas';
import { defaultElementName } from '../ProcessCanvas/ProcessCanvas.utils';
import ProcessPropertiesPanel from '../ProcessPropertiesPanel/ProcessPropertiesPanel';
import { MetaUpdate } from '../ProcessPropertiesPanel/ProcessPropertiesPanel.types';
import FileDropTarget from './FileDropTarget';
import {
  countFlows,
  countLinksByElement,
  findElement,
  metaMirror,
  processCounts,
} from './ProcessDesigner.utils';
import ProcessDesignerHeader from './ProcessDesignerHeader';
import { countIssues } from './ProcessIssues.utils';
import ProcessStatusBar from './ProcessStatusBar';
import { DraftState, useDraftAutosave } from './useDraftAutosave';

const ProcessCanvas = withSuspenseFallback(
  lazy(() => import('../ProcessCanvas/ProcessCanvas')),
  TAB_CONTENT_FALLBACK
);

const NUDGE_KEY = 'nudge';

interface ProcessDesignerProps {
  businessProcess: BusinessProcess;
  /** the document to open; absent when drawing from a blank diagram */
  xml?: string;
  /** the draft the document was loaded from; absent before the first save */
  initialDraft?: DraftState;
  /** without EditAll the designer shows the diagram and nothing that edits it */
  canEdit: boolean;
  canPublish: boolean;
  flags: Pick<
    DerivedPermissionFlags,
    'canEditAll' | 'canEditDomains' | 'canEditOwners'
  >;
  links?: BusinessProcessLinks;
  /**
   * the buttons after Publish in the header: whether there are unsaved edits, the diagram as it stands,
   * and a way to swap it for another document as one undoable step that resolves once the draft holds it
   * (false when that save failed)
   */
  renderActions?: (state: {
    isDirty: boolean;
    xml: string;
    replaceXml: (next: string) => Promise<boolean>;
  }) => ReactNode;
  /** a file dropped on the canvas; without it the canvas takes no drops */
  onDropFile?: (file: File) => void;
  onChangeLinks: (change: BusinessProcessLinkChange) => Promise<void>;
  onUpdateMeta: (update: MetaUpdate) => Promise<void>;
  /** called once a publish went through, so the owner can reload the business process */
  onPublished: (published: BusinessProcess) => void;
  /** called when the user chooses to load the draft someone else saved */
  onReload: () => void;
}

const refusalOf = (xml: string, args: { sourceId: string; targetId: string }) =>
  connectionRefusal(
    new DOMParser().parseFromString(xml, 'application/xml'),
    args
  );

const ProcessDesigner = ({
  businessProcess,
  xml: initialXml,
  initialDraft,
  canEdit,
  canPublish,
  flags,
  links,
  renderActions,
  onDropFile,
  onChangeLinks,
  onUpdateMeta,
  onPublished,
  onReload,
}: ProcessDesignerProps) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { id, name, fullyQualifiedName = name } = businessProcess;
  const { xml, canUndo, canRedo, push, undo, redo } = useXmlHistory(
    initialXml ?? blankDiagramXml()
  );
  const [opened] = useState(xml);
  const [selectedId, setSelectedId] = useState<string>();
  const [routing, setRouting] = useState<Routing>('orthogonal');
  const [isConflict, setIsConflict] = useState(false);
  const [isIssueListOpen, setIsIssueListOpen] = useState(false);
  const [isPublishing, setIsPublishing] = useState(false);
  const { adopt, draft, draftRef, isDirty, isSaving, saveNow } =
    useDraftAutosave({
      id,
      xml,
      initialXml: initialDraft ? opened : '',
      initial: initialDraft,
      enabled: canEdit,
      onConflict: () => setIsConflict(true),
    });

  const parsed = useMemo(() => parseBpmnXml(xml), [xml]);
  const model = parsed.ok ? parsed.model : undefined;
  const element = findElement(model, selectedId);
  const activeId = element ? selectedId : undefined;
  const flowCount = countFlows(model);
  const linkCounts = useMemo(() => countLinksByElement(links), [links]);
  const counts = useMemo(() => processCounts(model, links), [model, links]);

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

  const handleEdit = useCallback(
    (change: PropertyChange) =>
      apply((doc) => applyChange(doc, change), coalesceKeyOf(change)),
    [apply]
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

  const nameOf = useCallback(
    (elementId?: string) => {
      const found = elementId
        ? model?.shapes.get(elementId) ?? model?.edges.get(elementId)
        : undefined;

      return found?.name || elementId;
    },
    [model]
  );

  const handleUpdateMeta = useCallback(
    async (update: MetaUpdate) => {
      const mirror = metaMirror(update);
      if (canEdit && Object.keys(mirror).length > 0) {
        const isTaken =
          mirror.id !== undefined &&
          parsed.ok &&
          isIdInUse(parsed.doc, mirror.id);
        if (isTaken) {
          showErrorToast(t('message.bpmn-process-id-in-use'));

          return;
        }
        const { xml: next, result } = editXml(xml, (doc) =>
          setProcessMeta(doc, mirror)
        );
        if (result) {
          push(next);
          await saveNow(next);
        }
      }
      await onUpdateMeta(update);
    },
    [canEdit, onUpdateMeta, parsed, push, saveNow, t, xml]
  );

  const replaceXml = useCallback(
    async (next: string) => {
      const held = declareUtf8(next);
      push(held);

      return saveNow(held);
    },
    [push, saveNow]
  );

  const handleChangeLinks = useCallback(
    async (change: BusinessProcessLinkChange) => {
      await saveNow();
      await onChangeLinks(change);
    },
    [onChangeLinks, saveNow]
  );

  const handleSelectIssue = (elementId?: string) => {
    if (elementId && nameOf(elementId) !== undefined) {
      setSelectedId(elementId);
      setIsIssueListOpen(false);
    }
  };

  const handlePublish = async () => {
    setIsPublishing(true);
    try {
      if (!(await saveNow())) {
        return;
      }
      const saved = draftRef.current;
      const errors = countIssues(
        saved?.issues.filter(({ severity }) => severity === Severity.Error) ??
          []
      ).errors;
      if (!saved || errors > 0) {
        setIsIssueListOpen(true);
        showWarningToast(t('message.bpmn-publish-blocked', { value: errors }));

        return;
      }
      const published = await publishBusinessProcess(id, saved.draft.sha256);
      adopt({
        draft: published.draft ?? saved.draft,
        issues: saved.issues,
        publicationStatus:
          published.publicationStatus ?? saved.publicationStatus,
      } as DraftState);
      onPublished(published);
      showSuccessToast(
        t('message.bpmn-published', {
          version: `v${published.document?.revision ?? ''}`,
        })
      );
    } catch (error) {
      if (
        PRECONDITION_STATUSES.includes(
          (error as AxiosError).response?.status ?? 0
        )
      ) {
        setIsConflict(true);
      } else {
        showErrorToast(error as AxiosError);
      }
    } finally {
      setIsPublishing(false);
    }
  };

  const status = draft?.publicationStatus ?? businessProcess.publicationStatus;

  return (
    <>
      <Box
        className="tw:h-[calc(100vh-var(--navbar-height))] tw:min-h-96 tw:bg-primary"
        data-testid="process-designer"
        direction="col">
        <ProcessDesignerHeader
          actions={renderActions?.({ isDirty, xml, replaceXml })}
          canEdit={canEdit}
          fullyQualifiedName={fullyQualifiedName}
          isPublishing={isPublishing}
          isSaving={isSaving}
          publicationStatus={status}
          publishBlockedReason={
            canPublish ? undefined : t('message.bpmn-publish-not-allowed')
          }
          revision={businessProcess.document?.revision}
          title={getEntityName(businessProcess)}
          version={String(businessProcess.version)}
          onNavigateToList={() => navigate(ROUTES.BUSINESS_PROCESSES)}
          onPublish={handlePublish}
          onSaveDraft={() => void saveNow()}
        />
        <Box className="tw:min-h-0 tw:flex-1" wrap="nowrap">
          <FileDropTarget
            className="tw:min-w-0 tw:flex-1"
            onDropFile={onDropFile}>
            <ProcessCanvas
              edit={edit}
              linkCounts={linkCounts}
              selectedElementId={activeId}
              xml={xml}
              onSelectElement={setSelectedId}
            />
          </FileDropTarget>
          <div
            className="tw:w-80 tw:shrink-0 tw:overflow-y-auto tw:border-l tw:border-secondary tw:p-4"
            data-testid="process-designer-panel">
            <ProcessPropertiesPanel
              businessProcess={businessProcess}
              counts={counts}
              doc={parsed.ok ? parsed.doc : undefined}
              flags={flags}
              links={links}
              model={model}
              selected={element}
              xml={xml}
              onApplyXml={push}
              onChangeLinks={handleChangeLinks}
              onEdit={handleEdit}
              onUpdateMeta={handleUpdateMeta}
            />
          </div>
        </Box>
        <ProcessStatusBar
          elementCount={model?.shapes.size ?? 0}
          flowCount={flowCount}
          isIssueListOpen={isIssueListOpen}
          issues={draft?.issues}
          nameOf={nameOf}
          savedAt={draft?.draft.savedAt}
          onIssueListOpenChange={setIsIssueListOpen}
          onSelectIssue={handleSelectIssue}
        />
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
                  onPress={onReload}>
                  {t('label.reload')}
                </Button>
              </Dialog.Footer>
            </Dialog>
          </Modal>
        </ModalOverlay>
      )}
    </>
  );
};

export default ProcessDesigner;
