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
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { startCase } from 'lodash';
import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { useUnsavedChangesPrompt } from '../../../../hooks/discovery/personal-space/useUnsavedChangesPrompt';
import {
  selectIsDirty,
  selectIsReady,
  usePersonaCustomizeStore,
} from '../../../../hooks/platform/usePersonaCustomizeStore';
import { useEntityPermissions } from '../../../../hooks/useEntityPermissions/useEntityPermissions';
import { usePersonalSpaceStore } from '../../../../hooks/usePersonalSpaceStore';
import { docStoreQueryKey } from '../../../../rest/queries/docStoreQuery';
import {
  hasSameLayoutData,
  rebasePersonaDocument,
} from '../../../../utils/CustomizePage/PersonaPage.utils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import NoDataPlaceholder from '../../../common/EmptyPlaceholder/NoDataPlaceholder';
import SomethingWentWrongPlaceholder from '../../../common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import Loader from '../../../common/Loader/Loader';
import UnsavedChangesPrompt from '../../../discovery/personal-space/Profile/components/UnsavedChangesPrompt';
import { savePersonaDocument } from '../../../discovery/personal-space/Profile/tabs/personas/customize/customizeEditor.utils';
import { APP_MODE_SIDEBAR_CUSTOMIZATION_CHANGED_EVENT } from '../../ai-shell/Sidebar/appModeSidebar.constants';
import {
  getDocumentIfStored,
  personaCustomizeQuery,
} from './personaCustomizeApp.queries';
import { restoreDefaults } from './personaCustomizeApp.utils';
import PersonaCustomizeBar from './PersonaCustomizeBar';
import PersonaHomePage from './PersonaHomePage';
import PersonaPageEditor from './PersonaPageEditor';
import PreviewListingPage from './PreviewListingPage';
import PreviewNavigation from './PreviewNavigation';
import { usePersonaAppNav } from './usePersonaAppNav';

/**
 * The visual customize mode: the app as members of a persona see it, with
 * sample data, where the sidebar, Home and details pages are edited in place
 * into one draft. It works for any persona; who is offered it is decided by
 * `canCustomizeVisually`.
 */
const PersonaCustomizeApp = () => {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const { view, activeItem, activePage, detailsType, goTo, setHash } =
    usePersonaAppNav();
  const openPersonalSpace = usePersonalSpaceStore((state) => state.open);
  const personaFqn = view?.fqn ?? '';

  const { canEditAll, isLoading: isPermissionLoading } = useEntityPermissions(
    ResourceEntity.PERSONA,
    personaFqn
  );
  const { data, isError, refetch } = useQuery(
    personaCustomizeQuery(personaFqn)
  );

  const {
    persona,
    draftDocument,
    savedDocument,
    revision,
    start,
    discard,
    replaceDraft,
    markSaved,
    stop,
  } = usePersonaCustomizeStore();
  const isDirty = usePersonaCustomizeStore(selectIsDirty);
  const isReady = usePersonaCustomizeStore(selectIsReady(personaFqn));
  const [isSaving, setIsSaving] = useState(false);

  useEffect(() => {
    if (data && !isPermissionLoading) {
      start(data.persona, data.document, canEditAll);
    }
  }, [data, canEditAll, isPermissionLoading, start]);

  // Back and in-app links keep the draft in the store; a reload would not.
  useEffect(() => {
    if (!isDirty) {
      return undefined;
    }
    const warn = (event: BeforeUnloadEvent) => event.preventDefault();
    window.addEventListener('beforeunload', warn);

    return () => window.removeEventListener('beforeunload', warn);
  }, [isDirty]);

  const handleSave = async () => {
    if (!savedDocument || !draftDocument) {
      return false;
    }
    setIsSaving(true);
    try {
      // The save is a patch by position, so it must start from what is stored now.
      const latest =
        (await getDocumentIfStored(savedDocument.fullyQualifiedName ?? '')) ??
        savedDocument;
      const { data: mergedData } = rebasePersonaDocument(
        savedDocument,
        draftDocument,
        latest
      );
      const saved = await savePersonaDocument(latest, (document) => {
        document.data = mergedData;
      });
      markSaved(
        saved,
        draftDocument,
        !hasSameLayoutData(savedDocument, latest)
      );
      // Members' pages read this cache slot; the live sidebar listens instead.
      queryClient.setQueryData(
        docStoreQueryKey(saved.fullyQualifiedName ?? ''),
        saved
      );
      window.dispatchEvent(
        new CustomEvent(APP_MODE_SIDEBAR_CUSTOMIZATION_CHANGED_EVENT)
      );
      showSuccessToast(
        t('server.update-entity-success', {
          entity: persona && getEntityName(persona),
        })
      );

      return true;
    } catch (error) {
      showErrorToast(error as AxiosError);

      return false;
    } finally {
      setIsSaving(false);
    }
  };

  const { runGuarded, promptProps } = useUnsavedChangesPrompt(
    isDirty,
    handleSave
  );

  const mode = canEditAll && view?.mode === 'edit' ? 'edit' : 'preview';

  const restoredDraft = useMemo(
    () =>
      data && draftDocument
        ? restoreDefaults(
            draftDocument,
            data.shippedDocument ?? undefined,
            detailsType
          )
        : undefined,
    [data, draftDocument, detailsType]
  );

  const returnToPersona = () => {
    setHash('personas', encodeURIComponent(personaFqn));
    openPersonalSpace('profile');
  };

  const handleClose = () =>
    runGuarded(() => {
      stop();
      returnToPersona();
    });

  if (isError) {
    return (
      <Box className="tw:relative tw:h-full">
        <SomethingWentWrongPlaceholder
          actions={[
            {
              key: 'close',
              label: t('label.close'),
              color: 'secondary',
              // Unsaved edits are kept, as with Back.
              onPress: returnToPersona,
            },
            {
              key: 'reload',
              label: t('label.reload'),
              color: 'primary',
              onPress: () => void refetch(),
            },
          ]}
        />
      </Box>
    );
  }

  if (!isReady || !persona || !view) {
    return <Loader />;
  }

  const renderPage = () => {
    if (detailsType) {
      return (
        <PersonaPageEditor
          key={`${detailsType}-${mode}-${revision}`}
          mode={mode}
          pageType={detailsType}
        />
      );
    }

    switch (activePage?.kind) {
      case 'home':
        return <PersonaHomePage key={`${mode}-${revision}`} mode={mode} />;
      case 'layout':
        return (
          <PersonaPageEditor
            key={`${activePage.pageType}-${mode}-${revision}`}
            mode={mode}
            pageType={activePage.pageType}
          />
        );
      case 'listing':
        return (
          <PreviewListingPage
            key={`${activePage.path}-${mode}`}
            listing={activePage}
            mode={mode}
            onOpen={(nextType) => goTo({ pageType: nextType })}
          />
        );
      default:
        return (
          <Box className="tw:relative tw:min-h-120 tw:flex-1">
            <NoDataPlaceholder
              data-testid="page-not-in-preview"
              description={t('message.page-not-in-preview-description')}
              icon={activeItem && <activeItem.icon />}
              title={t('message.page-not-in-preview', {
                page: activeItem ? t(activeItem.labelKey) : view.page,
              })}
            />
          </Box>
        );
    }
  };

  return (
    <Box
      className="tw:relative tw:h-full tw:min-h-0"
      data-testid="persona-customize-app"
      direction="col">
      <PersonaCustomizeBar
        canEdit={canEditAll}
        canRestore={
          Boolean(restoredDraft) &&
          !hasSameLayoutData(restoredDraft, draftDocument)
        }
        detailsTitle={detailsType && startCase(detailsType)}
        isDirty={isDirty}
        isSaving={isSaving}
        mode={mode}
        persona={persona}
        onBack={() => goTo({ page: view.page })}
        onClose={handleClose}
        onDiscard={discard}
        onModeChange={(nextMode) => goTo({ mode: nextMode })}
        onRestore={() => restoredDraft && replaceDraft(() => restoredDraft)}
        onSave={() => void handleSave()}
      />
      <Box
        className="tw:min-h-0 tw:flex-1 tw:overflow-y-auto tw:px-6 tw:pt-24 tw:pb-8"
        direction="col">
        <PreviewNavigation>{renderPage()}</PreviewNavigation>
      </Box>
      <UnsavedChangesPrompt {...promptProps} />
    </Box>
  );
};

export default PersonaCustomizeApp;
