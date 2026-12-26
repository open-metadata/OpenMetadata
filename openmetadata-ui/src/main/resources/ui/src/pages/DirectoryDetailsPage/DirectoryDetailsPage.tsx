/*
 *  Copyright 2025 Collate.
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

import { AxiosError } from 'axios';
import { isUndefined, omitBy, toString } from 'lodash';
import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { withActivityFeed } from '../../components/AppRouter/withActivityFeed';
import NoDataPlaceholder from '../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import PermissionPlaceholder from '../../components/common/EmptyPlaceholder/PermissionPlaceholder';
import { DataAssetWithDomains } from '../../components/DataAssets/DataAssetsHeader/DataAssetsHeader.interface';
import DirectoryDetails from '../../components/DriveService/Directory/DirectoryDetails';
import EntityDetailsPageSkeleton from '../../components/Entity/EntityDetailsPageSkeleton/EntityDetailsPageSkeleton';
import { ROUTES } from '../../constants/constants';
import { ClientErrors } from '../../enums/Axios.enum';
import { EntityType, TabSpecificField } from '../../enums/entity.enum';
import { ResourceEntity } from '../../enums/permissions.enum';
import { Directory } from '../../generated/entity/data/directory';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import { useEntityPermissions } from '../../hooks/useEntityPermissions/useEntityPermissions';
import { useFqn } from '../../hooks/useFqn';
import { useSub } from '../../hooks/usePubSub';
import { QueryVote } from '../../interface/entity/vote.interface';
import {
  addDriveAssetFollower,
  getDriveAssetByFqn,
  patchDriveAssetDetails,
  removeDriveAssetFollower,
  updateDriveAssetVotes,
} from '../../rest/driveAPI';
import { defaultFields } from '../../utils/DirectoryDetailsUtils';
import { getEntityMissingError } from '../../utils/EntityDisplayPureUtils';
import { getEntityName } from '../../utils/EntityNameUtils';
import { compareGuardingTags } from '../../utils/EntityUpdateUtils';
import { addToRecentViewed } from '../../utils/RecentActivityUtils';
import { getVersionPath } from '../../utils/RouterUtils';
import { showErrorToast } from '../../utils/ToastUtils';

const DirectoryDetailsPage = () => {
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();
  const USERId = currentUser?.id ?? '';
  const navigate = useNavigate();

  const { fqn: directoryFQN } = useFqn();
  const [directoryDetails, setDirectoryDetails] = useState<Directory>(
    {} as Directory
  );
  // Entity-fetch loading only now — permission-fetch loading comes from the hook below.
  // Combined at the render gate as `isPermissionsLoading || (canViewBasic &&
  // isEntityLoading)` — see SpreadsheetDetailsPage.tsx's analogous comment for why the
  // `canViewBasic` guard matters (a denied-view render must not get stuck on the loader
  // forever, since fetchDirectoryDetails — the only thing that ever flips this flag false —
  // is never called at all when view permission is denied).
  const [isEntityLoading, setEntityLoading] = useState<boolean>(true);
  const [isError, setIsError] = useState(false);

  // Single useEntityPermissions call — no genuine cycle: this page never derives a
  // `deleted`-gated canEdit* flag of its own. DirectoryDetails (the child) owns the raw
  // directoryPermissions prop and derives its own edit-tier flags against its own `deleted`
  // (sourced from directoryDetails.deleted) — see TopicDetailsPage.component.tsx's
  // analogous comment.
  const {
    permissions: directoryPermissions, // DirectoryDetails consumes the raw OperationPermission prop
    isLoading: isPermissionsLoading,
    error: permissionsError,
    canViewBasic,
  } = useEntityPermissions(ResourceEntity.DIRECTORY, directoryFQN);

  const { id: directoryId, version: currentVersion } = directoryDetails;

  const saveUpdatedDirectoryData = (updatedData: Directory) => {
    const jsonPatch = compareGuardingTags(
      omitBy(directoryDetails, isUndefined),
      updatedData
    );

    return patchDriveAssetDetails<Directory>(
      directoryId,
      jsonPatch,
      EntityType.DIRECTORY
    );
  };

  const onDirectoryUpdate = async (
    updatedData: Directory,
    key?: keyof Directory
  ) => {
    try {
      const res = await saveUpdatedDirectoryData(updatedData);

      setDirectoryDetails((previous) => {
        return {
          ...previous,
          ...res,
          ...(key && { [key]: res[key] }),
        };
      });
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const fetchDirectoryDetails = async (directoryFQN: string) => {
    setEntityLoading(true);
    try {
      const res = await getDriveAssetByFqn<Directory>(
        directoryFQN,
        EntityType.DIRECTORY,
        defaultFields
      );
      const { id, fullyQualifiedName, serviceType } = res;

      setDirectoryDetails(res);

      addToRecentViewed({
        displayName: getEntityName(res),
        entityType: EntityType.DIRECTORY,
        fqn: fullyQualifiedName ?? '',
        serviceType: serviceType,
        timestamp: 0,
        id: id,
      });
    } catch (error) {
      if ((error as AxiosError).response?.status === 404) {
        setIsError(true);
      } else if (
        (error as AxiosError)?.response?.status === ClientErrors.FORBIDDEN
      ) {
        navigate(ROUTES.FORBIDDEN, { replace: true });
      } else {
        showErrorToast(
          error as AxiosError,
          t('server.entity-details-fetch-error', {
            entityType: t('label.directory'),
            entityName: directoryFQN,
          })
        );
      }
    } finally {
      setEntityLoading(false);
    }
  };

  const followDirectory = async () => {
    try {
      const res = await addDriveAssetFollower(
        directoryId,
        USERId,
        EntityType.DIRECTORY
      );
      const newValue = res.changeDescription?.fieldsAdded?.[0]?.newValue ?? [];
      setDirectoryDetails((prev) => ({
        ...prev,
        followers: [...(prev?.followers ?? []), ...newValue],
      }));
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.entity-follow-error', {
          entity: getEntityName(directoryDetails),
        })
      );
    }
  };

  const unFollowDirectory = async () => {
    try {
      const res = await removeDriveAssetFollower(
        directoryId,
        USERId,
        EntityType.DIRECTORY
      );
      const { oldValue } = res.changeDescription.fieldsDeleted[0];
      setDirectoryDetails((prev) => ({
        ...prev,
        followers: (prev?.followers ?? []).filter(
          (follower) => follower.id !== oldValue[0].id
        ),
      }));
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.entity-unfollow-error', {
          entity: getEntityName(directoryDetails),
        })
      );
    }
  };

  const versionHandler = () => {
    currentVersion &&
      navigate(
        getVersionPath(
          EntityType.DIRECTORY,
          directoryFQN,
          toString(currentVersion)
        )
      );
  };

  const handleToggleDelete = (version?: number) => {
    setDirectoryDetails((prev) => {
      if (!prev) {
        return prev;
      }

      return {
        ...prev,
        deleted: !prev?.deleted,
        ...(version ? { version } : {}),
      };
    });
  };

  // Not on React Query, so the provider's cache invalidation can't reach this page.
  useSub(
    'updateDetails',
    async () => {
      try {
        setDirectoryDetails(
          await getDriveAssetByFqn<Directory>(
            directoryDetails.fullyQualifiedName ?? '',
            EntityType.DIRECTORY,
            defaultFields
          )
        );
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [directoryDetails.fullyQualifiedName]
  );

  const updateVote = async (data: QueryVote, id: string) => {
    try {
      await updateDriveAssetVotes<Directory>(id, data, EntityType.DIRECTORY);
      const details = await getDriveAssetByFqn<Directory>(
        directoryFQN,
        EntityType.DIRECTORY,
        [
          TabSpecificField.OWNERS,
          TabSpecificField.FOLLOWERS,
          TabSpecificField.TAGS,
          TabSpecificField.VOTES,
        ].join(',')
      );
      setDirectoryDetails(details);
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const updateDirectoryDetailsState = useCallback(
    (data: DataAssetWithDomains) => {
      const updatedData = data as Directory;

      setDirectoryDetails((prevData) => ({
        ...prevData,
        ...updatedData,
      }));
    },
    []
  );

  // Permission fetching itself now lives in useEntityPermissions (called above). Preserves
  // the old fetchResourcePermission catch's exact toast (interpolating the FQN itself, not
  // a translated entity-type label) — matches FileDetailsPage.tsx's analogous effect.
  useEffect(() => {
    if (permissionsError) {
      showErrorToast(
        t('server.fetch-entity-permissions-error', { entity: directoryFQN })
      );
    }
  }, [permissionsError, directoryFQN]);

  useEffect(() => {
    if (canViewBasic) {
      fetchDirectoryDetails(directoryFQN);
    }
  }, [canViewBasic, directoryFQN]);

  if (isPermissionsLoading || (canViewBasic && isEntityLoading)) {
    return <EntityDetailsPageSkeleton />;
  }
  if (isError) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <NoDataPlaceholder
          data-testid="no-data-placeholder"
          title={getEntityMissingError('directory', directoryFQN)}
        />
      </div>
    );
  }
  if (!canViewBasic) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <PermissionPlaceholder
          data-testid="permission-error-placeholder"
          permissionValue={t('label.view-entity', {
            entity: t('label.directory'),
          })}
        />
      </div>
    );
  }

  return (
    <DirectoryDetails
      directoryDetails={directoryDetails}
      directoryPermissions={directoryPermissions}
      fetchDirectory={() => fetchDirectoryDetails(directoryFQN)}
      followDirectoryHandler={followDirectory}
      handleToggleDelete={handleToggleDelete}
      unFollowDirectoryHandler={unFollowDirectory}
      updateDirectoryDetailsState={updateDirectoryDetailsState}
      versionHandler={versionHandler}
      onDirectoryUpdate={onDirectoryUpdate}
      onUpdateVote={updateVote}
    />
  );
};

export default withActivityFeed(DirectoryDetailsPage);
