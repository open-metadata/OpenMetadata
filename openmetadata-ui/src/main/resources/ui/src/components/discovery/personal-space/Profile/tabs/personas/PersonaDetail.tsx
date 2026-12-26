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
  Card,
  Input,
  Tabs,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  CheckCircle,
  Edit01 as Edit,
  Trash01 as Delete,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import React, {
  FC,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { NO_PERMISSION_FOR_ACTION } from '../../../../../../constants/HelperTextUtil';
import { EntityType } from '../../../../../../enums/entity.enum';
import { ResourceEntity } from '../../../../../../enums/permissions.enum';
import { Persona } from '../../../../../../generated/entity/teams/persona';
import { EntityReference } from '../../../../../../generated/entity/type';
import { useEntityPermissions } from '../../../../../../hooks/useEntityPermissions/useEntityPermissions';
import {
  getPersonaByName,
  updatePersona,
} from '../../../../../../rest/PersonaAPI';
import { getEntityName } from '../../../../../../utils/EntityNameUtils';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../../utils/ToastUtils';
import CopyButton from '../../../../../common/CopyButton/CopyButton';
import DeleteEntityPopover from '../../../../../common/DeleteWidget/DeleteEntityPopover';
import Loader from '../../../../../common/Loader/Loader';
import RichTextEditor from '../../../../../common/RichTextEditor/RichTextEditor';
import { EditorContentRef } from '../../../../../common/RichTextEditor/RichTextEditor.interface';
import RichTextEditorPreviewerV1 from '../../../../../common/RichTextEditor/RichTextEditorPreviewerV1';
import SubCategoryGrid from './customize/SubCategoryGrid';
import PersonaCustomizeGrid from './PersonaCustomizeGrid';
import type { PersonaDetailTab, PersonaView } from './Personas.types';
import { viewToSubPath } from './Personas.utils';
import PersonaUsersTab from './PersonaUsersTab';
import { PREBUILT_PERSONA_FIELDS } from './prebuiltPersona.constants';
import { isPrebuiltPersona } from './prebuiltPersona.utils';
import PrebuiltPersonaDetail from './PrebuiltPersonaDetail';

interface PersonaDetailProps {
  fqn: string;
  activeTab: PersonaDetailTab;
  /** `governance` / `data-assets`: Customize UI lists that category's entities. */
  subCategory?: string;
  onTabChange: (tab: PersonaDetailTab) => void;
  onSelectCategory: (category: string) => void;
  onDeleted: () => void;
  onRename: (name: string) => void;
  onNavigate: (view: PersonaView) => void;
  /** Reports the persona on screen; the header differs for prebuilt ones. */
  onLoaded: (persona: Persona) => void;
  onSetHeaderActions: (actions: React.ReactNode) => void;
  onSetHeaderTitleInput: (titleInput: React.ReactNode) => void;
  onSetHeaderTitleSuffix: (titleSuffix: React.ReactNode) => void;
}

const PersonaDetail: FC<PersonaDetailProps> = ({
  fqn,
  activeTab,
  subCategory,
  onTabChange,
  onSelectCategory,
  onDeleted,
  onRename,
  onNavigate,
  onLoaded,
  onSetHeaderActions,
  onSetHeaderTitleInput,
  onSetHeaderTitleSuffix,
}) => {
  const { t } = useTranslation();

  const [persona, setPersona] = useState<Persona>();
  const [isLoading, setIsLoading] = useState(true);

  const [isEditingDesc, setIsEditingDesc] = useState(false);
  const [isSavingDesc, setIsSavingDesc] = useState(false);
  const descEditorRef = useRef<EditorContentRef>(null);

  const [isRenameOpen, setIsRenameOpen] = useState(false);
  const [renameValue, setRenameValue] = useState('');
  const [isSavingRename, setIsSavingRename] = useState(false);

  const [isTogglingDefault, setIsTogglingDefault] = useState(false);

  const fetchRequestIdRef = useRef(0);

  // Personas are not soft-deletable here (ManageButton legacy passed deleted=false),
  // so the permission lookup is deliberately ungated.
  const {
    canEditAll,
    canEditDescription,
    canDelete: hasDeletePermission,
  } = useEntityPermissions(ResourceEntity.PERSONA, fqn);

  // Deep link that reopens this persona in the personal-space modal.
  const personaLink = `${globalThis.location.origin}${
    globalThis.location.pathname
  }#personas/${viewToSubPath({ type: 'detail', fqn, name: fqn })}`;

  const fetchPersona = useCallback(async () => {
    const requestId = ++fetchRequestIdRef.current;
    setIsLoading(true);
    try {
      const data = await getPersonaByName(fqn, PREBUILT_PERSONA_FIELDS);
      // Drop the response when a later fqn change has superseded this request,
      // so persona A's data can never land after the prop has moved to persona B.
      if (fetchRequestIdRef.current !== requestId) {
        return;
      }
      setPersona(data);
      onRename(getEntityName(data));
    } catch (error) {
      if (fetchRequestIdRef.current !== requestId) {
        return;
      }
      showErrorToast(error as AxiosError);
      // Clear the previously loaded persona so its body/actions cannot keep
      // rendering under the new fqn's header when the refetch fails.
      setPersona(undefined);
    } finally {
      if (fetchRequestIdRef.current === requestId) {
        setIsLoading(false);
      }
    }
  }, [fqn, onRename]);

  useEffect(() => {
    void fetchPersona();
  }, [fetchPersona]);

  const refreshPersona = useCallback(async () => {
    try {
      setPersona(await getPersonaByName(fqn, PREBUILT_PERSONA_FIELDS));
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  }, [fqn]);

  useEffect(() => {
    if (persona) {
      onLoaded(persona);
    }
  }, [persona, onLoaded]);

  const isPrebuilt = isPrebuiltPersona(persona);

  // Discard persona-specific editing state when the persona changes. The
  // parent re-mounts this component per fqn (key={fqn}); this guard also makes
  // a no-key re-render safe, so an open rename/edit session for persona A can
  // never be submitted against persona B after an fqn-only prop change.
  useEffect(() => {
    setIsEditingDesc(false);
    setIsRenameOpen(false);
    setRenameValue('');
  }, [fqn]);

  const patchPersona = useCallback(
    async (data: Partial<Persona>) => {
      if (!persona) {
        return false;
      }
      const diff = compare(persona, { ...persona, ...data });
      if (diff.length === 0) {
        return true;
      }
      try {
        const response = await updatePersona(persona.id, diff);
        // The update response leaves out the derived team list.
        setPersona({ ...response, teams: persona.teams });

        return true;
      } catch (error) {
        showErrorToast(error as AxiosError);

        return false;
      }
    },
    [persona]
  );

  const handleSaveDescription = useCallback(async () => {
    const description = descEditorRef.current?.getEditorContent() ?? '';
    setIsSavingDesc(true);
    const ok = await patchPersona({ description });
    setIsSavingDesc(false);
    if (ok) {
      setIsEditingDesc(false);
      showSuccessToast(
        t('server.update-entity-success', { entity: t('label.persona') })
      );
    }
  }, [patchPersona, t]);

  const handleSaveRename = useCallback(async () => {
    if (!renameValue.trim()) {
      return;
    }
    setIsSavingRename(true);
    const ok = await patchPersona({ displayName: renameValue.trim() });
    setIsSavingRename(false);
    if (ok) {
      setIsRenameOpen(false);
      onRename(renameValue.trim());
      showSuccessToast(
        t('server.update-entity-success', { entity: t('label.persona') })
      );
    }
  }, [renameValue, patchPersona, onRename, t]);

  const handleToggleDefault = useCallback(async () => {
    if (!persona) {
      return;
    }
    setIsTogglingDefault(true);
    const ok = await patchPersona({ default: !persona.default });
    setIsTogglingDefault(false);
    if (ok) {
      showSuccessToast(
        persona.default
          ? t('message.default-persona-removed-successfully')
          : t('message.default-persona-set-successfully')
      );
    }
  }, [persona, patchPersona, t]);

  const handleUpdateUsers = useCallback(
    (users: EntityReference[]) => patchPersona({ users }),
    [patchPersona]
  );

  // ─── Header actions injection ──────────────────────────────────────────────
  const titleInputNode = useMemo<React.ReactNode>(() => {
    if (!isRenameOpen) {
      return undefined;
    }

    return (
      <Box align="center" direction="row" gap={2}>
        <Input
          // The input renders in the parent header a render later, so focus it
          // on mount rather than from an effect here.
          // eslint-disable-next-line jsx-a11y/no-autofocus -- user just asked to rename
          autoFocus
          aria-label={t('label.display-name')}
          className="tw:text-lg tw:font-bold"
          data-testid="persona-rename-input"
          value={renameValue}
          onChange={setRenameValue}
        />
        <Button
          color="tertiary"
          isDisabled={isSavingRename}
          size="xs"
          onPress={() => {
            setIsRenameOpen(false);
            setRenameValue('');
          }}>
          {t('label.cancel')}
        </Button>
        <Button
          color="primary"
          isDisabled={!renameValue.trim()}
          isLoading={isSavingRename}
          size="xs"
          onPress={handleSaveRename}>
          {t('label.save')}
        </Button>
      </Box>
    );
  }, [isRenameOpen, renameValue, isSavingRename, handleSaveRename, t]);

  const renameSuffix = useMemo<React.ReactNode>(() => {
    if (isRenameOpen || !persona) {
      return undefined;
    }

    return (
      <Box align="center" direction="row" gap={1}>
        <ButtonUtility
          data-testid="rename-persona-btn"
          icon={Edit}
          isDisabled={!canEditDescription}
          size="lg"
          tooltip={String(
            canEditDescription ? t('label.rename') : t(NO_PERMISSION_FOR_ACTION)
          )}
          tooltipPlacement="right"
          onPress={() => {
            setRenameValue(persona.displayName || persona.name || '');
            setIsRenameOpen(true);
          }}
        />
        <CopyButton
          testId="copy-persona-link"
          tooltip={t('label.copy-item', { item: t('label.url-uppercase') })}
          tooltipPlacement="right"
          value={personaLink}
        />
      </Box>
    );
  }, [isRenameOpen, persona, canEditDescription, personaLink, t]);

  const actionsNode = useMemo<React.ReactNode>(() => {
    if (isRenameOpen || !persona) {
      return undefined;
    }

    const canDeletePersona = canEditAll || hasDeletePermission;

    return (
      <Box align="center" direction="row" gap={2}>
        <Button
          color="secondary"
          data-testid="set-default-persona-btn"
          iconLeading={CheckCircle}
          isDisabled={!canEditAll}
          isLoading={isTogglingDefault}
          size="xs"
          onPress={handleToggleDefault}>
          {persona.default
            ? t('label.remove-default')
            : t('label.set-as-default')}
        </Button>
        <DeleteEntityPopover
          afterDeleteAction={onDeleted}
          allowSoftDelete={false}
          data-testid="delete-persona-popover"
          entityId={persona.id}
          entityName={getEntityName(persona)}
          entityType={EntityType.PERSONA}>
          <ButtonUtility
            data-testid="delete-persona-btn"
            icon={Delete}
            isDisabled={!canDeletePersona}
            size="lg"
            tooltip={String(
              canDeletePersona ? t('label.delete') : t(NO_PERMISSION_FOR_ACTION)
            )}
            tooltipPlacement="left"
          />
        </DeleteEntityPopover>
      </Box>
    );
  }, [
    isRenameOpen,
    persona,
    canEditAll,
    hasDeletePermission,
    isTogglingDefault,
    onDeleted,
    handleToggleDefault,
    t,
  ]);

  useEffect(() => {
    // PrebuiltPersonaDetail sets its own header.
    if (isPrebuilt) {
      return;
    }
    onSetHeaderTitleInput(titleInputNode);
    onSetHeaderTitleSuffix(renameSuffix);
    onSetHeaderActions(actionsNode);
  }, [
    isPrebuilt,
    titleInputNode,
    renameSuffix,
    actionsNode,
    onSetHeaderActions,
    onSetHeaderTitleInput,
    onSetHeaderTitleSuffix,
  ]);

  const tabContent = useMemo(() => {
    if (activeTab === 'users') {
      return (
        <PersonaUsersTab
          canEdit={canEditAll}
          personaName={persona ? getEntityName(persona) : ''}
          users={persona?.users ?? []}
          onUsersChange={handleUpdateUsers}
        />
      );
    }

    if (subCategory) {
      return (
        <SubCategoryGrid
          baseCategory={subCategory}
          onSelectEntity={(entityKey) =>
            onSelectCategory(`${subCategory}/${entityKey}`)
          }
        />
      );
    }

    return <PersonaCustomizeGrid onSelectCategory={onSelectCategory} />;
  }, [
    activeTab,
    canEditAll,
    persona,
    handleUpdateUsers,
    onSelectCategory,
    subCategory,
  ]);

  if (isLoading) {
    return <Loader />;
  }

  if (!persona) {
    return null;
  }

  if (isPrebuilt) {
    return (
      <PrebuiltPersonaDetail
        canEdit={canEditAll}
        persona={persona}
        onNavigate={onNavigate}
        onPatch={patchPersona}
        onRefresh={refreshPersona}
        onSetHeaderActions={onSetHeaderActions}
        onSetHeaderTitleSuffix={onSetHeaderTitleSuffix}
        onToggleDefault={handleToggleDefault}
      />
    );
  }

  const descriptionPreview = persona.description ? (
    <RichTextEditorPreviewerV1 markdown={persona.description} />
  ) : (
    <Typography className="tw:text-tertiary" size="text-sm">
      {t('label.no-description')}
    </Typography>
  );

  return (
    <Box
      className="tw:px-8 tw:pb-8"
      data-testid="persona-detail-container"
      direction="col"
      gap={4}>
      <Card className="tw:mb-2" size="sm" variant="muted">
        <Card.Content>
          <Box direction="col" gap={2}>
            <Box align="center" direction="row" gap={2}>
              <Typography className="tw:text-primary" weight="medium">
                {t('label.description')}
              </Typography>
              {canEditDescription && !isEditingDesc && (
                <ButtonUtility
                  data-testid="edit-persona-description-btn"
                  icon={Edit}
                  tooltip={String(
                    t('label.edit-entity', { entity: t('label.description') })
                  )}
                  tooltipPlacement="right"
                  onPress={() => setIsEditingDesc(true)}
                />
              )}
            </Box>
            {isEditingDesc ? (
              <Box direction="col" gap={2}>
                <RichTextEditor
                  className="new-form-style"
                  initialValue={persona.description ?? ''}
                  ref={descEditorRef}
                />
                <Box direction="row" gap={2} justify="end">
                  <Button
                    color="tertiary"
                    isDisabled={isSavingDesc}
                    size="sm"
                    onPress={() => setIsEditingDesc(false)}>
                    {t('label.cancel')}
                  </Button>
                  <Button
                    color="primary"
                    isLoading={isSavingDesc}
                    size="sm"
                    onPress={handleSaveDescription}>
                    {t('label.save')}
                  </Button>
                </Box>
              </Box>
            ) : (
              descriptionPreview
            )}
          </Box>
        </Card.Content>
      </Card>

      <Tabs
        selectedKey={activeTab}
        onSelectionChange={(k) => onTabChange(k as PersonaDetailTab)}>
        <Tabs.List size="sm" type="underline">
          <Tabs.Item id="customize-ui">{t('label.customize-ui')}</Tabs.Item>
          <Tabs.Item id="users">
            {`${t('label.user-plural')} (${persona.users?.length ?? 0})`}
          </Tabs.Item>
        </Tabs.List>
      </Tabs>

      <Box className="tw:flex-1 tw:min-h-0 tw:p-1">{tabContent}</Box>
    </Box>
  );
};

export default PersonaDetail;
