/*
 *  Copyright 2023 Collate.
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

import { Card, Tooltip, Typography } from '@openmetadata/ui-core-components';
import { Trash01 } from '@openmetadata/ui-core-components/icons';

import { AxiosError } from 'axios';
import classNames from 'classnames';

import { noop } from 'lodash';
import { FC, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { USER_DEFAULT_AUTHENTICATION_MECHANISM } from '../../../../constants/User.constants';
import { PersonalAccessToken } from '../../../../generated/auth/personalAccessToken';
import {
  AuthenticationMechanism,
  AuthType,
  JWTTokenExpiry,
} from '../../../../generated/entity/teams/user';
import {
  createUserWithPut,
  generateUserToken,
  getAuthMechanismForBotUser,
  getUserAccessToken,
  revokeAccessToken,
  updateUserAccessToken,
} from '../../../../rest/userAPI';
import { showErrorToast } from '../../../../utils/ToastUtils';
import Loader from '../../../common/Loader/Loader';
import ConfirmationModal from '../../../Modals/ConfirmationModal/ConfirmationModal';
import AuthMechanism from '../../Bot/BotDetails/AuthMechanism';
import AuthMechanismForm from '../../Bot/BotDetails/AuthMechanismForm';
import { MockProps } from './AccessTokenCard.interfaces';

interface AccessTokenRevokeModalProps {
  isSCIMBot: boolean;
  confirmMessage: string;
  isTokenRemoving: boolean;
  isModalOpen: boolean;
  disabled: boolean;
  onCancel: () => void;
  onConfirm: () => void;
}

const AccessTokenRevokeModal = ({
  isSCIMBot,
  confirmMessage,
  isTokenRemoving,
  isModalOpen,
  disabled,
  onCancel,
  onConfirm,
}: AccessTokenRevokeModalProps) => {
  const { t } = useTranslation();

  return (
    <ConfirmationModal
      bodyText={
        isSCIMBot ? (
          <div className="scim-token-delete-modal">
            <div className="scim-modal-header  mb-4">
              <span className="scim-modal-icon">
                <Trash01 size={22} />
              </span>
            </div>
            <div className="flex flex-col gap-2">
              <Typography className="scim-modal-delete-title text-md">
                {t('message.delete-scim-token')}
              </Typography>
              <Typography className="scim-modal-delete-desc text-sm">
                {t('message.are-you-sure-to-delete-scim-token')}
              </Typography>
            </div>
          </div>
        ) : (
          confirmMessage
        )
      }
      cancelButtonCss={isSCIMBot ? 'scim-modal-cancel-button' : ''}
      cancelText={t('label.cancel')}
      className={isSCIMBot ? 'scim-modal-delete' : ''}
      confirmButtonCss={isSCIMBot ? 'scim-modal-delete-button' : ''}
      confirmText={isSCIMBot ? t('label.delete') : t('label.confirm')}
      footerClassName={isSCIMBot ? 'scim-modal-footer' : ''}
      header={isSCIMBot ? '' : t('message.are-you-sure')}
      isLoading={isTokenRemoving}
      visible={isModalOpen}
      onCancel={onCancel}
      onConfirm={disabled ? noop : onConfirm}
    />
  );
};

const AccessTokenCard: FC<MockProps> = ({
  isBot,
  botData,
  botUserData,
  revokeTokenHandlerBot,
  disabled = false,
  isSCIMBot = false,
}: MockProps) => {
  const [isUpdating, setIsUpdating] = useState<boolean>(false);
  const [isLoading, setIsLoading] = useState<boolean>(false);
  const [isTokenRemoving, setIsTokenRemoving] = useState<boolean>(false);
  const [isModalOpen, setIsModalOpen] = useState<boolean>(false);
  const [isAuthMechanismEdit, setIsAuthMechanismEdit] =
    useState<boolean>(false);
  const [authenticationMechanism, setAuthenticationMechanism] =
    useState<PersonalAccessToken>(
      USER_DEFAULT_AUTHENTICATION_MECHANISM as PersonalAccessToken
    );
  const { t } = useTranslation();
  const [authenticationMechanismBot, setAuthenticationMechanismBot] =
    useState<AuthenticationMechanism>({
      authType: AuthType.Jwt,
    } as AuthenticationMechanism);
  const [isDataLoaded, setIsDataLoaded] = useState<boolean>(false);

  const handleAuthMechanismEdit = () => setIsAuthMechanismEdit(true);

  const fetchAuthMechanismForUser = async () => {
    try {
      const response = await getUserAccessToken();
      if (response.length) {
        setAuthenticationMechanism(response[0]);
      }
      setIsDataLoaded(true);
    } catch (error) {
      showErrorToast(error as AxiosError);
      setIsDataLoaded(true);
    }
  };

  const fetchAuthMechanismForBot = async () => {
    try {
      setIsLoading(true);
      if (botUserData) {
        const response = await getAuthMechanismForBotUser(botUserData.id);
        setAuthenticationMechanismBot(response);
      }
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsLoading(false);
      setIsDataLoaded(true);
    }
  };

  const handleAuthMechanismUpdateForBot = async (
    updatedAuthMechanism: AuthenticationMechanism
  ) => {
    setIsUpdating(true);
    if (botUserData && botData) {
      try {
        // Use the new generateToken API for bot token generation
        if (updatedAuthMechanism.authType === AuthType.Jwt) {
          await generateUserToken({
            id: botUserData.id,
            JWTTokenExpiry:
              updatedAuthMechanism.config?.JWTTokenExpiry ??
              JWTTokenExpiry.Unlimited,
          });
          await fetchAuthMechanismForBot();
        } else {
          // Fallback to createUserWithPut for non-JWT auth mechanisms (e.g., SSO)
          const {
            isAdmin,
            timezone,
            name,
            description,
            displayName,
            profile,
            email,
            isBot,
          } = botUserData;

          const response = await createUserWithPut({
            isAdmin,
            timezone,
            name,
            description,
            displayName,
            profile,
            email,
            isBot,
            authenticationMechanism: {
              ...botUserData.authenticationMechanism,
              authType: updatedAuthMechanism.authType,
              config: {
                ssoServiceType: updatedAuthMechanism.config?.ssoServiceType,
                authConfig: updatedAuthMechanism.config?.authConfig,
              },
            },
            botName: botData.name,
          });

          if (response) {
            fetchAuthMechanismForBot();
          }
        }
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsUpdating(false);
        setIsAuthMechanismEdit(false);
      }
    }
  };

  const handleAuthMechanismUpdate = async (data: AuthenticationMechanism) => {
    if (data.config) {
      setIsUpdating(true);
      try {
        const response = await updateUserAccessToken({
          JWTTokenExpiry: data.config.JWTTokenExpiry,
          tokenName: 'test',
        });
        setAuthenticationMechanism(response);
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsUpdating(false);
        setIsAuthMechanismEdit(false);
      }
    }
  };

  const revokeTokenHandler = async () => {
    try {
      const response = await revokeAccessToken('removeAll=true');
      setAuthenticationMechanism(
        response?.[0] ?? USER_DEFAULT_AUTHENTICATION_MECHANISM
      );
    } catch (err) {
      showErrorToast(err as AxiosError);
    }
  };

  useEffect(() => {
    if (!isBot) {
      fetchAuthMechanismForUser();
    }
  }, []);

  useEffect(() => {
    if (botUserData && botUserData.id && !disabled) {
      fetchAuthMechanismForBot();
    }
  }, [botUserData, disabled]);

  const authenticationMechanismData = useMemo(() => {
    return isBot ? authenticationMechanismBot : authenticationMechanism;
  }, [isBot, authenticationMechanismBot, authenticationMechanism]);

  const onSave = useMemo(() => {
    return isBot ? handleAuthMechanismUpdateForBot : handleAuthMechanismUpdate;
  }, [isBot, handleAuthMechanismUpdateForBot, handleAuthMechanismUpdateForBot]);

  const tokenRevoke = useCallback(() => {
    return isBot ? revokeTokenHandlerBot?.() : revokeTokenHandler();
  }, [isBot, revokeTokenHandlerBot, revokeTokenHandler]);

  const confirmMessage = useMemo(() => {
    return isBot
      ? t('message.are-you-sure-to-revoke-access')
      : t('message.are-you-sure-to-revoke-access-personal-access');
  }, [isBot]);

  const handleTokenRevoke = async () => {
    setIsTokenRemoving(true);
    await tokenRevoke();
    setIsTokenRemoving(false);
    handleAuthMechanismEdit();
    setIsModalOpen(false);
  };

  const hasJWTToken = useMemo(() => {
    return (
      authenticationMechanismData &&
      'config' in authenticationMechanismData &&
      authenticationMechanismData.config?.JWTToken
    );
  }, [authenticationMechanismData]);

  const renderAuthComponent = () => {
    if (isAuthMechanismEdit || (isSCIMBot && !hasJWTToken)) {
      return (
        <AuthMechanismForm
          authenticationMechanism={authenticationMechanismData}
          isBot={isBot}
          isSCIMBot={isSCIMBot}
          isUpdating={isUpdating}
          onCancel={() => setIsAuthMechanismEdit(false)}
          onSave={onSave}
        />
      );
    }

    return (
      <AuthMechanism
        hasPermission
        authenticationMechanism={authenticationMechanismData}
        botData={botData}
        isBot={isBot}
        isSCIMBot={isSCIMBot}
        onEdit={handleAuthMechanismEdit}
        onTokenRevoke={disabled ? noop : () => setIsModalOpen(true)}
      />
    );
  };

  const tokenCard = (
    <Card
      className={classNames(
        'access-token-card',
        isBot ? 'mt-2' : '',
        {
          'disabled tw:select-none tw:cursor-not-allowed tw:opacity-50 tw:*:pointer-events-none':
            disabled,
        },
        isSCIMBot && 'scim-token-card'
      )}
      data-testid="center-panel">
      <Card.Content>
        {!isDataLoaded ? <Loader /> : renderAuthComponent()}
        <AccessTokenRevokeModal
          confirmMessage={confirmMessage}
          disabled={disabled}
          isModalOpen={isModalOpen}
          isSCIMBot={isSCIMBot}
          isTokenRemoving={isTokenRemoving}
          onCancel={() => setIsModalOpen(false)}
          onConfirm={handleTokenRevoke}
        />
      </Card.Content>
    </Card>
  );

  if (isLoading) {
    return <Loader />;
  }

  if (disabled) {
    return (
      <Tooltip
        arrow
        excludeTriggerFromTabOrder
        title="Upgrade to use this feature"
        triggerClassName="tw:inline-flex">
        {tokenCard}
      </Tooltip>
    );
  }

  return tokenCard;
};

export default AccessTokenCard;
