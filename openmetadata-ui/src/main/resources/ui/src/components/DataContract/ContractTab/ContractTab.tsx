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
import { lazy, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { DataContractTabMode } from '../../../constants/DataContract.constants';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { EntityType, TabSpecificField } from '../../../enums/entity.enum';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { DataContract } from '../../../generated/entity/data/dataContract';
import {
  isContractForbidden,
  useEntityDataContract,
} from '../../../hooks/governance/dataContract/useEntityDataContract';
import { deleteContractById, getContractById } from '../../../rest/contractAPI';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import DeleteModal from '../../common/DeleteModal/DeleteModal';
import PermissionPlaceholder from '../../common/EmptyPlaceholder/PermissionPlaceholder';
import SomethingWentWrongPlaceholder from '../../common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import Loader from '../../common/Loader/Loader';
import { useGenericContext } from '../../Customization/GenericProvider/GenericContext';
import './contract-tab.less';

const AddDataContract = withSuspenseFallback(
  lazy(() => import('../AddDataContract/AddDataContract'))
);

const ContractDetail = withSuspenseFallback(
  lazy(() =>
    import('../ContractDetailTab/ContractDetail').then((m) => ({
      default: m.ContractDetail,
    }))
  )
);

export const ContractTab = () => {
  const { data: entityData } = useGenericContext();
  const { getEntityPermission, getResourcePermission } =
    usePermissionProvider();
  const { t } = useTranslation();
  const [tabMode, setTabMode] = useState<DataContractTabMode>(
    DataContractTabMode.VIEW
  );
  const [contractPermissions, setContractPermissions] =
    useState<OperationPermission>();
  const [dataContractResourcePermissions, setDataContractResourcePermissions] =
    useState<OperationPermission>();
  const [isPermissionLoading, setIsPermissionLoading] = useState(true);
  const [isDeleteModalVisible, setIsDeleteModalVisible] = useState(false);
  const [isDeleting, setIsDeleting] = useState(false);
  // The contract the editor opened with. The live one changes under a running
  // contract's poll, and the editor resets its form whenever its contract changes.
  const [editedContract, setEditedContract] = useState<DataContract>();
  const { entityType } = useRequiredParams<{ entityType: EntityType }>();
  const { id, name: entityName } = entityData ?? {};
  const {
    data,
    error,
    isError,
    isLoading: isContractLoading,
    refetch,
  } = useEntityDataContract(id, entityType);
  const contract = data ?? undefined;
  const contractId = contract?.id;
  const entityIdRef = useRef(id);
  entityIdRef.current = id;

  // Fetch mechanism (entity-level by id once a contract exists, else a resource-level
  // Create check) is unchanged — only the raw `.EditAll` read is routed through the
  // named-flag derivation, matching the KnowledgeCenterFilterPage/SchemaTablesTab
  // precedent. Ungated: the old raw read never referenced `deleted`.
  const hasEditPermission = contract
    ? Boolean(
        contractPermissions &&
          getDerivedPermissionFlags(contractPermissions).canEditAll
      )
    : Boolean(dataContractResourcePermissions?.Create);

  // The id the latest permission read is for: a slower, older read must not overwrite it.
  const permissionRequest = useRef<string>();

  const fetchContractPermissions = async (contractId: string) => {
    let permissions: OperationPermission | undefined;
    try {
      permissions = await getEntityPermission(
        ResourceEntity.DATA_CONTRACT,
        contractId
      );
    } catch {
      permissions = undefined;
    }
    if (permissionRequest.current === contractId) {
      setContractPermissions(permissions);
    }
  };

  const fetchDataContractResourcePermissions = async () => {
    try {
      const permissions = await getResourcePermission(
        ResourceEntity.DATA_CONTRACT
      );
      setDataContractResourcePermissions(permissions);
    } catch {
      setDataContractResourcePermissions(undefined);
    }
  };

  // Only the first read shows the loader. A later one (a save that created the
  // contract, a delete) updates the permissions in place: swapping the tab for
  // the loader then would close a menu the user has already opened.
  const fetchPermissions = async (contractId?: string) => {
    // A new contract must not borrow the previous one's grants while its own
    // read is in flight: the controls fail closed until it returns.
    if (permissionRequest.current !== (contractId ?? '')) {
      setContractPermissions(undefined);
    }
    permissionRequest.current = contractId ?? '';
    if (contractId) {
      await fetchContractPermissions(contractId);
    } else {
      await fetchDataContractResourcePermissions();
    }
    setIsPermissionLoading(false);
  };

  const fetchContract = async () => {
    await refetch();
  };

  const handleDelete = () => {
    if (contract?.id) {
      setIsDeleteModalVisible(true);
    }
  };

  const handleContractDeleteConfirm = async () => {
    if (!contract?.id) {
      return;
    }
    setIsDeleting(true);
    try {
      await deleteContractById(contract.id);
      showSuccessToast(
        t('server.entity-deleted-successfully', {
          entity: t('label.contract'),
        })
      );
      fetchContract();
      setTabMode(DataContractTabMode.VIEW);
      setIsDeleteModalVisible(false);
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsDeleting(false);
    }
  };

  // Keyed on the id, not the contract: polling a running contract must not refetch permissions.
  useEffect(() => {
    if (!isContractLoading) {
      void fetchPermissions(contractId);
    }
  }, [isContractLoading, contractId]);

  // Check if the contract is inherited from a Data Product
  // If so, editing should create a NEW contract for this asset, not modify the parent's
  const isInheritedContract = Boolean(contract?.inherited);

  // The tab shows the effective contract, whose status and description can come from the
  // contract it inherits from. Edits are diffed against what is stored, or a patch would compare
  // against values that were never saved.
  const handleEdit = async () => {
    if (contract?.id && !isInheritedContract) {
      const requestedEntityId = id;
      try {
        // The fields the edit form shows: a field it does not load would be diffed as empty.
        const stored = await getContractById(contract.id, [
          TabSpecificField.OWNERS,
          TabSpecificField.REVIEWERS,
        ]);
        // Drop a response that lands after the user moved to another asset.
        if (entityIdRef.current === requestedEntityId) {
          setEditedContract(stored);
          setTabMode(DataContractTabMode.EDIT);
        }
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    } else {
      // An inherited contract is not edited: saving creates this asset's own contract.
      setTabMode(DataContractTabMode.ADD);
    }
  };

  const content = useMemo(() => {
    switch (tabMode) {
      case DataContractTabMode.ADD:
      case DataContractTabMode.EDIT:
        return (
          <AddDataContract
            // Don't pass the inherited contract - we want to CREATE a new one for this asset
            // Only pass the contract if it's a direct (non-inherited) contract being edited
            contract={
              tabMode === DataContractTabMode.EDIT && !isInheritedContract
                ? editedContract
                : undefined
            }
            onCancel={() => {
              setTabMode(DataContractTabMode.VIEW);
            }}
            onSave={() => {
              fetchContract();
              setTabMode(DataContractTabMode.VIEW);
            }}
          />
        );

      case DataContractTabMode.VIEW:
        // A failed load is not "no contract": offering to add one could create a second.
        return isError && !contract ? (
          <div
            className="tw:relative tw:h-full tw:w-full tw:min-h-90 tw:rounded-xl tw:bg-surface"
            data-testid="contract-load-error">
            {isContractForbidden(error) ? (
              <PermissionPlaceholder
                data-testid="permission-error-placeholder"
                permissionValue={t('label.view-entity', {
                  entity: t('label.contract'),
                })}
              />
            ) : (
              <SomethingWentWrongPlaceholder onReload={fetchContract} />
            )}
          </div>
        ) : (
          <ContractDetail
            contract={contract}
            entityId={id ?? ''}
            entityName={entityName}
            entityType={entityType}
            hasEditPermission={hasEditPermission}
            onContractUpdated={fetchContract}
            onDelete={handleDelete}
            onEdit={handleEdit}
          />
        );
    }
  }, [
    error,
    isError,
    tabMode,
    contract,
    editedContract,
    entityName,
    isInheritedContract,
    hasEditPermission,
  ]);

  return isContractLoading || isPermissionLoading ? (
    <Loader />
  ) : (
    <div className="contract-tab-container">
      {content}
      <DeleteModal
        entityTitle={contract?.name ?? ''}
        isDeleting={isDeleting}
        message={t('message.are-you-sure-you-want-to-delete-this-entity', {
          entity: t('label.contract'),
        })}
        open={isDeleteModalVisible}
        onCancel={() => setIsDeleteModalVisible(false)}
        onDelete={handleContractDeleteConfirm}
      />
    </div>
  );
};
