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
import type { SettingsNavigateOptions } from '../../../../../../utils/SettingsHistory.utils';

import {
  Autocomplete,
  Badge,
  Box,
  Button,
  ButtonUtility,
  Card,
  ConfirmPopover,
  Input,
  SelectItemType,
  Skeleton,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Edit01,
  RefreshCcw01,
  Trash01,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { isEmpty, toLower } from 'lodash';
import React, {
  FC,
  Key,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { TERM_ADMIN } from '../../../../../../constants/constants';
import { NO_PERMISSION_FOR_ACTION } from '../../../../../../constants/HelperTextUtil';
import { useLimitStore } from '../../../../../../context/LimitsProvider/useLimitsStore';
import { ResourceEntity } from '../../../../../../context/PermissionProvider/PermissionProvider.interface';
import { EntityType } from '../../../../../../enums/entity.enum';
import { Bot, ProviderType } from '../../../../../../generated/entity/bot';
import { Role } from '../../../../../../generated/entity/teams/role';
import { User } from '../../../../../../generated/entity/teams/user';
import { EntityReference } from '../../../../../../generated/entity/type';
import { Include } from '../../../../../../generated/type/include';
import { useAuth } from '../../../../../../hooks/authHooks';
import { useEntityPermissions } from '../../../../../../hooks/useEntityPermissions/useEntityPermissions';
import { useRoleSearch } from '../../../../../../hooks/useRoleSearch';
import { SearchPicker } from '../../../../../../hooks/useSearchPicker';
import {
  getBotByName,
  restoreBot,
  updateBotDetail,
} from '../../../../../../rest/botsAPI';
import {
  getAuthMechanismForBotUser,
  getUserByName,
  updateUserDetail,
} from '../../../../../../rest/userAPI';
import { getEntityName } from '../../../../../../utils/EntityNameUtils';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../../utils/ToastUtils';
import DeleteEntityPopover from '../../../../../common/DeleteWidget/DeleteEntityPopover';
import NoDataPlaceholder from '../../../../../common/EmptyPlaceholder/NoDataPlaceholder';
import RichTextEditor from '../../../../../common/RichTextEditor/RichTextEditor';
import { EditorContentRef } from '../../../../../common/RichTextEditor/RichTextEditor.interface';
import RichTextEditorPreviewerV1 from '../../../../../common/RichTextEditor/RichTextEditorPreviewerV1';
import type { BotsView } from './BotsPanel.types';
import BotTokenSection from './BotTokenSection';

/** Restore for a soft-deleted bot, delete otherwise. */
const BotHeaderAction: FC<{
  botData: Bot;
  canDelete: boolean;
  canRestore: boolean;
  afterDelete: () => Promise<void>;
  onRestore: () => Promise<boolean>;
}> = ({ botData, canDelete, canRestore, afterDelete, onRestore }) => {
  const { t } = useTranslation();

  if (botData.deleted) {
    return (
      <ConfirmPopover
        confirmText={t('label.restore')}
        data-testid="restore-bot-popover"
        description={t('message.restore-action-description', {
          entityType: getEntityName(botData),
        })}
        title={t('message.are-you-sure')}
        variant="primary"
        onConfirm={onRestore}>
        <Button
          color="secondary"
          data-testid="restore-bot-btn"
          iconLeading={RefreshCcw01}
          isDisabled={!canRestore}
          size="xs">
          {t('label.restore')}
        </Button>
      </ConfirmPopover>
    );
  }

  return (
    <DeleteEntityPopover
      afterDeleteAction={afterDelete}
      data-testid="delete-bot-popover"
      entityId={botData.id ?? ''}
      entityName={getEntityName(botData)}
      entityType={EntityType.BOT}>
      <ButtonUtility
        data-testid="delete-bot-btn"
        icon={Trash01}
        isDisabled={!canDelete}
        size="lg"
        tooltip={String(
          canDelete ? t('label.delete') : t(NO_PERMISSION_FOR_ACTION)
        )}
      />
    </DeleteEntityPopover>
  );
};

function useDetailHeaderInjection({
  botData,
  allowImpersonation,
  isRenaming,
  renameValue,
  isSavingRename,
  canEditAll,
  canDelete,
  handleSaveRename,
  setIsRenaming,
  setRenameValue,
  afterDelete,
  onRestore,
  onSetHeaderActions,
  onSetHeaderTitleInput,
  onSetHeaderTitleSuffix,
}: {
  botData: Bot | null;
  allowImpersonation?: boolean;
  isRenaming: boolean;
  renameValue: string;
  isSavingRename: boolean;
  canEditAll: boolean;
  canDelete: boolean;
  handleSaveRename: () => void;
  setIsRenaming: (v: boolean) => void;
  setRenameValue: (v: string) => void;
  afterDelete: () => Promise<void>;
  onRestore: () => Promise<boolean>;
  onSetHeaderActions?: (node: React.ReactNode) => void;
  onSetHeaderTitleInput?: (node: React.ReactNode) => void;
  onSetHeaderTitleSuffix?: (node: React.ReactNode) => void;
}) {
  const { t } = useTranslation();

  useEffect(() => {
    if (!botData) {
      return;
    }

    const titleInputNode: React.ReactNode = isRenaming ? (
      <Box align="center" direction="row" gap={2}>
        <Input
          aria-label={t('label.display-name')}
          className="tw:text-lg tw:font-bold"
          data-testid="rename-input"
          value={renameValue}
          onChange={setRenameValue}
        />
        <Button
          color="tertiary"
          isDisabled={isSavingRename}
          size="sm"
          onPress={() => {
            setIsRenaming(false);
            setRenameValue('');
          }}>
          {t('label.cancel')}
        </Button>
        <Button
          color="primary"
          isDisabled={!renameValue.trim()}
          isLoading={isSavingRename}
          size="sm"
          onPress={handleSaveRename}>
          {t('label.save')}
        </Button>
      </Box>
    ) : undefined;

    const renameButtonNode: React.ReactNode = isRenaming ? undefined : (
      <Box align="center" direction="row" gap={2}>
        {!botData.deleted && (
          <ButtonUtility
            data-testid="rename-bot-btn"
            icon={Edit01}
            isDisabled={!canEditAll}
            tooltip={String(
              canEditAll ? t('label.rename') : t(NO_PERMISSION_FOR_ACTION)
            )}
            onPress={() => {
              setRenameValue(botData?.displayName || botData?.name || '');
              setIsRenaming(true);
            }}
          />
        )}
        {allowImpersonation && (
          <Badge
            color="blue"
            data-testid="impersonation-enabled-badge"
            size="sm"
            tooltip={t('message.allow-impersonation-help')}
            type="color">
            {t('label.impersonation-enabled')}
          </Badge>
        )}
      </Box>
    );

    const deleteButtonNode: React.ReactNode =
      isRenaming || botData.provider === ProviderType.System ? undefined : (
        <BotHeaderAction
          afterDelete={afterDelete}
          botData={botData}
          canDelete={canDelete}
          canRestore={canEditAll}
          onRestore={onRestore}
        />
      );

    onSetHeaderTitleSuffix?.(renameButtonNode);
    onSetHeaderActions?.(deleteButtonNode);
    onSetHeaderTitleInput?.(titleInputNode);
  }, [
    allowImpersonation,
    botData,
    canDelete,
    canEditAll,
    handleSaveRename,
    isRenaming,
    isSavingRename,
    onSetHeaderActions,
    onSetHeaderTitleInput,
    onSetHeaderTitleSuffix,
    renameValue,
    afterDelete,
    onRestore,
    setIsRenaming,
    setRenameValue,
    t,
  ]);
}

interface BotDescriptionSectionProps {
  botData: Bot;
  canEditAll: boolean;
  isEditingDesc: boolean;
  isSavingDesc: boolean;
  descEditorRef: React.RefObject<EditorContentRef>;
  setIsEditingDesc: (v: boolean) => void;
  handleSaveDescription: () => void;
}

const BotDescriptionSection: FC<BotDescriptionSectionProps> = ({
  botData,
  canEditAll,
  isEditingDesc,
  isSavingDesc,
  descEditorRef,
  setIsEditingDesc,
  handleSaveDescription,
}) => {
  const { t } = useTranslation();

  return (
    <Card variant="muted">
      <Card.Content>
        <Box align="center" direction="row" justify="between">
          <Typography size="text-sm" weight="medium">
            {t('label.description')}
          </Typography>
          {canEditAll && !isEditingDesc && (
            <Button
              color="link-color"
              data-testid="edit-description-btn"
              size="sm"
              onPress={() => setIsEditingDesc(true)}>
              {t('label.edit')}
            </Button>
          )}
        </Box>

        {isEditingDesc ? (
          <Box
            className="tw:mt-2"
            data-testid="edit-description-modal"
            direction="col"
            gap={2}>
            <RichTextEditor
              className="new-form-style"
              initialValue={botData.description ?? ''}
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
          <Box className="tw:mt-1.5">
            {botData.description ? (
              <RichTextEditorPreviewerV1 markdown={botData.description} />
            ) : (
              <Typography className="tw:text-tertiary" size="text-sm">
                --
              </Typography>
            )}
          </Box>
        )}
      </Card.Content>
    </Card>
  );
};

interface BotRolesSectionProps {
  botUserData: User;
  isAdminUser: boolean;
  selectedRoleItems: SelectItemType[];
  roleItems: SelectItemType[];
  rolePicker: SearchPicker<Role>;
  isRolesEdit: boolean;
  setIsRolesEdit: (v: boolean) => void;
  onRoleInserted: (key: Key) => void;
  onRoleCleared: (key: Key) => void;
  handleRolesChange: () => void;
}

const BotRolesSection: FC<BotRolesSectionProps> = ({
  botUserData,
  isAdminUser,
  roleItems,
  selectedRoleItems,
  rolePicker,
  isRolesEdit,
  setIsRolesEdit,
  onRoleInserted,
  onRoleCleared,
  handleRolesChange,
}) => {
  const { t } = useTranslation();

  return (
    <>
      <Typography
        className="tw:text-secondary tw:tracking-wider tw:pt-4"
        size="text-sm"
        weight="medium">
        {t('label.access')}
      </Typography>
      <Card variant="muted">
        {/* Roles */}
        <div className="tw:p-4 tw:px-6 tw:border-b tw:border-subtle">
          <Box align="center" direction="row" justify="between">
            <Typography size="text-sm" weight="medium">
              {t('label.role-plural')}
            </Typography>
            {isAdminUser && !isRolesEdit && (
              <Button
                color="link-color"
                data-testid="edit-roles"
                size="sm"
                onPress={() => setIsRolesEdit(true)}>
                {t('label.edit-entity', {
                  entity: t('label.role-lowercase-plural'),
                })}
              </Button>
            )}
            {isRolesEdit && (
              <Box align="center" direction="row" gap={3}>
                <Button
                  color="secondary"
                  data-testid="cancel-roles"
                  size="sm"
                  onPress={() => setIsRolesEdit(false)}>
                  {t('label.cancel')}
                </Button>
                <Button
                  color="primary"
                  data-testid="save-roles"
                  size="sm"
                  onPress={handleRolesChange}>
                  {t('label.save')}
                </Button>
              </Box>
            )}
          </Box>
          {isRolesEdit ? (
            <Box className="tw:mt-2.5 tw:max-w-lg">
              <Autocomplete
                aria-label={t('label.role-plural')}
                data-testid="select-role"
                entityLabel={t('label.role-plural')}
                filterOption={() => true}
                isLoading={rolePicker.isFetching}
                items={roleItems}
                maxVisibleItems={5}
                placeholder={t('label.search-entity', {
                  entity: t('label.role-lowercase-plural'),
                })}
                selectedItems={selectedRoleItems}
                onFocus={rolePicker.onFocus}
                onItemCleared={onRoleCleared}
                onItemInserted={onRoleInserted}
                onSearchChange={rolePicker.onSearchChange}>
                {(item) => (
                  <Autocomplete.Item id={item.id} key={item.id}>
                    {item.label}
                  </Autocomplete.Item>
                )}
              </Autocomplete>
            </Box>
          ) : (
            <Box className="tw:mt-2.5 tw:flex-wrap" direction="row" gap={2}>
              {botUserData.isAdmin && (
                <Badge size="md" type="modern">
                  {t('label.admin-superuser')}
                </Badge>
              )}
              {botUserData.roles?.map((role) => (
                <Badge
                  key={role.id}
                  size="md"
                  tooltip={getEntityName(role)}
                  type="modern">
                  {getEntityName(role)}
                </Badge>
              ))}
              {!botUserData.isAdmin && isEmpty(botUserData.roles) && (
                <Typography className="tw:text-tertiary" size="text-sm">
                  {t('message.no-roles-assigned')}
                </Typography>
              )}
            </Box>
          )}
        </div>

        {/* Inherited Roles */}
        <div className="tw:p-4 tw:px-6">
          <Typography size="text-sm" weight="medium">
            {t('label.inherited-role-plural')}
          </Typography>
          <Box className="tw:mt-2.5 tw:flex-wrap tw:gap-1.5" direction="row">
            {isEmpty(botUserData.inheritedRoles) ? (
              <Typography className="tw:text-tertiary" size="text-sm">
                {t('message.no-inherited-roles-found')}
              </Typography>
            ) : (
              botUserData.inheritedRoles?.map((role) => (
                <Badge
                  color="gray"
                  key={role.id}
                  size="sm"
                  tooltip={getEntityName(role)}
                  type="pill-color">
                  {getEntityName(role)}
                </Badge>
              ))
            )}
          </Box>
        </div>
      </Card>
    </>
  );
};

interface BotDetailPanelProps {
  fqn: string;
  onNavigate: (view: BotsView, options?: SettingsNavigateOptions) => void;
  onNameChange?: (fqn: string, name: string) => void;
  onSetHeaderActions?: (actions: React.ReactNode) => void;
  onSetHeaderTitleInput?: (titleInput: React.ReactNode) => void;
  onSetHeaderTitleSuffix?: (titleSuffix: React.ReactNode) => void;
}

const BotDetailPanel: FC<BotDetailPanelProps> = ({
  fqn,
  onNavigate,
  onNameChange,
  onSetHeaderActions,
  onSetHeaderTitleInput,
  onSetHeaderTitleSuffix,
}) => {
  const { t } = useTranslation();
  const { isAdminUser } = useAuth();
  const { getResourceLimit } = useLimitStore();

  const [botData, setBotData] = useState<Bot | null>(null);
  const [botUserData, setBotUserData] = useState<User | null>(null);
  const [isLoading, setIsLoading] = useState(true);

  const [isEditingDesc, setIsEditingDesc] = useState(false);
  const [isSavingDesc, setIsSavingDesc] = useState(false);
  const descEditorRef = useRef<EditorContentRef>(null);

  const [isRenaming, setIsRenaming] = useState(false);
  const [renameValue, setRenameValue] = useState('');
  const [isSavingRename, setIsSavingRename] = useState(false);
  const [savedName, setSavedName] = useState<string>();

  useEffect(() => {
    if (botData) {
      // A refresh can still return the old display name after a successful rename.
      const name =
        savedName ?? (botData.displayName?.trim() || botData.name || fqn);
      onNameChange?.(fqn, name);
    }
  }, [botData, fqn, onNameChange, savedName]);

  const [selectedRoles, setSelectedRoles] = useState<string[]>([]);
  // The roles behind the selection, so chips and the save payload keep their
  // names after a search replaces the options; bounded by the selection.
  const [pickedRoles, setPickedRoles] = useState<EntityReference[]>([]);
  const [isRolesEdit, setIsRolesEdit] = useState(false);
  const rolePicker = useRoleSearch(true);

  const { canEditAll, canDelete } = useEntityPermissions(
    ResourceEntity.BOT,
    fqn
  );

  const fetchData = useCallback(async () => {
    setIsLoading(true);
    try {
      // Include.All so a soft-deleted bot opened from "Show deleted" can load and be restored.
      const bot = await getBotByName(fqn, {
        fields: 'displayName,description',
        include: Include.All,
      });
      const userFqn =
        bot.botUser?.fullyQualifiedName ?? bot.botUser?.name ?? '';
      const [user, authMechanism] = await Promise.all([
        getUserByName(userFqn, {
          fields: 'roles,inheritedRoles',
          include: Include.All,
        }),
        getAuthMechanismForBotUser(bot.botUser?.id ?? '').catch(
          () => undefined
        ),
      ]);
      setBotData(bot);
      setBotUserData({
        ...user,
        authenticationMechanism: authMechanism,
      });

      const defaultRoles = [...(user.roles?.map((role) => role.id) || [])];
      if (user.isAdmin) {
        defaultRoles.push(toLower(TERM_ADMIN));
      }
      setSelectedRoles(defaultRoles);
      setPickedRoles(user.roles ?? []);
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsLoading(false);
    }
  }, [fqn]);

  useEffect(() => {
    fetchData();
  }, [fetchData]);

  const handleRoleInserted = useCallback(
    (key: Key) => {
      const role = rolePicker.options.find((r) => r.id === key);
      // No role for the Admin item, which is not a role but must still be selectable.
      if (role) {
        setPickedRoles((prev) => [
          ...prev.filter((r) => r.id !== role.id),
          {
            id: role.id,
            type: EntityType.ROLE,
            name: role.name,
            displayName: role.displayName,
          },
        ]);
      }
      setSelectedRoles((prev) =>
        prev.includes(String(key)) ? prev : [...prev, String(key)]
      );
    },
    [rolePicker.options]
  );

  const handleRoleCleared = useCallback((key: Key) => {
    setPickedRoles((prev) => prev.filter((r) => r.id !== key));
    setSelectedRoles((prev) => prev.filter((id) => id !== String(key)));
  }, []);

  const handleSaveDescription = useCallback(async () => {
    if (!botData || !descEditorRef.current) {
      return;
    }

    const newDesc = descEditorRef.current.getEditorContent();
    const updated = { ...botData, description: newDesc };

    setIsSavingDesc(true);
    try {
      await updateBotDetail(botData.id, compare(botData, updated));
      setIsEditingDesc(false);
      await fetchData();
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsSavingDesc(false);
    }
  }, [botData, fetchData]);

  const handleSaveRename = useCallback(async () => {
    if (!botData || !renameValue.trim()) {
      return;
    }

    const updated = { ...botData, displayName: renameValue.trim() };

    setIsSavingRename(true);
    try {
      await updateBotDetail(botData.id, compare(botData, updated));
      setIsRenaming(false);
      setSavedName(updated.displayName);
      await fetchData();
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsSavingRename(false);
    }
  }, [botData, renameValue, fetchData]);

  const handleTokenUpdate = useCallback(async () => {
    if (!botUserData) {
      return;
    }

    const [user, authMechanism] = await Promise.all([
      getUserByName(botUserData.fullyQualifiedName ?? botUserData.name ?? '', {
        fields: 'roles,inheritedRoles',
      }),
      getAuthMechanismForBotUser(botUserData.id).catch(() => undefined),
    ]);
    setBotUserData({ ...user, authenticationMechanism: authMechanism });
  }, [botUserData]);

  const handleDeleteAction = useCallback(async () => {
    await getResourceLimit('bot', true, true);
    onNavigate({ type: 'list' }, { replace: true });
  }, [onNavigate, getResourceLimit]);

  const handleRestore = useCallback(async () => {
    if (!botData) {
      return false;
    }
    try {
      await restoreBot(botData.id);
      showSuccessToast(
        t('message.entity-restored-success', { entity: t('label.bot') })
      );
      await fetchData();

      return true;
    } catch (error) {
      showErrorToast(error as AxiosError);

      return false;
    }
  }, [botData, fetchData, t]);

  const handleUpdateUserDetails = useCallback(
    async (data: Partial<User>) => {
      if (!botUserData) {
        return;
      }

      const updated = { ...botUserData, ...data };

      try {
        await updateUserDetail(botUserData.id, compare(botUserData, updated));
        await fetchData();
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [botUserData, fetchData]
  );

  const handleRolesChange = useCallback(() => {
    const updatedRoles = selectedRoles.filter(
      (roleId) => roleId !== toLower(TERM_ADMIN)
    );
    const isAdmin = selectedRoles.includes(toLower(TERM_ADMIN));

    handleUpdateUserDetails({
      roles: updatedRoles.map((roleId) => {
        const role = pickedRoles.find((r) => r.id === roleId);

        return { id: roleId, type: 'role', name: role?.name ?? '' };
      }),
      isAdmin,
    });
    setIsRolesEdit(false);
  }, [selectedRoles, pickedRoles, handleUpdateUserDetails]);

  const roleItems = useMemo<SelectItemType[]>(() => {
    const items = rolePicker.options.map((role) => ({
      id: role.id,
      label: getEntityName(role),
    }));

    if (botUserData && !botUserData.isAdmin) {
      items.push({
        id: toLower(TERM_ADMIN),
        label: t('label.admin-superuser'),
      });
    }

    return items;
  }, [rolePicker.options, botUserData, t]);

  const selectedRoleItems = useMemo<SelectItemType[]>(
    () =>
      selectedRoles.map((id) => {
        const role = pickedRoles.find((r) => r.id === id);
        const fallbackLabel =
          id === toLower(TERM_ADMIN) ? t('label.admin-superuser') : id;

        return { id, label: role ? getEntityName(role) : fallbackLabel };
      }),
    [selectedRoles, pickedRoles, t]
  );

  useDetailHeaderInjection({
    botData,
    allowImpersonation: botUserData?.allowImpersonation,
    isRenaming,
    renameValue,
    isSavingRename,
    canEditAll,
    canDelete,
    handleSaveRename,
    setIsRenaming,
    setRenameValue,
    afterDelete: handleDeleteAction,
    onRestore: handleRestore,
    onSetHeaderActions,
    onSetHeaderTitleInput,
    onSetHeaderTitleSuffix,
  });

  if (isLoading) {
    return (
      <Box className="tw:px-8 tw:pb-8" direction="col" gap={4}>
        <Skeleton className="tw:h-6 tw:w-40" />
        <Skeleton className="tw:h-20 tw:w-full" />
        <Skeleton className="tw:h-40 tw:w-full" />
      </Box>
    );
  }

  if (!botData || !botUserData) {
    return (
      <div className="tw:relative tw:h-full tw:mx-8">
        <NoDataPlaceholder
          title={t('label.no-entity-found', {
            entity: t('label.bot'),
          })}
        />
      </div>
    );
  }

  // A soft-deleted bot (opened via Include.All) is read-only until restored.
  const canEditBot = canEditAll && !botData.deleted;

  return (
    <Box
      className="tw:px-8 tw:pb-8"
      data-testid="bot-detail-container"
      direction="col"
      gap={4}>
      <BotDescriptionSection
        botData={botData}
        canEditAll={canEditBot}
        descEditorRef={descEditorRef}
        handleSaveDescription={handleSaveDescription}
        isEditingDesc={isEditingDesc}
        isSavingDesc={isSavingDesc}
        setIsEditingDesc={setIsEditingDesc}
      />

      {/* Token */}
      <BotTokenSection
        botUserData={botUserData}
        isDisabled={Boolean(botData.deleted)}
        onTokenUpdate={handleTokenUpdate}
      />

      <BotRolesSection
        botUserData={botUserData}
        handleRolesChange={handleRolesChange}
        isAdminUser={Boolean(isAdminUser) && !botData.deleted}
        isRolesEdit={isRolesEdit}
        roleItems={roleItems}
        rolePicker={rolePicker}
        selectedRoleItems={selectedRoleItems}
        setIsRolesEdit={setIsRolesEdit}
        onRoleCleared={handleRoleCleared}
        onRoleInserted={handleRoleInserted}
      />
    </Box>
  );
};

export default BotDetailPanel;
