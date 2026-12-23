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
import classNames from 'classnames';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate, useParams } from 'react-router-dom';
import DocumentTitle from '../../../../components/common/DocumentTitle/DocumentTitle';
import HeaderBreadcrumb from '../../../../components/common/HeaderBreadcrumb/HeaderBreadcrumb.component';
import { NavigationBlocker } from '../../../../components/common/NavigationBlocker/NavigationBlocker';
import { NavigationGuardModal } from '../../../../components/common/NavigationGuardModal/NavigationGuardModal';
import { SystemAnnouncementFormMode } from '../../../../components/platform/settings/announcements/SystemAnnouncementForm/SystemAnnouncementForm.types';
import SystemAnnouncementFormLoader from '../../../../components/platform/settings/announcements/SystemAnnouncementFormLoader/SystemAnnouncementFormLoader';
import { ROUTES } from '../../../../constants/constants';
import { useIsAiMode } from '../../../../hooks/useAppMode';
import { usePersonalSpaceStore } from '../../../../hooks/usePersonalSpaceStore';
import { getSystemAnnouncementBreadcrumbs } from '../../../../utils/platform/systemAnnouncements.utils';

interface SystemAnnouncementFormPageProps {
  mode: SystemAnnouncementFormMode;
}

/** Add, edit or duplicate a system announcement, as its own settings page. */
const SystemAnnouncementFormPage = ({
  mode,
}: SystemAnnouncementFormPageProps) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const isAiMode = useIsAiMode();
  const { id } = useParams<{ id: string }>();
  const entity = t('label.announcement');
  const title =
    mode === 'edit'
      ? t('label.edit-entity', { entity })
      : t('label.add-entity', { entity });

  // The form holds this slot while it has unsaved edits. The settings modal
  // reads it for its own exits; this page has none of those, so it guards
  // every way off the page (breadcrumbs, sidebar, browser Back) instead.
  const hasUnsavedChanges = usePersonalSpaceStore(
    (state) => state.exitGuard !== null
  );
  // Cancel and Save leave on purpose: Cancel has already asked, Save has kept
  // the edits. Navigating straight from their handler would meet the blocker's
  // history patches, which only detach once it re-renders disabled.
  const [isLeaving, setIsLeaving] = useState(false);

  // An effect, not inline: NavigationBlocker is a child, so its effects have
  // detached the history patches by the time this runs.
  useEffect(() => {
    if (isLeaving) {
      navigate(ROUTES.SETTINGS_ANNOUNCEMENTS);
    }
  }, [isLeaving, navigate]);

  const backToList = () => setIsLeaving(true);

  return (
    <NavigationBlocker
      enabled={hasUnsavedChanges && !isLeaving}
      // Each time the form turns dirty again the blocker pushes another guard
      // entry, so the default history.go(-2) on a confirmed Back can land on
      // this page again.
      leaveTo={ROUTES.SETTINGS_ANNOUNCEMENTS}
      renderModal={({ isOpen, onLeave, onStay }) => (
        <NavigationGuardModal
          isOpen={isOpen}
          onLeave={onLeave}
          onStay={onStay}
        />
      )}>
      <PageLayout data-testid="system-announcement-form-page">
        <DocumentTitle title={title} />
        <PageLayout.PageHeader
          breadcrumb={
            <HeaderBreadcrumb
              noMargin
              className="tw:text-xs"
              items={getSystemAnnouncementBreadcrumbs(title)}
              showHome={false}
            />
          }
          subtitle={t('message.system-announcements-description')}
          title={title}
          variant={isAiMode ? 'gradient' : 'flat'}
        />
        <PageLayout.Content
          className={classNames('tw:flex tw:min-h-0 tw:flex-col', {
            'tw:pt-4': isAiMode,
          })}>
          <SystemAnnouncementFormLoader
            id={id}
            mode={mode}
            onCancel={backToList}
            onSaved={backToList}
          />
        </PageLayout.Content>
      </PageLayout>
    </NavigationBlocker>
  );
};

export default SystemAnnouncementFormPage;
