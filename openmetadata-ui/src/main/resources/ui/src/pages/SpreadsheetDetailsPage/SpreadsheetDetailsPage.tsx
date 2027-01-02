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
import SpreadsheetDetails from '../../components/DriveService/Spreadsheet/SpreadsheetDetails';
import EntityDetailsPageSkeleton from '../../components/Entity/EntityDetailsPageSkeleton/EntityDetailsPageSkeleton';
import { ROUTES } from '../../constants/constants';
import { ClientErrors } from '../../enums/Axios.enum';
import { EntityType, TabSpecificField } from '../../enums/entity.enum';
import { ResourceEntity } from '../../enums/permissions.enum';
import { Spreadsheet } from '../../generated/entity/data/spreadsheet';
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
import { getEntityMissingError } from '../../utils/EntityDisplayPureUtils';
import { getEntityName } from '../../utils/EntityNameUtils';
import { compareGuardingTags } from '../../utils/EntityUpdateUtils';
import { addToRecentViewed } from '../../utils/RecentActivityUtils';
import { getVersionPath } from '../../utils/RouterUtils';
import { defaultFields } from '../../utils/SpreadsheetDetailsUtils';
import { showErrorToast } from '../../utils/ToastUtils';

const SpreadsheetDetailsPage = () => {
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();
  const USERId = currentUser?.id ?? '';
  const navigate = useNavigate();

  const { fqn: spreadsheetFQN } = useFqn();
  const [spreadsheetDetails, setSpreadsheetDetails] = useState<Spreadsheet>(
    {} as Spreadsheet
  );
  // Entity-fetch loading only now — permission-fetch loading comes from the hook below.
  // Combined at the render gate as `isPermissionsLoading || (canViewBasic &&
  // isEntityLoading)`: the `canViewBasic` guard matters because, unlike the old single
  // shared `isLoading` flag (reset by fetchResourcePermission's own `finally` regardless of
  // outcome), this flag is now only ever flipped false by fetchSpreadsheetDetails — which is
  // never called at all when view permission is denied. Without the guard, a denied-view
  // render would stay stuck on the loader forever instead of reaching the permission
  // placeholder.
  const [isEntityLoading, setEntityLoading] = useState<boolean>(true);
  const [isError, setIsError] = useState(false);

  // Single useEntityPermissions call — no genuine cycle: this page never derives a
  // `deleted`-gated canEdit* flag of its own. SpreadsheetDetails (the child) owns the raw
  // spreadsheetPermissions prop and derives its own edit-tier flags against its own
  // `deleted` (sourced from spreadsheetDetails.deleted) — see
  // TopicDetailsPage.component.tsx's analogous comment.
  const {
    permissions: spreadsheetPermissions, // SpreadsheetDetails consumes the raw OperationPermission prop
    isLoading: isPermissionsLoading,
    error: permissionsError,
    canViewBasic,
  } = useEntityPermissions(ResourceEntity.SPREADSHEET, spreadsheetFQN);

  const { id: spreadsheetId, version: currentVersion } = spreadsheetDetails;

  const saveUpdatedSpreadsheetData = (updatedData: Spreadsheet) => {
    const jsonPatch = compareGuardingTags(
      omitBy(spreadsheetDetails, isUndefined),
      updatedData
    );

    return patchDriveAssetDetails<Spreadsheet>(
      spreadsheetId,
      jsonPatch,
      EntityType.SPREADSHEET
    );
  };

  const onSpreadsheetUpdate = async (
    updatedData: Spreadsheet,
    key?: keyof Spreadsheet
  ) => {
    try {
      const res = await saveUpdatedSpreadsheetData(updatedData);

      setSpreadsheetDetails((previous) => {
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

  const fetchSpreadsheetDetails = async (spreadsheetFQN: string) => {
    setEntityLoading(true);
    try {
      const res = await getDriveAssetByFqn<Spreadsheet>(
        spreadsheetFQN,
        EntityType.SPREADSHEET,
        defaultFields
      );
      const { id, fullyQualifiedName, serviceType } = res;

      setSpreadsheetDetails(res);

      addToRecentViewed({
        displayName: getEntityName(res),
        entityType: EntityType.SPREADSHEET,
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
            entityType: t('label.spreadsheet'),
            entityName: spreadsheetFQN,
          })
        );
      }
    } finally {
      setEntityLoading(false);
    }
  };

  const followSpreadsheet = async () => {
    try {
      const res = await addDriveAssetFollower(
        spreadsheetId,
        USERId,
        EntityType.SPREADSHEET
      );
      const newValue = res.changeDescription?.fieldsAdded?.[0]?.newValue ?? [];
      setSpreadsheetDetails((prev) => ({
        ...prev,
        followers: [...(prev?.followers ?? []), ...newValue],
      }));
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.entity-follow-error', {
          entity: getEntityName(spreadsheetDetails),
        })
      );
    }
  };

  const unFollowSpreadsheet = async () => {
    try {
      const res = await removeDriveAssetFollower(
        spreadsheetId,
        USERId,
        EntityType.SPREADSHEET
      );
      const { oldValue } = res.changeDescription.fieldsDeleted[0];
      setSpreadsheetDetails((prev) => ({
        ...prev,
        followers: (prev?.followers ?? []).filter(
          (follower) => follower.id !== oldValue[0].id
        ),
      }));
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.entity-unfollow-error', {
          entity: getEntityName(spreadsheetDetails),
        })
      );
    }
  };

  const versionHandler = () => {
    currentVersion &&
      navigate(
        getVersionPath(
          EntityType.SPREADSHEET,
          spreadsheetFQN,
          toString(currentVersion)
        )
      );
  };

  const handleToggleDelete = (version?: number) => {
    setSpreadsheetDetails((prev) => {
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
        setSpreadsheetDetails(
          await getDriveAssetByFqn<Spreadsheet>(
            spreadsheetDetails.fullyQualifiedName ?? '',
            EntityType.SPREADSHEET,
            defaultFields
          )
        );
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [spreadsheetDetails.fullyQualifiedName]
  );

  const updateVote = async (data: QueryVote, id: string) => {
    try {
      await updateDriveAssetVotes<Spreadsheet>(
        id,
        data,
        EntityType.SPREADSHEET
      );
      const details = await getDriveAssetByFqn<Spreadsheet>(
        spreadsheetFQN,
        EntityType.SPREADSHEET,
        [
          TabSpecificField.OWNERS,
          TabSpecificField.FOLLOWERS,
          TabSpecificField.TAGS,
          TabSpecificField.VOTES,
        ].join(',')
      );
      setSpreadsheetDetails(details);
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const updateSpreadsheetDetailsState = useCallback(
    (data: DataAssetWithDomains) => {
      const updatedData = data as Spreadsheet;

      setSpreadsheetDetails((prevData) => ({
        ...prevData,
        ...updatedData,
      }));
    },
    []
  );

  // Permission fetching itself now lives in useEntityPermissions (called above). Preserves
  // the old fetchResourcePermission catch's exact toast (interpolating the FQN itself, not
  // a translated entity-type label) — matches TopicDetailsPage.component.tsx's analogous
  // effect.
  useEffect(() => {
    if (permissionsError) {
      showErrorToast(
        t('server.fetch-entity-permissions-error', { entity: spreadsheetFQN })
      );
    }
  }, [permissionsError, spreadsheetFQN]);

  useEffect(() => {
    if (canViewBasic) {
      fetchSpreadsheetDetails(spreadsheetFQN);
    }
  }, [canViewBasic, spreadsheetFQN]);

  if (isPermissionsLoading || (canViewBasic && isEntityLoading)) {
    return <EntityDetailsPageSkeleton />;
  }
  if (isError) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <NoDataPlaceholder
          data-testid="no-data-placeholder"
          title={getEntityMissingError('spreadsheet', spreadsheetFQN)}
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
            entity: t('label.spreadsheet'),
          })}
        />
      </div>
    );
  }

  return (
    <SpreadsheetDetails
      fetchSpreadsheet={() => fetchSpreadsheetDetails(spreadsheetFQN)}
      followSpreadsheetHandler={followSpreadsheet}
      handleToggleDelete={handleToggleDelete}
      spreadsheetDetails={spreadsheetDetails}
      spreadsheetPermissions={spreadsheetPermissions}
      unFollowSpreadsheetHandler={unFollowSpreadsheet}
      updateSpreadsheetDetailsState={updateSpreadsheetDetailsState}
      versionHandler={versionHandler}
      onSpreadsheetUpdate={onSpreadsheetUpdate}
      onUpdateVote={updateVote}
    />
  );
};

export default withActivityFeed(SpreadsheetDetailsPage);
