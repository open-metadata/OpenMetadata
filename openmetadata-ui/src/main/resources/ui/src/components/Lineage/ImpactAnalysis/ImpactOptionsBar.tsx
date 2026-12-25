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
  Button,
  ButtonGroup,
  ButtonGroupItem,
  FilterSelect,
  Typography,
} from '@openmetadata/ui-core-components';
import { Settings01 } from '@openmetadata/ui-core-components/icons';
import { useMemo, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import {
  ImpactGroup,
  ImpactSort,
  LineageChange,
  LineageDirection,
} from '../../../generated/api/lineage/lineageQuery';
import { EImpactLevel } from '../../LineageTable/LineageTable.interface';
import {
  DEPTH_OPTIONS,
  getChangeOptions,
  getGroupOptions,
  getSortOptions,
} from './ImpactAnalysis.constants';
import { ImpactView, type ImpactOptions } from './ImpactAnalysis.types';
import { countMoreOptions } from './ImpactAnalysis.utils';
import ImpactMoreOptions from './ImpactMoreOptions';

interface ImpactOptionsBarProps {
  columnOptions: { value: string; label: string }[];
  options: ImpactOptions;
  onChange: (changes: Partial<ImpactOptions>) => void;
}

/** A chosen value alone, such as "Depth", would not say what it is the value of. */
const LabelledFilter = ({
  label,
  children,
}: {
  label: string;
  children: ReactNode;
}) => (
  <Box align="center" direction="row" gap={1}>
    <Typography className="tw:text-tertiary" size="text-sm">
      {label}
    </Typography>
    {children}
  </Box>
);

const ImpactOptionsBar = ({
  columnOptions,
  options,
  onChange,
}: ImpactOptionsBarProps) => {
  const { t } = useTranslation();
  const [isMoreOpen, setIsMoreOpen] = useState(false);
  const depthOptions = useMemo(
    () => DEPTH_OPTIONS.map((depth) => ({ value: depth, label: depth })),
    []
  );
  const moreOptions = countMoreOptions(options);

  return (
    <Box
      align="center"
      data-testid="impact-options"
      direction="row"
      gap={3}
      wrap="wrap">
      <ButtonGroup
        disallowEmptySelection
        aria-label={t('label.direction')}
        selectedKeys={new Set([options.direction])}
        selectionMode="single"
        size="sm"
        onSelectionChange={(keys) => {
          const [direction] = keys;
          if (direction) {
            onChange({ direction: direction as LineageDirection });
          }
        }}>
        <ButtonGroupItem id={LineageDirection.Upstream}>
          {t('label.upstream')}
        </ButtonGroupItem>
        <ButtonGroupItem id={LineageDirection.Downstream}>
          {t('label.downstream')}
        </ButtonGroupItem>
      </ButtonGroup>
      {columnOptions.length > 0 ? (
        <ButtonGroup
          disallowEmptySelection
          aria-label={t('label.impact-on')}
          selectedKeys={new Set([options.level])}
          selectionMode="single"
          size="sm"
          onSelectionChange={(keys) => {
            const [level] = keys;
            if (level) {
              onChange({ level: level as EImpactLevel });
            }
          }}>
          <ButtonGroupItem id={EImpactLevel.TableLevel}>
            {t('label.asset-plural')}
          </ButtonGroupItem>
          <ButtonGroupItem id={EImpactLevel.ColumnLevel}>
            {t('label.column-plural')}
          </ButtonGroupItem>
        </ButtonGroup>
      ) : null}
      {columnOptions.length > 0 ? (
        <FilterSelect
          bordered
          hideCounts
          searchable
          data-testid="impact-columns"
          label={t('label.impact-changed-columns')}
          options={columnOptions}
          resolveMissingLabel={(column) => column.split('.').pop()}
          selectedValues={options.columns}
          onChange={(columns) => onChange({ columns })}
        />
      ) : null}
      <FilterSelect
        bordered
        hideCounts
        data-testid="impact-change"
        label={t('label.change')}
        options={getChangeOptions(t)}
        selectedValues={
          options.change === LineageChange.Unspecified ? [] : [options.change]
        }
        selectionMode="single"
        onChange={([change]) =>
          onChange({
            change: (change as LineageChange) ?? LineageChange.Unspecified,
          })
        }
      />
      <LabelledFilter label={t('label.depth')}>
        <FilterSelect
          bordered
          hideCounts
          data-testid="impact-depth"
          label={t('label.all')}
          options={depthOptions}
          resolveMissingLabel={(depth) => depth}
          selectedValues={options.toDepth ? [String(options.toDepth)] : []}
          selectionMode="single"
          onChange={([depth]) =>
            onChange({ toDepth: depth ? Number(depth) : undefined })
          }
        />
      </LabelledFilter>
      <LabelledFilter label={t('label.group-by')}>
        <FilterSelect
          bordered
          hideCounts
          data-testid="impact-group-by"
          isClearable={false}
          label={t('label.group-by')}
          options={getGroupOptions(t)}
          selectedValues={[options.groupBy]}
          selectionMode="single"
          onChange={([groupBy]) =>
            onChange({
              groupBy: (groupBy as ImpactGroup) ?? ImpactGroup.EntityType,
            })
          }
        />
      </LabelledFilter>
      {options.view === ImpactView.Table ? (
        <LabelledFilter label={t('label.sort-by')}>
          <FilterSelect
            bordered
            hideCounts
            data-testid="impact-sort"
            isClearable={false}
            label={t('label.sort-by')}
            options={getSortOptions(t)}
            selectedValues={[options.sort]}
            selectionMode="single"
            onChange={([sort]) =>
              onChange({ sort: (sort as ImpactSort) ?? ImpactSort.Depth })
            }
          />
        </LabelledFilter>
      ) : null}
      <Button
        color="secondary"
        data-testid="impact-more-options"
        iconLeading={Settings01}
        size="sm"
        onClick={() => setIsMoreOpen(true)}>
        {moreOptions > 0
          ? `${t('label.advanced')} (${moreOptions})`
          : t('label.advanced')}
      </Button>
      <ImpactMoreOptions
        isOpen={isMoreOpen}
        options={options}
        onChange={onChange}
        onClose={() => setIsMoreOpen(false)}
      />
    </Box>
  );
};

export default ImpactOptionsBar;
