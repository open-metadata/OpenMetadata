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

import { Badge, Box, Button, Dropdown } from '@openmetadata/ui-core-components';
import {
  Brush01,
  CheckCircle,
  Copy01,
  Eye,
  RefreshCcw01,
} from '@openmetadata/ui-core-components/icons';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { Key, ReactNode, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Persona } from '../../../../../../generated/entity/teams/persona';
import { EntityReference } from '../../../../../../generated/entity/type';
import { usePersonaCustomizeStore } from '../../../../../../hooks/platform/usePersonaCustomizeStore';
import {
  docStoreQueryKey,
  personaDocFqn,
} from '../../../../../../rest/queries/docStoreQuery';
import { hasSameLayoutData } from '../../../../../../utils/CustomizePage/PersonaPage.utils';
import { getEntityName } from '../../../../../../utils/EntityNameUtils';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../../utils/ToastUtils';
import ConfirmationModal from '../../../../../Modals/ConfirmationModal/ConfirmationModal';
import { APP_MODE_SIDEBAR_CUSTOMIZATION_CHANGED_EVENT } from '../../../../../platform/ai-shell/Sidebar/appModeSidebar.constants';
import type { PersonaAppMode, PersonaView } from './Personas.types';
import { PERSONA_APP_HOME_PAGE } from './Personas.utils';
import {
  duplicatePersona,
  resetToShippedLayout,
  saveTeamAssignments,
} from './prebuiltPersona.api';
import {
  layoutDocumentQuery,
  PERSONA_LISTS_QUERY_KEY,
} from './prebuiltPersona.queries';
import {
  canCustomizeVisually,
  prebuiltLayoutFqn,
  splitMembers,
} from './prebuiltPersona.utils';
import PrebuiltPersonaUsers from './PrebuiltPersonaUsers';

type MenuAction = 'default' | 'duplicate' | 'reset';

interface PrebuiltPersonaDetailProps {
  persona: Persona;
  canEdit: boolean;
  onNavigate: (view: PersonaView) => void;
  /** Resolves `false` when the update failed; the error is already shown. */
  onPatch: (data: Partial<Persona>) => Promise<boolean>;
  /** Loads the persona again after its teams changed. */
  onRefresh: () => Promise<void>;
  onToggleDefault: () => Promise<void>;
  onSetHeaderActions: (actions: ReactNode) => void;
  onSetHeaderTitleSuffix: (suffix: ReactNode) => void;
}

const PrebuiltPersonaDetail = ({
  persona,
  canEdit,
  onNavigate,
  onPatch,
  onRefresh,
  onToggleDefault,
  onSetHeaderActions,
  onSetHeaderTitleSuffix,
}: PrebuiltPersonaDetailProps) => {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const [isResetOpen, setIsResetOpen] = useState(false);
  const [isResetting, setIsResetting] = useState(false);

  const personaFqn = persona.fullyQualifiedName ?? persona.name;
  const documentFqn = personaDocFqn(persona) ?? '';
  const { data: layout } = useQuery(layoutDocumentQuery(documentFqn));
  const { data: shippedLayout } = useQuery(
    layoutDocumentQuery(prebuiltLayoutFqn(personaFqn))
  );
  const canReset =
    Boolean(layout && shippedLayout) &&
    !hasSameLayoutData(layout, shippedLayout);

  const openApp = (mode: PersonaAppMode) =>
    onNavigate({
      type: 'app',
      fqn: personaFqn,
      name: getEntityName(persona),
      mode,
      page: PERSONA_APP_HOME_PAGE,
    });

  const handleDuplicate = async () => {
    try {
      const copy = await duplicatePersona(
        persona,
        t('label.entity-copy', { entity: getEntityName(persona) })
      );
      showSuccessToast(
        t('server.create-entity-success', { entity: getEntityName(copy) })
      );
      onNavigate({
        type: 'detail',
        fqn: copy.fullyQualifiedName ?? copy.name,
        name: getEntityName(copy),
      });
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      void queryClient.invalidateQueries({ queryKey: PERSONA_LISTS_QUERY_KEY });
    }
  };

  const handleReset = async () => {
    setIsResetting(true);
    try {
      const saved = await resetToShippedLayout(personaFqn);
      queryClient.setQueryData(docStoreQueryKey(documentFqn), saved);
      // Unsaved edits left in the customize mode would bring the old layout back.
      usePersonaCustomizeStore.getState().stop();
      window.dispatchEvent(
        new CustomEvent(APP_MODE_SIDEBAR_CUSTOMIZATION_CHANGED_EVENT)
      );
      setIsResetOpen(false);
      showSuccessToast(
        t('server.update-entity-success', { entity: getEntityName(persona) })
      );
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsResetting(false);
    }
  };

  const handleMenuAction = (key: Key) => {
    switch (key as MenuAction) {
      case 'default':
        return void onToggleDefault();
      case 'duplicate':
        return void handleDuplicate();
      default:
        return setIsResetOpen(true);
    }
  };

  const handleMembersChange = async (members: EntityReference[]) => {
    const { users, teams } = splitMembers(members);
    const isSaved = await onPatch({ users });
    if (!isSaved) {
      return false;
    }
    try {
      await saveTeamAssignments(persona, teams);

      return true;
    } catch (error) {
      showErrorToast(error as AxiosError);

      return false;
    } finally {
      await onRefresh();
      void queryClient.invalidateQueries({ queryKey: PERSONA_LISTS_QUERY_KEY });
    }
  };

  // The header keeps the nodes it is given, so they call the latest handlers.
  const handlersRef = useRef({ handleMenuAction, openApp });
  handlersRef.current = { handleMenuAction, openApp };

  useEffect(() => {
    onSetHeaderTitleSuffix(
      <Box align="center" gap={2}>
        <Badge
          color="brand"
          data-testid="prebuilt-badge"
          size="sm"
          type="color">
          {t('label.prebuilt')}
        </Badge>
        {persona.default && (
          <Badge
            color="success"
            data-testid="default-badge"
            size="sm"
            type="color">
            {t('label.default')}
          </Badge>
        )}
      </Box>
    );
  }, [onSetHeaderTitleSuffix, persona.default, t]);

  useEffect(() => {
    onSetHeaderActions(
      <Box align="center" gap={2}>
        {canCustomizeVisually(persona) && (
          <>
            <Button
              color="secondary"
              data-testid="preview-as-member"
              iconLeading={Eye}
              size="sm"
              onPress={() => handlersRef.current.openApp('preview')}>
              {t('label.preview-as-member')}
            </Button>
            <Button
              color="primary"
              data-testid="customize-template"
              iconLeading={Brush01}
              isDisabled={!canEdit}
              size="sm"
              onPress={() => handlersRef.current.openApp('edit')}>
              {t('label.customize-template')}
            </Button>
          </>
        )}
        {canEdit && (
          <Dropdown.Root>
            <Dropdown.DotsButton data-testid="persona-actions" />
            <Dropdown.Popover className="tw:w-60">
              <Dropdown.Menu
                aria-label={t('label.action-plural')}
                disabledKeys={canReset ? [] : ['reset']}
                selectionMode="none"
                onAction={(key) => handlersRef.current.handleMenuAction(key)}>
                <Dropdown.Item
                  data-testid="toggle-default-persona"
                  icon={CheckCircle}
                  id="default"
                  label={
                    persona.default
                      ? t('label.remove-default')
                      : t('label.set-as-default')
                  }
                />
                <Dropdown.Item
                  data-testid="duplicate-persona"
                  icon={Copy01}
                  id="duplicate"
                  label={t('label.duplicate-as-custom-persona')}
                />
                <Dropdown.Separator />
                <Dropdown.Item
                  data-testid="reset-persona"
                  icon={RefreshCcw01}
                  id="reset"
                  label={t('label.reset-to-default')}
                />
              </Dropdown.Menu>
            </Dropdown.Popover>
          </Dropdown.Root>
        )}
      </Box>
    );
  }, [onSetHeaderActions, persona, canEdit, canReset, t]);

  return (
    <Box className="tw:px-8 tw:pb-8" data-testid="prebuilt-persona-detail">
      <Box className="tw:min-w-0 tw:flex-1" direction="col">
        <PrebuiltPersonaUsers
          canEdit={canEdit}
          persona={persona}
          onMembersChange={handleMembersChange}
        />
      </Box>
      <ConfirmationModal
        bodyText={t('message.reset-persona-layout-confirmation', {
          persona: getEntityName(persona),
        })}
        cancelText={t('label.cancel')}
        confirmText={t('label.reset')}
        header={t('label.reset-to-default')}
        isLoading={isResetting}
        visible={isResetOpen}
        onCancel={() => setIsResetOpen(false)}
        onConfirm={() => void handleReset()}
      />
    </Box>
  );
};

export default PrebuiltPersonaDetail;
