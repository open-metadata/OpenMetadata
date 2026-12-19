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

import { PageLayout } from '@openmetadata/ui-core-components';
import { Persona as PersonaIcon } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import classNames from 'classnames';
import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import DocumentTitle from '../../../components/common/DocumentTitle/DocumentTitle';
import NoDataPlaceholder from '../../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import Loader from '../../../components/common/Loader/Loader';
import ContextCenterHeader from '../../../components/ContextCenter/ContextCenterHeader/ContextCenterHeader.component';
import { useContextCenterPageLayout } from '../../../components/ContextCenter/ContextCenterLayout/useContextCenterPageLayout';
import { PersonaAIContext } from '../../../components/ContextCenter/PersonaAIContext/PersonaAIContext.component';
import { VersionHistoryPanel } from '../../../components/ContextCenter/PersonaAIContext/VersionHistoryPanel/VersionHistoryPanel.component';
import { Persona } from '../../../generated/entity/teams/persona';
import { useAuth } from '../../../hooks/authHooks';
import { useIsAiMode } from '../../../hooks/useAppMode';
import { useFqn } from '../../../hooks/useFqn';
import { getPersonaByName } from '../../../rest/PersonaAPI';
import contextCenterClassBase from '../../../utils/ContextCenterClassBase';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { showErrorToast } from '../../../utils/ToastUtils';

const ContextCenterAIContextDetailPage = () => {
  const { t } = useTranslation();
  const isAiMode = useIsAiMode();
  const pageLayoutClassNames = useContextCenterPageLayout();
  const { fqn } = useFqn();
  const { isAdminUser } = useAuth();
  const [persona, setPersona] = useState<Persona>();
  const [isLoading, setIsLoading] = useState(true);
  const [isVersionHistoryOpen, setIsVersionHistoryOpen] = useState(false);

  const fetchPersona = useCallback(async () => {
    if (!fqn) {
      setIsLoading(false);

      return;
    }
    try {
      setIsLoading(true);
      setPersona(await getPersonaByName(fqn));
    } catch (error) {
      showErrorToast(error as AxiosError);
      setPersona(undefined);
    } finally {
      setIsLoading(false);
    }
  }, [fqn]);

  useEffect(() => {
    fetchPersona();
  }, [fetchPersona]);

  useEffect(() => {
    setIsVersionHistoryOpen(false);
  }, [fqn]);

  const personaName = persona ? getEntityName(persona) : fqn;
  // A failed refetch clears the persona; the panel (and the narrowing) go with it.
  const showVersionHistory = isVersionHistoryOpen && Boolean(persona);

  return (
    <div
      className={classNames(
        'tw:flex tw:flex-col tw:h-full tw:overflow-hidden',
        contextCenterClassBase.getPageContainerClassName(isAiMode),
        // The version history is fixed to the viewport edge; `version-data` narrows the page
        // to keep it clear (it loses to `tw:w-full`, so the two are exclusive).
        {
          'version-data': showVersionHistory,
          'tw:w-full': !showVersionHistory,
        }
      )}
      data-testid="context-center-ai-context-detail-page">
      <DocumentTitle title={personaName} />
      <PageLayout
        className={pageLayoutClassNames.root}
        data-testid="context-center-page-layout">
        <PageLayout.Header className={pageLayoutClassNames.header}>
          <ContextCenterHeader
            breadcrumbs={[
              {
                label: t('label.ai-context'),
                href: contextCenterClassBase.getAIContextListPath(),
              },
              { label: personaName },
            ]}
            hasPermission={isAdminUser}
            subtitle={t('message.persona-ai-context-description')}
            title={personaName}
          />
        </PageLayout.Header>
        <PageLayout.Content
          className={classNames(
            'tw:flex tw:flex-col tw:min-h-0 tw:overflow-y-auto',
            pageLayoutClassNames.content
          )}>
          {isLoading && <Loader />}
          {!isLoading && !persona && (
            <NoDataPlaceholder
              description={t('message.no-persona-ai-context-description')}
              icon={PersonaIcon}
              title={t('message.no-persona-available')}
            />
          )}
          {!isLoading && persona && (
            <PersonaAIContext
              canEdit={Boolean(isAdminUser)}
              persona={persona}
              onOpenVersionHistory={() => setIsVersionHistoryOpen(true)}
            />
          )}
        </PageLayout.Content>
      </PageLayout>
      {showVersionHistory && persona && (
        // Refetching the persona remounts PersonaAIContext, which reloads the restored definition.
        <VersionHistoryPanel
          canEdit={Boolean(isAdminUser)}
          personaId={persona.id}
          onClose={() => setIsVersionHistoryOpen(false)}
          onRestored={fetchPersona}
        />
      )}
    </div>
  );
};

export default ContextCenterAIContextDetailPage;
