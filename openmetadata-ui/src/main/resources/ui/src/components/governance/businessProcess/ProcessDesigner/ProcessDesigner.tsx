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
import { Box } from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { isEmpty } from 'lodash';
import {
  lazy,
  ReactNode,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { EntityType } from '../../../../enums/entity.enum';
import { Severity } from '../../../../generated/api/data/businessProcessDraft';
import { BusinessProcessLinkChange } from '../../../../generated/api/data/businessProcessLinkChange';
import {
  BusinessProcessLinks,
  ElementLink,
} from '../../../../generated/api/data/businessProcessLinks';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import { HistoryEntry, useXmlHistory } from '../../../../hooks/useXmlHistory';
import {
  getBusinessProcessDraft,
  publishBusinessProcess,
} from '../../../../rest/businessProcessAPI';
import {
  declareUtf8,
  revisionLabel,
} from '../../../../utils/BpmnDocumentUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { downloadFile } from '../../../../utils/Export/ExportUtils';
import { DerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
import { getEntityDetailsPath } from '../../../../utils/RouterUtils';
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
import ProcessPropertiesPanel, {
  PanelTab,
} from '../ProcessPropertiesPanel/ProcessPropertiesPanel';
import { MetaUpdate } from '../ProcessPropertiesPanel/ProcessPropertiesPanel.types';
import { marksByElement } from '../ProcessView/linkedAssets.utils';
import { useLinkedAssets } from '../ProcessView/useLinkedAssets';
import {
  isStale,
  XmlEdit,
  xmlProblem,
} from '../ProcessXmlPanel/ProcessXmlPanel';
import FileDropTarget from './FileDropTarget';
import ProcessConflictDialog, { Conflict } from './ProcessConflictDialog';
import {
  changeOfStep,
  countElements,
  countFlows,
  countLinksByElement,
  findElement,
  invertStep,
  linkChangeTo,
  LinkStep,
  metaMirror,
  processCounts,
  storedStep,
} from './ProcessDesigner.utils';
import ProcessDesignerHeader from './ProcessDesignerHeader';
import { countIssues } from './ProcessIssues.utils';
import ProcessStatusBar from './ProcessStatusBar';
import {
  DraftState,
  UnappliedEdit,
  useDraftAutosave,
} from './useDraftAutosave';
import { useDraftLinks } from './useDraftLinks';

const ProcessCanvas = withSuspenseFallback(
  lazy(() => import('../ProcessCanvas/ProcessCanvas')),
  TAB_CONTENT_FALLBACK
);

const NUDGE_KEY = 'nudge';

/** a step of the undo history: the document, and what the step did to the draft's links */
type DesignerStep = HistoryEntry<LinkStep>;

export interface ReplaceOutcome {
  /** the draft holds the new document */
  isSaved: boolean;
  /**
   * someone else saved the draft first: the designer shows the new document unsaved and asks the
   * user to reload or download it
   */
  isConflicted: boolean;
  /** links of the new document the server refused */
  refused: ElementLink[];
}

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
   * and a way to swap the diagram and its links for another document and its links as one undoable step
   */
  renderActions?: (state: {
    isDirty: boolean;
    xml: string;
    replaceXml: (next: string, links: ElementLink[]) => Promise<ReplaceOutcome>;
  }) => ReactNode;
  /** saves only on request, as while an import over a process with nothing saved is still open */
  isAutosaveHeld?: boolean;
  /** a file dropped on the canvas; without it the canvas takes no drops */
  onDropFile?: (file: File) => void;
  /** takes the draft's links each link change returned, which the designer then shows */
  onLinksStored: (links: BusinessProcessLinks) => void;
  onReloadLinks: () => Promise<BusinessProcessLinks | undefined>;
  /** edits the entity; resolves false when the server refused the edit */
  onUpdateMeta: (update: MetaUpdate) => Promise<boolean>;
  /** called once a publish went through, so the owner can reload the business process */
  onPublished: (published: BusinessProcess) => void;
  /** called when the user chooses to load the draft someone else saved */
  onReload: () => void;
}

const parseXml = (xml: string) =>
  new DOMParser().parseFromString(xml, 'application/xml');

/** A publish is refused with 412 for either; the draft it named still being the draft means the links moved on. */
const publishConflictOf = async (
  id: string,
  sha256: string
): Promise<Conflict> => {
  try {
    return (await getBusinessProcessDraft(id)).draft.sha256 === sha256
      ? 'links'
      : 'draft';
  } catch {
    return 'draft';
  }
};

const ProcessDesigner = ({
  businessProcess,
  xml: initialXml,
  initialDraft,
  canEdit,
  canPublish,
  flags,
  links,
  renderActions,
  isAutosaveHeld,
  onDropFile,
  onLinksStored,
  onReloadLinks,
  onUpdateMeta,
  onPublished,
  onReload,
}: ProcessDesignerProps) => {
  const { t } = useTranslation();
  const { id, name, fullyQualifiedName = name } = businessProcess;
  const {
    xml,
    canUndo,
    canRedo,
    now,
    push,
    pushChange,
    replaceChange,
    rewriteAll,
    undo,
    redo,
  } = useXmlHistory<LinkStep>(initialXml ?? blankDiagramXml());
  const [opened] = useState(xml);
  const [selectedId, setSelectedId] = useState<string>();
  const [routing, setRouting] = useState<Routing>('orthogonal');
  const [conflict, setConflict] = useState<Conflict>();
  const [isIssueListOpen, setIsIssueListOpen] = useState(false);
  const [isPublishing, setIsPublishing] = useState(false);
  const [panelTab, setPanelTab] = useState<PanelTab>('properties');
  const [xmlEdit, setXmlEdit] = useState<XmlEdit>();
  const [isDataShown, setIsDataShown] = useState(false);
  // set with the state, so a save that runs before the next render reads the edit as it is
  const xmlEditRef = useRef(xmlEdit);
  const changeXmlEdit = useCallback((edit?: XmlEdit) => {
    xmlEditRef.current = edit;
    setXmlEdit(edit);
  }, []);
  /** the one document every save stores: the step of the history the user is on as the save runs */
  const diagram = useCallback(() => now().entry.xml, [now]);
  const unappliedXml = useCallback((): UnappliedEdit | undefined => {
    const pending = xmlEditRef.current;
    if (!pending) {
      return undefined;
    }
    if (isStale(pending, diagram())) {
      return { lost: 'message.business-process-xml-edit-stale-not-saved' };
    }

    return xmlProblem(pending.text, t)
      ? { lost: 'message.business-process-xml-edit-not-saved' }
      : { xml: declareUtf8(pending.text) };
  }, [diagram, t]);
  const {
    abandon,
    adopt,
    draft,
    draftRef,
    isConflicted,
    isDirty,
    isSaving,
    meetConflict,
    saveNow,
    saveThen,
  } = useDraftAutosave({
    id,
    xml,
    current: diagram,
    initialXml: initialDraft ? opened : '',
    initial: initialDraft,
    enabled: canEdit,
    isHeld: isAutosaveHeld,
    onConflict: () => setConflict('draft'),
    unapplied: unappliedXml,
  });

  const parsed = useMemo(() => parseBpmnXml(xml), [xml]);
  const model = parsed.ok ? parsed.model : undefined;
  const element = findElement(model, selectedId);
  const activeId = element ? selectedId : undefined;
  const flowCount = countFlows(model);
  const linkCounts = useMemo(() => countLinksByElement(links), [links]);
  const assets = useLinkedAssets(isDataShown ? links : undefined);
  const marks = useMemo(
    () => (isDataShown ? marksByElement(assets ?? []) : undefined),
    [isDataShown, assets]
  );
  const { shown: linksRef, sendLinks } = useDraftLinks({
    id,
    links,
    onLinksStored,
    onReloadLinks,
  });
  const counts = useMemo(() => processCounts(model, links), [model, links]);
  // a change of the history that waits for the server: an undo or redo that changes links, an
  // import, a link change or a rename; every other change of the history waits for it in turn
  const historyJob = useRef<Promise<void>>();
  const isClosed = useRef(false);
  useEffect(() => {
    isClosed.current = false;

    return () => {
      isClosed.current = true;
    };
  }, []);

  /**
   * Runs `work` once no history job is on the wire, so that it acts on the step the last one left;
   * once the designer has closed, never.
   */
  const whenIdle = useCallback(async <T,>(work: () => T) => {
    while (historyJob.current) {
      await historyJob.current;
      if (isClosed.current) {
        return undefined;
      }
    }

    return work();
  }, []);

  /** Holds every other change of the history until `job` has landed. */
  const holdHistory = useCallback(<T,>(job: Promise<T>) => {
    const release = () => {
      historyJob.current = undefined;
    };
    historyJob.current = job.then(release, release);

    return job;
  }, []);

  /** One undo step that edits the step on screen as the edit runs; `then` gets what the edit returned. */
  const apply = useCallback(
    <T,>(
      change: (doc: XMLDocument) => T,
      {
        coalesceKey,
        then,
      }: { coalesceKey?: string; then?: (result: T) => void } = {}
    ) =>
      void whenIdle(() => {
        const { xml: next, result } = editXml(diagram(), change);
        if (result) {
          push(next, coalesceKey);
        }
        then?.(result);
      }),
    [diagram, push, whenIdle]
  );

  const handleEdit = useCallback(
    (change: PropertyChange) =>
      apply((doc) => applyChange(doc, change), {
        coalesceKey: coalesceKeyOf(change),
      }),
    [apply]
  );

  /**
   * Moves a step back or forward. An undo or redo that changes links first saves the document of the
   * step it moves to, so the elements its links name exist, then sends only the links that step
   * changed, and moves once the server holds them; a failed change leaves the history where it was.
   * Links another editor changed are never named, so they stay.
   */
  const travel = useCallback(
    (direction: 'back' | 'forward') =>
      void whenIdle(() => {
        const { entry, previous, next } = now();
        const isBack = direction === 'back';
        const move = isBack ? undo : redo;
        const to: DesignerStep | undefined = isBack ? previous : next;
        const links = isBack
          ? entry.change && invertStep(entry.change)
          : next?.change;
        const change = to && links && changeOfStep(links, to.xml);
        if (!change) {
          move();

          return;
        }
        void holdHistory(
          saveThen(to.xml, async () => {
            const sync = await sendLinks(change);
            if (sync.isComplete) {
              move();
            }

            return sync;
          })
        );
      }),
    [holdHistory, now, redo, saveThen, sendLinks, undo, whenIdle]
  );
  const handleUndo = useCallback(() => travel('back'), [travel]);
  const handleRedo = useCallback(() => travel('forward'), [travel]);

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
              apply(
                (doc) =>
                  addElement(doc, {
                    kind,
                    at,
                    containerId,
                    name: defaultElementName(kind, t),
                  }),
                { then: selectOrWarn }
              ),
            onAppend: (sourceId, kind) =>
              apply(
                (doc) =>
                  appendElement(
                    doc,
                    { sourceId, kind, name: defaultElementName(kind, t) },
                    routing
                  ),
                { then: selectOrWarn }
              ),
            onConnect: (sourceId, targetId) =>
              void whenIdle(() => {
                const refusal = connectionRefusal(parseXml(diagram()), {
                  sourceId,
                  targetId,
                });
                if (refusal) {
                  showWarningToast(t(CONNECTION_REFUSAL_MESSAGES[refusal]));
                } else {
                  apply(
                    (doc) => connect(doc, { sourceId, targetId }, routing),
                    { then: selectOrWarn }
                  );
                }
              }),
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
                { coalesceKey: `${NUDGE_KEY}:${elementId}` }
              ),
            onRedo: handleRedo,
            onRename: (elementId, newName) =>
              apply((doc) => rename(doc, { id: elementId, name: newName })),
            onRoutingChange: (next) => {
              setRouting(next);
              apply((doc) => rerouteAll(doc, next));
            },
            onUndo: handleUndo,
          }
        : undefined,
    [
      apply,
      canEdit,
      canRedo,
      canUndo,
      diagram,
      handleRedo,
      handleUndo,
      routing,
      selectOrWarn,
      t,
      whenIdle,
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

  /** An edit of the XML tab follows a rename, so it neither goes stale nor reverts the rename once applied. */
  const rewriteXmlEdit = useCallback(
    (rewrite: (xml: string) => string) => {
      const pending = xmlEditRef.current;
      if (pending && !xmlProblem(pending.text, t)) {
        changeXmlEdit({
          text: rewrite(pending.text),
          base: declareUtf8(rewrite(pending.base)),
        });
      }
    },
    [changeXmlEdit, t]
  );

  /**
   * A rename the draft mirrors saves the renamed draft first, so a newer draft refuses it before the
   * entity takes it, and saves the draft back when the entity refuses it. Every step of the history
   * then takes the entity's values, so undo and redo never put the old ones back.
   */
  const handleUpdateMeta = useCallback(
    async (update: MetaUpdate) => {
      const mirror = metaMirror(update);
      if (!canEdit || isEmpty(mirror)) {
        await onUpdateMeta(update);

        return;
      }
      const mirrored = (current: string) => {
        const { xml: next, result } = editXml(current, (doc) =>
          setProcessMeta(doc, mirror)
        );

        return result ? next : current;
      };
      await whenIdle(() => {
        const current = diagram();
        if (mirror.id && isIdInUse(parseXml(current), mirror.id)) {
          showErrorToast(t('message.bpmn-process-id-in-use'));

          return undefined;
        }

        return holdHistory(
          saveThen(mirrored(current), async () => {
            if (await onUpdateMeta(update)) {
              rewriteAll(mirrored);
              rewriteXmlEdit(mirrored);
            } else {
              void saveNow();
            }

            return true;
          })
        );
      });
    },
    [
      canEdit,
      diagram,
      holdHistory,
      onUpdateMeta,
      rewriteAll,
      rewriteXmlEdit,
      saveNow,
      saveThen,
      t,
      whenIdle,
    ]
  );

  /**
   * One step that swaps the diagram and its links, taken only once the draft holds the new document:
   * the old diagram's links the caller may view go and `imported` come. The step records what of
   * that the server stored, so an undo restores what was there and a refused link is not counted as
   * added. A save that fails leaves the diagram, the history and the links as they were, except that
   * after a conflict the new document is shown unsaved, so the dialog offers it for download.
   */
  const replaceXml = useCallback(
    async (
      nextXml: string,
      imported: ElementLink[]
    ): Promise<ReplaceOutcome> => {
      const held = declareUtf8(nextXml);
      const refused: ElementLink[] = [];
      // the links change runs inside the save queue, so a publish queued after it names its revision
      const outcome = await whenIdle(() =>
        holdHistory(
          saveThen(held, async () => {
            const before = linksRef.current?.links;
            const change = linkChangeTo(before, { xml: held, links: imported });
            if (!change) {
              push(held);

              return true;
            }
            const asked: LinkStep = { add: [], remove: [] };
            pushChange(asked, held);
            const { links: after } = await sendLinks(change, ({ add = [] }) =>
              refused.push(...add)
            );
            replaceChange(asked, storedStep(change, before, after));

            return true;
          }).then((isSaved) => {
            // still inside the hold, so an edit that waited for the import lands on top of it
            const isLost = isSaved !== true && isConflicted();
            if (isLost) {
              push(held);
            }

            return { isSaved: isSaved === true, isConflicted: isLost };
          })
        )
      );

      return { isSaved: false, isConflicted: false, ...outcome, refused };
    },
    [
      holdHistory,
      isConflicted,
      linksRef,
      push,
      pushChange,
      replaceChange,
      saveThen,
      sendLinks,
      whenIdle,
    ]
  );

  /**
   * Inside the save queue: the server checks each added link against the saved draft, which must
   * hold the element, and a publish queued after it names the links revision it produced.
   */
  const handleChangeLinks = useCallback(
    async (change: BusinessProcessLinkChange) => {
      await whenIdle(() =>
        holdHistory(
          saveThen(undefined, async () => {
            const before = linksRef.current?.links;
            const { links: after } = await sendLinks(change);
            const stored = storedStep(change, before, after);
            if (stored) {
              pushChange(stored);
            }

            return true;
          })
        )
      );
    },
    [holdHistory, linksRef, pushChange, saveThen, sendLinks, whenIdle]
  );

  /**
   * Applies an edit of the XML tab as one undo step (AC-11.2), and says whether a save may go on. A
   * malformed edit, or a stale one that only Apply itself may apply, shows the XML tab instead, so
   * whatever was about to store the diagram stops.
   */
  const applyXmlEdit = (isApply: boolean) => {
    const pending = xmlEditRef.current;
    if (!pending) {
      return true;
    }
    const problem = xmlProblem(pending.text, t);
    if (problem || (!isApply && isStale(pending, diagram()))) {
      changeXmlEdit({ ...pending, problem });
      setPanelTab('xml');

      return false;
    }
    push(declareUtf8(pending.text));
    changeXmlEdit(undefined);

    return true;
  };

  const handleApplyXml = () =>
    whenIdle(() => {
      const hadEdit = Boolean(xmlEditRef.current);
      const isApplied = applyXmlEdit(true);
      if (hadEdit && isApplied) {
        showSuccessToast(
          t('message.business-process-diagram-updated-from-xml')
        );
      }

      return isApplied;
    });

  const handleSelectIssue = (elementId?: string) => {
    if (elementId && nameOf(elementId) !== undefined) {
      setSelectedId(elementId);
      setIsIssueListOpen(false);
    }
  };

  /** Runs in the save queue right after its save, so no other save replaces the draft it names. */
  const publishSaved = async () => {
    const saved = draftRef.current;
    const errors = countIssues(
      saved?.issues.filter(({ severity }) => severity === Severity.Error) ?? []
    ).errors;
    if (!saved || errors > 0) {
      setIsIssueListOpen(true);
      showWarningToast(t('message.bpmn-publish-blocked', { count: errors }));

      return;
    }
    try {
      const published = await publishBusinessProcess(
        id,
        saved.draft.sha256,
        linksRef.current?.linksRevision
      );
      adopt({
        draft: published.draft ?? saved.draft,
        issues: saved.issues,
        publicationStatus:
          published.publicationStatus ?? saved.publicationStatus,
      } as DraftState);
      onPublished(published);
      showSuccessToast(
        t('message.bpmn-published', {
          name: getEntityName(published),
          version: revisionLabel(published.document?.revision),
        })
      );
    } catch (error) {
      if (
        !PRECONDITION_STATUSES.includes(
          (error as AxiosError).response?.status ?? 0
        )
      ) {
        showErrorToast(error as AxiosError);
      } else if (
        (await publishConflictOf(id, saved.draft.sha256)) === 'draft'
      ) {
        meetConflict();
      } else {
        setConflict('links');
      }
    }
  };

  /** Busy from the press, so a publish that waits for a history job is neither silent nor asked for twice. */
  const handlePublish = async () => {
    if (isPublishing) {
      return;
    }
    setIsPublishing(true);
    try {
      await whenIdle(async () => {
        if (applyXmlEdit(false)) {
          await saveThen(undefined, publishSaved);
        }
      });
    } finally {
      setIsPublishing(false);
    }
  };

  /** an explicit save confirms; a failed one has already said why */
  const handleSaveDraft = () =>
    whenIdle(async () => {
      if (applyXmlEdit(false) && (await saveNow())) {
        showSuccessToast(t('message.business-process-draft-saved'));
      }
    });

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
          viewPath={getEntityDetailsPath(
            EntityType.BUSINESS_PROCESS,
            fullyQualifiedName
          )}
          onPublish={() => void handlePublish()}
          onSaveDraft={() => void handleSaveDraft()}
        />
        <Box className="tw:min-h-0 tw:flex-1" wrap="nowrap">
          <FileDropTarget
            className="tw:min-w-0 tw:flex-1"
            onDropFile={onDropFile}>
            <ProcessCanvas
              edit={edit}
              linkCounts={linkCounts}
              linkedData={marks}
              linkedDataToggle={{
                isOn: isDataShown,
                onToggle: () => setIsDataShown((on) => !on),
              }}
              selectedElementId={activeId}
              xml={xml}
              onSelectElement={setSelectedId}
            />
          </FileDropTarget>
          <aside
            className="tw:flex tw:min-h-0 tw:w-[clamp(280px,26vw,340px)] tw:shrink-0 tw:flex-col tw:border-l tw:border-secondary tw:bg-primary"
            data-testid="process-designer-panel">
            <ProcessPropertiesPanel
              businessProcess={businessProcess}
              counts={counts}
              doc={parsed.ok ? parsed.doc : undefined}
              flags={flags}
              links={links}
              model={model}
              selected={element}
              tab={panelTab}
              xml={xml}
              xmlEdit={xmlEdit}
              onApplyXml={() => void handleApplyXml()}
              onChangeLinks={handleChangeLinks}
              onDelete={edit?.onDelete}
              onEdit={handleEdit}
              onTabChange={setPanelTab}
              onUpdateMeta={handleUpdateMeta}
              onXmlEditChange={changeXmlEdit}
            />
          </aside>
        </Box>
        <ProcessStatusBar
          elementCount={countElements(model)}
          flowCount={flowCount}
          isIssueListOpen={isIssueListOpen}
          issues={draft?.issues}
          nameOf={nameOf}
          savedAt={draft?.draft.savedAt}
          onIssueListOpenChange={setIsIssueListOpen}
          onSelectIssue={handleSelectIssue}
        />
      </Box>
      {conflict && (
        <ProcessConflictDialog
          conflict={conflict}
          onClose={() => setConflict(undefined)}
          onDownloadMine={() =>
            downloadFile(xml, `${name}.bpmn`, BPMN_MEDIA_TYPE)
          }
          onReload={() => {
            abandon();
            onReload();
          }}
        />
      )}
    </>
  );
};

export default ProcessDesigner;
