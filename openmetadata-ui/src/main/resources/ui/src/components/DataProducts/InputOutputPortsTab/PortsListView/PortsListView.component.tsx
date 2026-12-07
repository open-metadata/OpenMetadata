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

import { Grid, SkeletonParagraph } from '@openmetadata/ui-core-components';
import { Trash01 } from '@openmetadata/ui-core-components/icons';
import { getLayoutGutter } from '../../../../utils/common/layout.utils';

import { AxiosError } from 'axios';
import {
  forwardRef,
  useCallback,
  useEffect,
  useImperativeHandle,
  useMemo,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import {
  INITIAL_PAGING_VALUE,
  pagingObject,
} from '../../../../constants/constants';
import { EntityReference } from '../../../../generated/type/entityReference';
import { Paging } from '../../../../generated/type/paging';
import { usePageSizeState } from '../../../../hooks/paging/usePageSizeState';
import {
  getDataProductInputPorts,
  getDataProductOutputPorts,
  removeInputPortsFromDataProduct,
  removeOutputPortsFromDataProduct,
} from '../../../../rest/dataProductAPI';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getDerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import { ManageMenu } from '../../../common/EntityPageInfos/ManageButton/ManageMenu';
import { ManageButtonItemLabel } from '../../../common/ManageButtonContentItem/ManageButtonContentItem.component';
import NextPrevious from '../../../common/NextPrevious/NextPrevious';
import { PagingHandlerParams } from '../../../common/NextPrevious/NextPrevious.interface';
import ExploreSearchCard from '../../../ExploreV1/ExploreSearchCard/ExploreSearchCard';
import ConfirmationModal from '../../../Modals/ConfirmationModal/ConfirmationModal';
import { SourceType } from '../../../SearchedData/SearchedData.interface';
import { PortsListViewProps, PortsListViewRef } from './PortsListView.types';

const PORT_FIELDS = 'owners,tags,domains,extension';

const PortsListView = forwardRef<PortsListViewRef, PortsListViewProps>(
  ({ dataProductFqn, portType, permissions, onRemovePort }, ref) => {
    const { t } = useTranslation();
    const [isLoading, setIsLoading] = useState(true);
    const [ports, setPorts] = useState<SourceType[]>([]);
    const [showDeleteModal, setShowDeleteModal] = useState(false);
    const [portToDelete, setPortToDelete] = useState<SourceType>();
    const [isDeleting, setIsDeleting] = useState(false);

    // Consumer via prop (Task 8 rule 2): `permissions` is the raw OperationPermission
    // fed straight through from InputOutputPortsTab (same DataProductUtils.tsx-owned
    // `dataProductPermission` as the sibling file). No `deleted` argument: the old
    // `permissions.EditAll` read was never gated on `deleted`.
    const { canEditAll } = useMemo(
      () => getDerivedPermissionFlags(permissions),
      [permissions]
    );

    // The input and output lists sit on one page, so each keeps its page in
    // its own state: in the shared URL, paging one would page the other.
    const [pageSize, setPageSize] = usePageSizeState();
    const [currentPage, setCurrentPage] = useState(INITIAL_PAGING_VALUE);
    const [paging, setPaging] = useState<Paging>(pagingObject);

    const fetchPorts = useCallback(
      async (page = 1) => {
        setIsLoading(true);
        try {
          const offset = (page - 1) * pageSize;
          const fetchFn =
            portType === 'input'
              ? getDataProductInputPorts
              : getDataProductOutputPorts;

          const response = await fetchFn(dataProductFqn, {
            limit: pageSize,
            offset,
            fields: PORT_FIELDS,
          });

          const portsData = response.data.map((entity) => ({
            ...entity,
            entityType: entity.entityType as string,
          })) as SourceType[];

          setPorts(portsData);
          setPaging({ total: response.paging.total });
        } catch (error) {
          showErrorToast(error as AxiosError);
        } finally {
          setIsLoading(false);
        }
      },
      [dataProductFqn, portType, pageSize]
    );

    const refreshPorts = useCallback(() => {
      fetchPorts(currentPage);
    }, [fetchPorts, currentPage]);

    useImperativeHandle(ref, () => ({
      refreshPorts,
    }));

    const handlePageChange = useCallback(
      ({ currentPage }: PagingHandlerParams) => {
        setCurrentPage(currentPage);
        fetchPorts(currentPage);
      },
      [fetchPorts]
    );

    const handleDeleteClick = useCallback((port: SourceType) => {
      setPortToDelete(port);
      setShowDeleteModal(true);
    }, []);

    const handleDeleteConfirm = useCallback(async () => {
      if (!portToDelete) {
        return;
      }

      setIsDeleting(true);
      try {
        const removeFn =
          portType === 'input'
            ? removeInputPortsFromDataProduct
            : removeOutputPortsFromDataProduct;

        const portRef: EntityReference = {
          id: portToDelete.id ?? '',
          type: portToDelete.entityType ?? '',
        };

        await removeFn(dataProductFqn, [portRef]);

        showSuccessToast(
          t('server.entity-deleted-successfully', {
            entity: getEntityName(portToDelete),
          })
        );

        setShowDeleteModal(false);
        setPortToDelete(undefined);
        refreshPorts();
        onRemovePort();
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsDeleting(false);
      }
    }, [portToDelete, portType, dataProductFqn, refreshPorts, onRemovePort, t]);

    const handleDeleteCancel = useCallback(() => {
      setShowDeleteModal(false);
      setPortToDelete(undefined);
    }, []);

    useEffect(() => {
      setCurrentPage(INITIAL_PAGING_VALUE);
      fetchPorts(INITIAL_PAGING_VALUE);
    }, [fetchPorts]);

    if (isLoading) {
      return (
        <div
          style={{
            display: 'flex',
            flexDirection: 'column',
            flex: 1,
            minHeight: 0,
          }}>
          <div style={{ flex: 1, overflowY: 'auto' }}>
            <Grid
              className="layout-row layout-grid"
              style={{ ...getLayoutGutter(16, 16) }}>
              {[1, 2, 3].map((key) => (
                <Grid.Item className="layout-column" key={key} span={24}>
                  <SkeletonParagraph rows={2} />
                </Grid.Item>
              ))}
            </Grid>
          </div>
        </div>
      );
    }

    return (
      <div
        className="ports-list-view"
        data-testid={`${portType}-ports-list`}
        style={{
          display: 'flex',
          flexDirection: 'column',
          flex: 1,
          minHeight: 0,
        }}>
        <div
          className="tw:p-3"
          style={{
            flex: 1,
            overflowY: 'auto',
            overflowX: 'hidden',
            minHeight: 0,
          }}>
          <Grid
            className="layout-row layout-grid"
            style={{ ...getLayoutGutter(16, 16) }}>
            {ports.map((port) => (
              <Grid.Item className="layout-column" key={port.id} span={24}>
                <ExploreSearchCard
                  showEntityIcon
                  actionPopoverContent={
                    canEditAll ? (
                      <ManageMenu
                        data-testid={`port-actions-${port.id}`}
                        items={[
                          {
                            key: 'delete',
                            label: (
                              <ManageButtonItemLabel
                                description={t('label.remove-entity', {
                                  entity: t('label.port'),
                                })}
                                icon={Trash01}
                                id="delete-port"
                                name={t('label.remove')}
                              />
                            ),
                            onClick: () => handleDeleteClick(port),
                          },
                        ]}
                        label={t('label.manage-entity', {
                          entity: t('label.port'),
                        })}
                      />
                    ) : undefined
                  }
                  className="m-b-sm"
                  id={port.id ?? ''}
                  showTags={false}
                  source={port}
                />
              </Grid.Item>
            ))}
          </Grid>
        </div>

        {paging.total > 0 && (
          <div style={{ flexShrink: 0, paddingTop: '12px' }}>
            <NextPrevious
              isNumberBased
              currentPage={currentPage}
              pageSize={pageSize}
              paging={paging}
              pagingHandler={handlePageChange}
              onShowSizeChange={setPageSize}
            />
          </div>
        )}

        <ConfirmationModal
          bodyText={t('message.are-you-sure-you-want-to-remove-entity', {
            entity: getEntityName(portToDelete),
          })}
          cancelText={t('label.cancel')}
          confirmText={t('label.remove')}
          header={t('label.remove-entity', {
            entity: t('label.port'),
          })}
          isLoading={isDeleting}
          visible={showDeleteModal}
          onCancel={handleDeleteCancel}
          onConfirm={handleDeleteConfirm}
        />
      </div>
    );
  }
);

PortsListView.displayName = 'PortsListView';

export default PortsListView;
