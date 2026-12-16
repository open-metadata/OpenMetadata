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
  ButtonUtility,
  Dialog,
  Modal,
  ModalOverlay,
  Typography,
} from '@openmetadata/ui-core-components';
import { RefreshCcw01, XClose } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { Operation } from 'fast-json-patch';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  getPersonaVersions,
  refreshPersonaAIContextDocument,
  updatePersona,
} from '../../../../rest/PersonaAPI';
import {
  buildPersonaContextVersionHistory,
  PersonaContextVersionEntry,
  stripPersonaContextDerivedState,
} from '../../../../utils/PersonaAIContextUtils';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import Loader from '../../../common/Loader/Loader';
import { VersionButton } from '../../../Entity/EntityVersionTimeLine/VersionButton';

interface VersionHistoryPanelProps {
  canEdit: boolean;
  personaId: string;
  onClose: () => void;
  onRestored?: () => void;
}

/**
 * Persona AI context version history with a Restore action per version. It renders as the
 * fixed full-height overlay (like EntityVersionTimeLine); the page narrows itself with
 * `version-data` while it is open.
 */
export const VersionHistoryPanel = ({
  canEdit,
  personaId,
  onClose,
  onRestored,
}: VersionHistoryPanelProps) => {
  const { t } = useTranslation();
  const isMountedRef = useRef(true);
  const panelRef = useRef<HTMLElement>(null);
  const [loading, setLoading] = useState(false);
  const [entries, setEntries] = useState<PersonaContextVersionEntry[]>([]);
  const [restoringVersion, setRestoringVersion] = useState<string>();
  const [restoreTarget, setRestoreTarget] =
    useState<PersonaContextVersionEntry>();

  // Non-modal panel: move focus in on open and hand it back to the opener on close.
  useEffect(() => {
    const opener =
      document.activeElement instanceof HTMLElement
        ? document.activeElement
        : null;
    panelRef.current?.focus();

    return () => opener?.focus();
  }, []);

  useEffect(() => {
    isMountedRef.current = true;

    return () => {
      isMountedRef.current = false;
    };
  }, []);

  const fetchVersions = useCallback(async () => {
    try {
      setLoading(true);
      const history = buildPersonaContextVersionHistory(
        await getPersonaVersions(personaId)
      );
      if (isMountedRef.current) {
        setEntries(history);
      }
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      if (isMountedRef.current) {
        setLoading(false);
      }
    }
  }, [personaId]);

  useEffect(() => {
    fetchVersions();
  }, [fetchVersions]);

  const handleRestore = useCallback(async () => {
    if (!restoreTarget) {
      return;
    }
    const target = restoreTarget;
    setRestoreTarget(undefined);
    try {
      setRestoringVersion(target.version);
      // Replace the whole contextDefinition in a single JSON-Patch op so the
      // patch never depends on a (possibly stale) snapshot base and never
      // carries derived-field churn. `add` on an existing member replaces it.
      const restored = stripPersonaContextDerivedState(
        target.persona.contextDefinition
      );
      const patch: Operation[] = restored
        ? [{ op: 'add', path: '/contextDefinition', value: restored }]
        : [{ op: 'remove', path: '/contextDefinition' }];
      await updatePersona(personaId, patch);
      // The generic PATCH path does not refresh the cache; force a rebuild so
      // the preview/materialized context reflects the restored definition.
      await refreshPersonaAIContextDocument(personaId);
      showSuccessToast(
        t('message.persona-context-version-restored', {
          version: target.version,
        })
      );
      onRestored?.();
      await fetchVersions();
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      if (isMountedRef.current) {
        setRestoringVersion(undefined);
      }
    }
  }, [fetchVersions, onRestored, personaId, restoreTarget, t]);

  const renderTimeline = () => (
    <div>
      {entries.map((entry) => (
        <VersionButton
          action={
            canEdit && !entry.isCurrent ? (
              <ButtonUtility
                data-testid={`restore-version-${entry.version}`}
                icon={RefreshCcw01}
                isLoading={restoringVersion === entry.version}
                size="sm"
                tooltip={t('label.restore')}
                onClick={() => setRestoreTarget(entry)}
              />
            ) : undefined
          }
          isCurrent={entry.isCurrent}
          key={entry.version}
          selected={entry.isCurrent}
          summary={
            <Box className="tw:gap-1.5" direction="col">
              {entry.changes.map((change) => (
                <Box
                  align="start"
                  gap={2}
                  key={`${change.key}:${JSON.stringify(change.values)}`}>
                  <span className="tw:mt-1.5 tw:size-1.5 tw:shrink-0 tw:rounded-full tw:bg-quaternary" />
                  <span>{t(change.key, change.values)}</span>
                </Box>
              ))}
            </Box>
          }
          version={{
            updatedBy: entry.updatedBy ?? '',
            version: entry.version,
            updatedAt: entry.updatedAt ?? 0,
          }}
        />
      ))}
    </div>
  );

  const renderBody = () => {
    if (loading && entries.length === 0) {
      return (
        <Box align="center" className="tw:min-h-40 tw:flex-1" justify="center">
          <Loader />
        </Box>
      );
    }

    if (entries.length === 0) {
      return (
        <Box
          align="center"
          className="tw:min-h-40 tw:flex-1 tw:p-10"
          justify="center">
          <Typography className="tw:text-tertiary" size="text-sm">
            {t('message.persona-context-history-empty')}
          </Typography>
        </Box>
      );
    }

    return renderTimeline();
  };

  return (
    <>
      <section
        aria-label={t('label.version-history')}
        // Same overlay as EntityVersionTimeLine: fixed to the viewport edge, full height.
        className="versions-list-container tw:outline-none"
        data-testid="persona-context-version-history"
        ref={panelRef}
        tabIndex={-1}>
        <header className="tw:border-b tw:border-secondary tw:px-4 tw:py-3">
          <Box align="start" gap={2} justify="between">
            <Box direction="col" gap={1}>
              <Typography size="text-md" weight="semibold">
                {t('label.version-history')}
              </Typography>
              <Typography color="secondary" size="text-sm">
                {t('message.persona-context-history-subtitle')}
              </Typography>
            </Box>
            <ButtonUtility
              data-testid="version-history-close"
              icon={XClose}
              size="lg"
              tooltip={t('label.close')}
              onClick={onClose}
            />
          </Box>
        </header>
        <div className="tw:flex tw:min-h-0 tw:flex-1 tw:flex-col tw:overflow-auto tw:p-4">
          {renderBody()}
        </div>
      </section>

      {restoreTarget && (
        <ModalOverlay
          isDismissable
          isOpen
          onOpenChange={(isOpen) => {
            if (!isOpen) {
              setRestoreTarget(undefined);
            }
          }}>
          <Modal>
            <Dialog data-testid="restore-version-modal" width={450}>
              <Dialog.Header
                title={t('label.restore-version', {
                  version: restoreTarget.version,
                })}
              />
              <Dialog.Content className="tw:pb-6">
                <Typography className="tw:text-secondary" size="text-sm">
                  {t('message.persona-context-restore-confirmation', {
                    version: restoreTarget.version,
                  })}
                </Typography>
                <Box gap={3} justify="end">
                  <Button
                    color="secondary"
                    onClick={() => setRestoreTarget(undefined)}>
                    {t('label.cancel')}
                  </Button>
                  <Button
                    color="primary"
                    data-testid="confirm-restore-version"
                    iconLeading={RefreshCcw01}
                    onClick={handleRestore}>
                    {t('label.restore')}
                  </Button>
                </Box>
              </Dialog.Content>
            </Dialog>
          </Modal>
        </ModalOverlay>
      )}
    </>
  );
};
