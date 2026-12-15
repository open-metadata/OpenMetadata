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
  Box,
  ButtonUtility,
  Divider,
  Typography,
} from '@openmetadata/ui-core-components';
import { Inherit } from '@openmetadata/ui-core-components/icons';
import { lazy, ReactNode, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { CONTRACT_CARD_HEADER_CONTAINER_CLASS } from '../../../constants/DataContract.constants';
import { DataContract } from '../../../generated/entity/data/dataContract';
import { DataContractResult } from '../../../generated/entity/datacontract/dataContractResult';
import { getConstraintStatus } from '../../../utils/DataContract/DataContractUtils';
import {
  getContractSectionVisibility,
  getContractTermsOfUse,
  getPreviousContractSections,
} from '../../../utils/DataContract/DataContractVersionUtils';
import { getTextDiff } from '../../../utils/EntityDiffUtils';
import { pruneEmptyChildren } from '../../../utils/TablePureUtils';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import RichTextEditorPreviewerV1 from '../../common/RichTextEditor/RichTextEditorPreviewerV1';
import ContractSchemaTable from '../../DataContract/ContractSchemaTable/ContractSchemaTable.component';
import ContractSemantics from '../../DataContract/ContractSemantics/ContractSemantics.component';
import ContractSLA from '../../DataContract/ContractSLACard/ContractSLA.component';

const ContractSecurityCard = withSuspenseFallback(
  lazy(
    () =>
      import(
        '../../DataContract/ContractSecurity/ContractSecurityCard.component'
      )
  )
);

const getRichText = (current: string, previous?: string) =>
  previous === undefined ? current : getTextDiff(previous, current);

export interface ContractDetailSectionsProps {
  contract: DataContract;
  /**
   * The version `contract` is compared with. Set only on the version page: it marks what changed
   * and keeps a section the previous version had even when this one dropped it.
   */
  previousContract?: DataContract;
  latestContractResults?: DataContractResult;
}

const ContractDetailSections = ({
  contract,
  previousContract,
  latestContractResults,
}: ContractDetailSectionsProps) => {
  const { t } = useTranslation();

  const constraintStatus = useMemo(
    () =>
      latestContractResults ? getConstraintStatus(latestContractResults) : {},
    [latestContractResults]
  );

  const schemaDetail = useMemo(
    () => pruneEmptyChildren(contract.schema ?? []),
    [contract.schema]
  );

  const previous = useMemo(
    () => getPreviousContractSections(previousContract),
    [previousContract]
  );

  const visible = useMemo(
    () => getContractSectionVisibility(contract, previousContract),
    [contract, previousContract]
  );

  const terms = getContractTermsOfUse(contract);

  const renderSectionHeader = (label: string, inherited?: boolean) => (
    <div className={CONTRACT_CARD_HEADER_CONTAINER_CLASS}>
      <Box align="center" gap={1}>
        <Typography
          as="span"
          className="contract-card-header tw:min-w-fit tw:whitespace-nowrap"
          size="text-sm"
          weight="semibold">
          {label}
        </Typography>
        {inherited && (
          <ButtonUtility
            className="inherit-icon"
            icon={Inherit}
            tooltip={t('label.inherited-entity', { entity: label })}
          />
        )}
      </Box>
      <Divider className="tw:border-b-2 tw:border-dotted tw:border-secondary tw:bg-transparent" />
    </div>
  );

  const renderSection = (
    header: ReactNode,
    content: ReactNode,
    testId?: string
  ) => (
    <div
      className="contract-card-items tw:mb-8 tw:last:mb-0"
      data-testid={testId}>
      {header}
      {content}
    </div>
  );

  return (
    <>
      {visible.description &&
        renderSection(
          renderSectionHeader(t('label.description')),
          <RichTextEditorPreviewerV1
            enableSeeMoreVariant
            markdown={getRichText(
              contract.description ?? '',
              previous.description
            )}
          />,
          'contract-description-card'
        )}

      {visible.terms &&
        renderSection(
          renderSectionHeader(t('label.terms-of-service'), terms.inherited),
          <RichTextEditorPreviewerV1
            enableSeeMoreVariant
            markdown={getRichText(terms.content, previous.terms)}
          />,
          'contract-terms-of-service-card'
        )}

      <ContractSLA
        contract={contract}
        contractStatus={constraintStatus['sla']}
        latestContractResults={latestContractResults}
        previousSla={previous.sla}
      />

      {visible.schema &&
        renderSection(
          renderSectionHeader(t('label.schema')),
          <ContractSchemaTable
            contractStatus={constraintStatus['schema']}
            entityType={contract.entity?.type}
            latestSchemaValidationResult={
              latestContractResults?.schemaValidation
            }
            previousSchema={previous.schema}
            schemaDetail={schemaDetail}
          />,
          'schema-table-card'
        )}

      {visible.security &&
        renderSection(
          renderSectionHeader(
            t('label.security'),
            contract.security?.inherited
          ),
          <ContractSecurityCard
            previousSecurity={previous.security}
            security={contract.security}
          />,
          'security-card'
        )}

      {visible.semantics &&
        renderSection(
          renderSectionHeader(t('label.semantic-plural')),
          <ContractSemantics
            contractStatus={constraintStatus['semantic']}
            latestContractResults={latestContractResults}
            previousSemantics={previous.semantics}
            semantics={contract.semantics ?? []}
          />,
          'semantics-card'
        )}
    </>
  );
};

export default ContractDetailSections;
