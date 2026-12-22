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
import {
  Box,
  ButtonUtility,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import { Edit01, Plus } from '@openmetadata/ui-core-components/icons';
import { isEmpty, map } from 'lodash';
import { Fragment, ReactNode, useCallback, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import WidgetCard from '../../../components/common/WidgetCard/WidgetCard';
import { useGenericContext } from '../../../components/Customization/GenericProvider/GenericContext';
import { FQN_SEPARATOR_CHAR } from '../../../constants/char.constants';
import { EntityType, FqnPart } from '../../../enums/entity.enum';
import { ConstraintType, Table } from '../../../generated/entity/data/table';
import entityUtilClassBase from '../../../utils/EntityUtilClassBase';
import { getPartialNameFromTableFQN } from '../../../utils/FqnUtils';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { toUniqueKeys } from '../../../utils/StringUtils';
import { tableConstraintRendererBasedOnType } from '../../../utils/TableUtils';
import ForeignKeyConstraint from './ForeignKeyConstraint';
import './table-constraints.less';
import TableConstraintsModal from './TableConstraintsModal/TableConstraintsModal.component';

const TableConstraints = ({
  renderAsExpandableCard = true,
}: {
  renderAsExpandableCard?: boolean;
}) => {
  const { t } = useTranslation();
  const [isModalOpen, setIsModalOpen] = useState(false);
  const { data, permissions, onUpdate } = useGenericContext<Table>();

  const { deleted } = data ?? {};

  // useGenericContext consumer (rule 2) — raw OperationPermission contract kept. Pure rename:
  // canEditAll's internal `!deleted` gating matches the old manual `&& !deleted`.
  const hasPermission = useMemo(
    () => getDerivedPermissionFlags(permissions, deleted).canEditAll,
    [permissions, deleted]
  );

  const handleOpenEditConstraintModal = useCallback(
    () => setIsModalOpen(true),
    []
  );
  const handleCloseEditConstraintModal = useCallback(
    () => setIsModalOpen(false),
    []
  );

  const handleSubmit = async (values: Table['tableConstraints']) => {
    await onUpdate({ ...data, tableConstraints: values });
    setIsModalOpen(false);
  };

  const showAddConstraint = hasPermission && isEmpty(data?.tableConstraints);
  const showEditConstraint = hasPermission && !isEmpty(data?.tableConstraints);

  let headerExtra: ReactNode = null;
  if (showAddConstraint) {
    headerExtra = (
      <ButtonUtility
        data-testid="table-constraints-add-button"
        icon={Plus}
        tooltip={t('label.add-entity', {
          entity: t('label.table-constraints'),
        })}
        onClick={handleOpenEditConstraintModal}
      />
    );
  } else if (showEditConstraint) {
    headerExtra = (
      <ButtonUtility
        data-testid="edit-table-constraint-button"
        icon={Edit01}
        tooltip={t('label.edit-entity', {
          entity: t('label.table-constraints'),
        })}
        onClick={handleOpenEditConstraintModal}
      />
    );
  }

  // Constraints carry no id, and a table can repeat one.
  const constraintKeys = useMemo(
    () =>
      toUniqueKeys(
        (data?.tableConstraints ?? []).map(
          ({ constraintType, columns, referredColumns }) =>
            JSON.stringify([constraintType, columns, referredColumns])
        )
      ),
    [data?.tableConstraints]
  );

  const content = isEmpty(data?.tableConstraints) ? null : (
    <Box
      inline
      align="stretch"
      className="layout-space w-full new-header-border-card"
      direction="col"
      gap={2}
      itemClassName="layout-space-item">
      {data?.tableConstraints?.map(
        ({ constraintType, columns, referredColumns }, position) => {
          const constraintKey = constraintKeys[position];

          if (
            constraintType &&
            [
              ConstraintType.PrimaryKey,
              ConstraintType.SortKey,
              ConstraintType.DistKey,
              ConstraintType.ClusterKey,
              ConstraintType.Unique,
            ].includes(constraintType)
          ) {
            return (
              <Fragment key={constraintKey}>
                {tableConstraintRendererBasedOnType(constraintType, columns)}
              </Fragment>
            );
          }

          if (constraintType === ConstraintType.ForeignKey) {
            return (
              <div
                className="d-flex gap-2 constraint-columns tw:bg-(--om-legacy-color-f8f8f8) tw:dark:bg-transparent"
                data-testid={`${ConstraintType.ForeignKey}-container`}
                key={constraintKey}>
                <ForeignKeyConstraint />
                <div className="d-flex flex-column gap-2">
                  <Typography data-testid="constraint-column-name">
                    {columns?.join(', ')}
                  </Typography>
                  <div data-testid="referred-column-name-fqn">
                    {map(referredColumns, (referredColumn) => (
                      <Tooltip
                        arrow
                        excludeTriggerFromTabOrder
                        key={referredColumn}
                        placement="top"
                        title={referredColumn}
                        triggerClassName="tw:inline-flex">
                        <Link
                          className="no-underline"
                          to={entityUtilClassBase.getEntityLink(
                            EntityType.TABLE,
                            getPartialNameFromTableFQN(
                              referredColumn,
                              [
                                FqnPart.Service,
                                FqnPart.Database,
                                FqnPart.Schema,
                                FqnPart.Table,
                              ],
                              FQN_SEPARATOR_CHAR
                            )
                          )}>
                          <Typography className="truncate referred-column-name">
                            {referredColumn}
                          </Typography>
                        </Link>
                      </Tooltip>
                    ))}
                  </div>
                </div>
              </div>
            );
          }

          return null;
        }
      )}
    </Box>
  );

  return (
    <>
      {renderAsExpandableCard ? (
        <WidgetCard
          headerExtra={headerExtra}
          isExpandDisabled={isEmpty(data?.tableConstraints)}
          title={t('label.table-constraints')}>
          {content}
        </WidgetCard>
      ) : (
        content
      )}
      {isModalOpen && (
        <TableConstraintsModal
          constraint={data?.tableConstraints}
          tableDetails={data}
          onClose={handleCloseEditConstraintModal}
          onSave={handleSubmit}
        />
      )}
    </>
  );
};

export default TableConstraints;
