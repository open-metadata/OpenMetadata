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
  BadgeWithIcon,
  Box,
  Typography,
} from '@openmetadata/ui-core-components';
import { Check } from '@openmetadata/ui-core-components/icons';
import React, { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import ProfilePicture from '../../../../components/common/ProfilePicture/ProfilePicture';
import { User } from '../../../../generated/entity/teams/user';
import { useAuth } from '../../../../hooks/authHooks';
import { useProfileCopy } from '../../../../hooks/discovery/personal-space/useUserProfile';
import { useApplicationStore } from '../../../../hooks/useApplicationStore';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { EXTENSION_POINTS } from '../../../../utils/extensionPoints';
import type {
  ProfileSecurityRowContribution,
  ProfileSecurityRowProps,
} from '../../../../utils/ExtensionPointTypes';
import { getVisibleEmail } from '../../../../utils/UsersPureUtils';
import { useApplicationsProvider } from '../../../Settings/Applications/ApplicationsProvider/ApplicationsProvider';
import ChangePasswordRow from './components/ChangePasswordRow';
import ChipBadgeList from './components/ChipBadgeList';
import DefaultPersonaRow from './components/DefaultPersonaRow';
import DomainsRow from './components/DomainsRow';
import PersonaRow from './components/PersonaRow';
import PreferredNameRow from './components/PreferredNameRow';
import RowSkeleton from './components/RowSkeleton';
import SettingsSection, { ReadOnlyRow } from './components/SettingsSection';
import UserDescriptionRow from './components/UserDescriptionRow';
import UserCustomPropertiesSection from './customProperties/UserCustomPropertiesSection';
import {
  canUserChangePassword,
  getApplicableSecurityRows,
} from './ProfileDetailsPanel.utils';

interface ProfileDetailsPanelProps {
  userData: User;
  isProfileLoading: boolean;
  updateUserDetails: (data: Partial<User>, key: keyof User) => Promise<boolean>;
  /** Only your own Profile tab lists custom properties; the user detail has a tab. */
  showCustomProperties?: boolean;
  /**
   * EditAll on the viewed user (already false for a deleted one). Omitted on
   * your own Profile, where each row falls back to its own admin/self rule.
   */
  canEditAll?: boolean;
}

/**
 * The "Verified" pill on the email row. Shown only when the viewer can see the
 * (unmasked) email AND the backend confirms the address via `isEmailVerified`,
 * so the UI never vouches for a verification state the server did not grant.
 */
const VerifiedEmailBadge = ({
  visibleEmail,
  isVerified,
}: {
  visibleEmail?: string;
  isVerified?: boolean;
}) => {
  const { t } = useTranslation();

  if (!visibleEmail || !isVerified) {
    return null;
  }

  return (
    <BadgeWithIcon
      color="success"
      iconLeading={Check}
      size="xs"
      type="pill-color">
      {t('label.verified-status')}
    </BadgeWithIcon>
  );
};

/**
 * The SECURITY section: Change Password when the credential is OpenMetadata's,
 * then any rows a downstream build contributes. Hidden when neither applies.
 */
const SecuritySection = ({
  canChangePassword,
  rows,
  rowProps,
}: {
  canChangePassword: boolean;
  rows: ProfileSecurityRowContribution[];
  rowProps: ProfileSecurityRowProps;
}) => {
  const { t } = useTranslation();

  if (!canChangePassword && rows.length === 0) {
    return null;
  }

  return (
    <SettingsSection
      testId="profile-section-security"
      title={t('label.security')}>
      {canChangePassword && (
        <ChangePasswordRow
          isSelf={rowProps.isSelf}
          username={rowProps.user.name}
        />
      )}
      {rows.map(({ key, component: SecurityRow }) => (
        <SecurityRow key={key} {...rowProps} />
      ))}
    </SettingsSection>
  );
};

/**
 * Content for the `profile` nav item: a PROFILE section (photo, preferred name,
 * email) and an IDENTITY & ACCESS section (persona, inherited personas, default
 * persona, domains, teams, roles, inherited roles). Editing is
 * permission-guarded per row.
 */
const ProfileDetailsPanel: React.FC<ProfileDetailsPanelProps> = ({
  userData,
  isProfileLoading,
  updateUserDetails,
  showCustomProperties,
  canEditAll,
}) => {
  const { t } = useTranslation();
  const copy = useProfileCopy(userData);
  const { isAdminUser } = useAuth();
  const { currentUser, authConfig } = useApplicationStore();
  const displayName = getEntityName(userData);
  const isSelf = currentUser?.name === userData.name;
  // You edit your own name and description; anyone else needs EditAll on you.
  const canEditSelfFields =
    Boolean(canEditAll) || (isSelf && !userData.deleted);
  const canChangePassword = canUserChangePassword({
    provider: authConfig?.provider,
    isSelf,
    isAdmin: isAdminUser,
    isDeleted: userData.deleted,
    isBot: userData.isBot,
  });
  const visibleEmail = getVisibleEmail(userData.email);
  const { getContributions } = useApplicationsProvider();
  const securityRowProps = useMemo<ProfileSecurityRowProps>(
    () => ({ user: userData, isSelf, authConfig }),
    [userData, isSelf, authConfig]
  );
  const securityRows = useMemo(
    () =>
      getApplicableSecurityRows(
        getContributions<ProfileSecurityRowContribution>(
          EXTENSION_POINTS.PROFILE_SECURITY_ROWS
        ),
        securityRowProps
      ),
    [getContributions, securityRowProps]
  );

  return (
    <Box data-testid="profile-details-panel" direction="col" gap={6}>
      <SettingsSection
        testId="profile-section-profile"
        title={t('label.profile')}>
        <ReadOnlyRow
          description={copy(
            'message.photo-description',
            'message.photo-description-of-user'
          )}
          title={t('label.photo')}>
          <ProfilePicture
            displayName={displayName}
            name={userData.name}
            width="42"
          />
        </ReadOnlyRow>

        <PreferredNameRow
          canEdit={canEditSelfFields}
          description={copy(
            'message.preferred-name-description',
            'message.preferred-name-description-of-user'
          )}
          updateUserDetails={updateUserDetails}
          userData={userData}
        />

        <UserDescriptionRow
          canEdit={canEditSelfFields}
          updateUserDetails={updateUserDetails}
          userData={userData}
        />

        <ReadOnlyRow
          description={t('message.email-description')}
          title={t('label.email')}>
          <Box gap={2}>
            <Typography
              className="tw:text-primary"
              size="text-sm"
              weight="regular">
              {visibleEmail}
            </Typography>
            <VerifiedEmailBadge
              isVerified={userData.isEmailVerified}
              visibleEmail={visibleEmail}
            />
          </Box>
        </ReadOnlyRow>
      </SettingsSection>

      <SecuritySection
        canChangePassword={canChangePassword}
        rowProps={securityRowProps}
        rows={securityRows}
      />

      <SettingsSection
        testId="profile-section-identity"
        title={t('label.identity-and-access')}>
        {/* No canEdit override: the server lets only admins change a user's
            personas (ADR:2026-11-03-only-admins-assign-personas), which is the
            row's own default. */}
        {isProfileLoading ? (
          <RowSkeleton />
        ) : (
          <PersonaRow
            updateUserDetails={updateUserDetails}
            userData={userData}
          />
        )}
        {isProfileLoading ? (
          <RowSkeleton />
        ) : (
          <ReadOnlyRow
            description={copy(
              'message.inherited-persona-description',
              'message.inherited-persona-description-of-user'
            )}
            testId="inherited-personas"
            title={t('label.inherited-entity', {
              entity: t('label.persona-plural'),
            })}>
            <ChipBadgeList
              color="gray"
              noDataPlaceholder={t('label.no-entity', {
                entity: t('label.persona-plural'),
              })}
              values={userData.inheritedPersonas ?? []}
            />
          </ReadOnlyRow>
        )}
        {isProfileLoading ? (
          <RowSkeleton />
        ) : (
          <DefaultPersonaRow
            updateUserDetails={updateUserDetails}
            userData={userData}
          />
        )}
        {/* No canEdit override: the server lets only admins change a user's
            domains (ADR:2026-10-21-only-admins-change-a-users-domains), which is
            the row's own default. */}
        {isProfileLoading ? (
          <RowSkeleton chips={1} />
        ) : (
          <DomainsRow
            updateUserDetails={updateUserDetails}
            userData={userData}
          />
        )}
      </SettingsSection>

      {/* Until the full profile lands userData lacks `extension`, and a save
          would replace every other value. */}
      {showCustomProperties && !isProfileLoading && (
        <UserCustomPropertiesSection
          user={userData}
          onUpdate={updateUserDetails}
        />
      )}
    </Box>
  );
};

export default ProfileDetailsPanel;
