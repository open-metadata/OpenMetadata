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
  Badge,
  Box,
  Button,
  Table,
  Typography,
} from '@openmetadata/ui-core-components';
import { Plus } from '@openmetadata/ui-core-components/icons';
import { TFunction } from 'i18next';
import { useCallback, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Glossary } from '../../../../generated/entity/data/glossary';
import { GlossaryTerm } from '../../../../generated/entity/data/glossaryTerm';
import {
  GlossaryPropertyOwnerType,
  GlossaryTermPropertyCounts,
  GlossaryTermPropertyMode,
} from '../../../../utils/governance/glossary/GlossaryTermProperties.types';
import {
  getDefinitionEntries,
  getPropertyCounts,
  sortEffectiveProperties,
} from '../../../../utils/governance/glossary/GlossaryTermProperties.utils';
import { getDerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
import WidgetCard from '../../../common/WidgetCard/WidgetCard';
import { useGenericContext } from '../../../Customization/GenericProvider/GenericContext';
import GlossaryTermPropertyDeleteModal from './GlossaryTermPropertyDeleteModal';
import GlossaryTermPropertyModal from './GlossaryTermPropertyModal';
import GlossaryTermPropertyRow from './GlossaryTermPropertyRow';

interface ModalState {
  mode: GlossaryTermPropertyMode;
  propertyName?: string;
}

interface GlossaryTermPropertiesProps {
  /** A glossary lists and edits its own definitions; a term also shows what it gets from above. */
  ownerType?: GlossaryPropertyOwnerType;
}

const getOwnerRows = (
  owner: GlossaryTerm | Glossary,
  ownerType: GlossaryPropertyOwnerType
) =>
  ownerType === 'glossary'
    ? getDefinitionEntries(
        {
          id: owner.id,
          type: ownerType,
          name: owner.name,
          fullyQualifiedName: owner.fullyQualifiedName,
        },
        owner.propertyDefinitions
      )
    : sortEffectiveProperties((owner as GlossaryTerm).effectiveProperties);

const getSummary = (
  t: TFunction,
  isGlossary: boolean,
  counts: GlossaryTermPropertyCounts
) => {
  if (isGlossary) {
    return t('message.glossary-properties-note');
  }

  return [
    t('message.glossary-term-properties-summary', {
      own: counts.own,
      terms: counts.fromTerms,
      glossary: counts.fromGlossary,
    }),
    ...(counts.missing > 0
      ? [
          t('message.glossary-term-properties-missing', {
            count: counts.missing,
          }),
        ]
      : []),
  ].join(' · ');
};

const GlossaryTermPropertiesCard = ({
  ownerType,
}: Required<GlossaryTermPropertiesProps>) => {
  const { t } = useTranslation();
  const {
    data: owner,
    permissions,
    isVersionView,
  } = useGenericContext<GlossaryTerm | Glossary>();
  const isGlossary = ownerType === 'glossary';
  const {
    canCreateProperty,
    canEditProperty,
    canDeleteProperty,
    canEditPropertyValues,
  } = useMemo(
    () => getDerivedPermissionFlags(permissions, owner.deleted),
    [permissions, owner.deleted]
  );
  const [modal, setModal] = useState<ModalState>();
  const [deleteName, setDeleteName] = useState<string>();

  const rows = useMemo(
    () => getOwnerRows(owner, ownerType),
    [owner, ownerType]
  );
  const tableItems = useMemo(
    () => rows.map((entry) => ({ ...entry, id: entry.property.name })),
    [rows]
  );
  const counts = useMemo(() => getPropertyCounts(rows), [rows]);
  const deleteTarget = rows.find(
    (entry) => !entry.inherited && entry.property.name === deleteName
  )?.property;

  const closeModal = useCallback(() => setModal(undefined), []);
  const closeDelete = useCallback(() => setDeleteName(undefined), []);
  const handleEdit = useCallback(
    (propertyName: string, mode: GlossaryTermPropertyMode) =>
      setModal({ mode, propertyName }),
    []
  );

  const summary = getSummary(t, isGlossary, counts);

  return (
    <WidgetCard
      dataTestId={
        isGlossary ? 'glossary-properties' : 'glossary-term-properties'
      }
      headerActions={
        canCreateProperty && !isVersionView ? (
          <Button
            color="secondary"
            data-testid="add-property-button"
            iconLeading={Plus}
            size="sm"
            onPress={() => setModal({ mode: 'new' })}>
            {t('label.add-property')}
          </Button>
        ) : null
      }
      headerExtra={
        <Badge
          color="gray"
          data-testid="glossary-term-properties-count"
          size="sm"
          type="color">
          {rows.length}
        </Badge>
      }
      title={t('label.property-plural')}>
      <Box direction="col" gap={3}>
        <Typography
          color="secondary"
          data-testid="glossary-term-properties-summary"
          size="text-xs">
          {summary}
        </Typography>
        <Table
          aria-label={t('label.property-plural')}
          data-testid="glossary-term-properties-table"
          size="sm">
          <Table.Header>
            <Table.Head isRowHeader id="property" label={t('label.name')} />
            <Table.Head id="type" label={t('label.type')} />
            {!isGlossary && (
              <>
                <Table.Head id="value" label={t('label.value')} />
                <Table.Head id="source" label={t('label.source')} />
              </>
            )}
            <Table.Head id="actions" />
          </Table.Header>
          <Table.Body items={tableItems}>
            {(entry) => (
              <GlossaryTermPropertyRow
                canDeleteDefinition={canDeleteProperty && !isVersionView}
                canEditDefinition={canEditProperty && !isVersionView}
                // A glossary holds definitions only, so there is no value to edit on its rows.
                canEditValue={
                  !isGlossary && canEditPropertyValues && !isVersionView
                }
                entry={entry}
                isGlossary={isGlossary}
                onDelete={setDeleteName}
                onEdit={handleEdit}
              />
            )}
          </Table.Body>
        </Table>
      </Box>
      {modal && (
        <GlossaryTermPropertyModal
          canEditValues={canEditPropertyValues}
          mode={modal.mode}
          owner={owner}
          ownerType={ownerType}
          propertyName={modal.propertyName}
          onClose={closeModal}
        />
      )}
      {deleteTarget && (
        <GlossaryTermPropertyDeleteModal
          ownerType={ownerType}
          property={deleteTarget}
          term={owner}
          onClose={closeDelete}
        />
      )}
    </WidgetCard>
  );
};

const AddFirstProperty = ({
  ownerType,
}: Required<GlossaryTermPropertiesProps>) => {
  const { t } = useTranslation();
  const { data: owner, permissions } = useGenericContext<
    GlossaryTerm | Glossary
  >();
  const { canEditPropertyValues } = getDerivedPermissionFlags(
    permissions,
    owner.deleted
  );
  const [isOpen, setIsOpen] = useState(false);

  return (
    <>
      <Box justify="start">
        <Button
          color="link-color"
          data-testid="add-property-button"
          iconLeading={Plus}
          size="sm"
          onPress={() => setIsOpen(true)}>
          {t('label.add-property')}
        </Button>
      </Box>
      {isOpen && (
        <GlossaryTermPropertyModal
          canEditValues={canEditPropertyValues}
          mode="new"
          owner={owner}
          ownerType={ownerType}
          onClose={() => setIsOpen(false)}
        />
      )}
    </>
  );
};

// A glossary that does not use properties shows nothing, so existing ones look as before.
const GlossaryTermProperties = ({
  ownerType = 'glossaryTerm',
}: GlossaryTermPropertiesProps) => {
  const {
    data: owner,
    permissions,
    isVersionView,
  } = useGenericContext<GlossaryTerm | Glossary>();
  const { canCreateProperty } = getDerivedPermissionFlags(
    permissions,
    owner.deleted
  );

  if (getOwnerRows(owner, ownerType).length > 0) {
    return <GlossaryTermPropertiesCard ownerType={ownerType} />;
  }

  return canCreateProperty && !isVersionView ? (
    <AddFirstProperty ownerType={ownerType} />
  ) : null;
};

export default GlossaryTermProperties;
