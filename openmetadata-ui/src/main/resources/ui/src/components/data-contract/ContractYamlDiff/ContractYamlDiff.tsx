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
import { Box, Card, Typography } from '@openmetadata/ui-core-components';
import classNames from 'classnames';
import { toString } from 'lodash';
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import type { DataContract } from '../../../generated/entity/data/dataContract';
import { getContractDiffYamlContent } from '../../../utils/DataContract/DataContractUtils';
import {
  ContractYamlHunk,
  ContractYamlLine,
  getContractYamlDiff,
} from '../../../utils/DataContract/DataContractVersionUtils';
import NoDataPlaceholder from '../../common/EmptyPlaceholder/NoDataPlaceholder';

export interface ContractYamlDiffProps {
  contract: DataContract;
  previousContract?: DataContract;
}

const LINE_SIGN: Record<ContractYamlLine['type'], string> = {
  added: '+',
  removed: '−',
  context: ' ',
};

const LINE_CLASS: Record<ContractYamlLine['type'], string> = {
  added: 'tw:bg-utility-success-50 tw:text-utility-success-700',
  removed: 'tw:bg-utility-error-50 tw:text-utility-error-700',
  context: 'tw:text-secondary',
};

const getHunkKey = ({ key, lines: [first] }: ContractYamlHunk) =>
  `${key}-${first?.oldLineNumber}-${first?.newLineNumber}`;

const ContractYamlDiff = ({
  contract,
  previousContract,
}: ContractYamlDiffProps) => {
  const { t } = useTranslation();

  const diff = useMemo(
    () =>
      previousContract
        ? getContractYamlDiff(
            getContractDiffYamlContent(previousContract),
            getContractDiffYamlContent(contract)
          )
        : undefined,
    [contract, previousContract]
  );

  if (!diff || diff.hunks.length === 0) {
    return (
      <div className="tw:relative tw:min-h-60 tw:w-full">
        <NoDataPlaceholder
          data-testid="contract-yaml-diff-empty"
          description={
            diff
              ? t('message.contract-version-no-yaml-change')
              : t('message.contract-first-version-no-compare', {
                  version: toString(contract.version),
                })
          }
        />
      </div>
    );
  }

  return (
    <Card data-testid="contract-yaml-diff">
      <Card.Content>
        <Box align="center" gap={3} wrap="wrap">
          <Typography data-testid="contract-yaml-diff-versions" weight="medium">
            {`v${toString(previousContract?.version)} → v${toString(
              contract.version
            )}`}
          </Typography>
          <Typography
            color="success"
            data-testid="contract-yaml-diff-added-count"
            size="text-sm">
            {`+${diff.added}`}
          </Typography>
          <Typography
            color="danger"
            data-testid="contract-yaml-diff-removed-count"
            size="text-sm">
            {`−${diff.removed}`}
          </Typography>
          <Typography color="secondary" size="text-sm">
            {t('label.unchanged-lines-hidden')}
          </Typography>
        </Box>
        <div className="tw:mt-3 tw:overflow-x-auto tw:font-mono tw:text-xs">
          {diff.hunks.map((hunk) => (
            <section
              aria-label={hunk.key}
              data-testid={`contract-yaml-hunk-${hunk.key}`}
              key={getHunkKey(hunk)}>
              <div className="tw:bg-utility-brand-50 tw:px-3 tw:py-1 tw:text-utility-brand-700">
                {`@@ ${[hunk.key, hunk.columns.join(', ')]
                  .filter(Boolean)
                  .join(' · ')} @@`}
              </div>
              {hunk.lines.map((line) => (
                <div
                  className={classNames(
                    'tw:flex tw:whitespace-pre',
                    LINE_CLASS[line.type]
                  )}
                  data-testid={`contract-yaml-line-${line.type}`}
                  key={`${line.type}-${line.oldLineNumber}-${line.newLineNumber}`}>
                  <span className="tw:w-12 tw:shrink-0 tw:select-none tw:pr-2 tw:text-right tw:text-quaternary">
                    {line.oldLineNumber}
                  </span>
                  <span className="tw:w-12 tw:shrink-0 tw:select-none tw:pr-2 tw:text-right tw:text-quaternary">
                    {line.newLineNumber}
                  </span>
                  <span className="tw:w-6 tw:shrink-0 tw:select-none">
                    {LINE_SIGN[line.type]}
                  </span>
                  <span>{line.text}</span>
                </div>
              ))}
            </section>
          ))}
        </div>
      </Card.Content>
    </Card>
  );
};

export default ContractYamlDiff;
