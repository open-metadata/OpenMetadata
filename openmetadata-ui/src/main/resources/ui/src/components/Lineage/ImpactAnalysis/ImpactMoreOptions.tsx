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
  FilterSelect,
  SlideoutMenu,
  Toggle,
  Typography,
} from '@openmetadata/ui-core-components';
import { useMemo, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import {
  UnmappedEdges,
  type ImpactResult,
} from '../../../generated/api/lineage/lineageQuery';
import entityUtilClassBase from '../../../utils/EntityUtilClassBase';
import {
  ASSET_TYPE_OPTIONS,
  getResultOptions,
  getUnmappedOptions,
  SOURCE_OPTIONS,
} from './ImpactAnalysis.constants';
import type { ImpactOptions } from './ImpactAnalysis.types';
import { DEFAULT_IMPACT_OPTIONS } from './ImpactAnalysis.utils';
import LineageAssetSelect from './LineageAssetSelect';

interface ImpactMoreOptionsProps {
  isOpen: boolean;
  options: ImpactOptions;
  onChange: (changes: Partial<ImpactOptions>) => void;
  onClose: () => void;
}

const Field = ({ label, children }: { label: string; children: ReactNode }) => (
  <Box direction="col" gap={2}>
    <Typography size="text-sm" weight="medium">
      {label}
    </Typography>
    {children}
  </Box>
);

const {
  results,
  endpointsOnly,
  failingTests,
  includeDeleted,
  withoutColumns,
  sources,
  stopAt,
  passThrough,
} = DEFAULT_IMPACT_OPTIONS;

const ImpactMoreOptions = ({
  isOpen,
  options,
  onChange,
  onClose,
}: ImpactMoreOptionsProps) => {
  const { t } = useTranslation();
  const typeOptions = useMemo(
    () =>
      ASSET_TYPE_OPTIONS.map((type) => ({
        value: type,
        label: entityUtilClassBase.getFormattedEntityType(type),
      })),
    []
  );
  const reset = () =>
    onChange({
      results,
      endpointsOnly,
      failingTests,
      includeDeleted,
      withoutColumns,
      sources,
      stopAt,
      passThrough,
      through: undefined,
      avoiding: undefined,
    });

  return (
    <SlideoutMenu
      aria-label={t('label.advanced')}
      isOpen={isOpen}
      width={420}
      onOpenChange={(open) => !open && onClose()}>
      <SlideoutMenu.Header title={t('label.advanced')} onClose={onClose} />
      <SlideoutMenu.Content>
        <Toggle
          data-testid="impact-endpoints-only"
          isSelected={options.endpointsOnly}
          label={t('label.impact-last-assets-only')}
          size="sm"
          onChange={(selected) => onChange({ endpointsOnly: selected })}
        />
        <Toggle
          data-testid="impact-failing-tests"
          isSelected={options.failingTests}
          label={t('label.data-quality-test-failing')}
          size="sm"
          onChange={(selected) => onChange({ failingTests: selected })}
        />
        <Toggle
          data-testid="impact-include-deleted"
          isSelected={options.includeDeleted}
          label={t('label.show-deleted')}
          size="sm"
          onChange={(selected) => onChange({ includeDeleted: selected })}
        />
        <Field label={t('label.result-plural')}>
          <FilterSelect
            hideCounts
            data-testid="impact-results"
            label={t('label.result-plural')}
            options={getResultOptions(t)}
            placeholder={t('label.all')}
            selectedValues={options.results}
            triggerVariant="input"
            onChange={(values) =>
              onChange({ results: values as ImpactResult[] })
            }
          />
        </Field>
        <Field label={t('label.impact-unmapped-edges')}>
          <FilterSelect
            hideCounts
            data-testid="impact-unmapped"
            isClearable={false}
            label={t('label.impact-unmapped-edges')}
            options={getUnmappedOptions(t)}
            selectedValues={[options.withoutColumns]}
            selectionMode="single"
            triggerVariant="input"
            onChange={([value]) =>
              onChange({
                withoutColumns:
                  (value as UnmappedEdges) ?? UnmappedEdges.PossiblyAffected,
              })
            }
          />
        </Field>
        <Field label={t('label.source-plural')}>
          <FilterSelect
            hideCounts
            searchable
            data-testid="impact-sources"
            label={t('label.source-plural')}
            options={SOURCE_OPTIONS}
            placeholder={t('label.all')}
            selectedValues={options.sources}
            triggerVariant="input"
            onChange={(values) => onChange({ sources: values })}
          />
        </Field>
        <Field label={t('label.impact-stop-at')}>
          <FilterSelect
            hideCounts
            searchable
            data-testid="impact-stop-at"
            label={t('label.impact-stop-at')}
            options={typeOptions}
            placeholder={t('label.none')}
            selectedValues={options.stopAt}
            triggerVariant="input"
            onChange={(values) => onChange({ stopAt: values })}
          />
        </Field>
        <Field label={t('label.impact-pass-through')}>
          <FilterSelect
            hideCounts
            searchable
            data-testid="impact-pass-through"
            label={t('label.impact-pass-through')}
            options={typeOptions}
            placeholder={t('label.none')}
            selectedValues={options.passThrough}
            triggerVariant="input"
            onChange={(values) => onChange({ passThrough: values })}
          />
        </Field>
        <Field label={t('label.impact-through')}>
          <LineageAssetSelect
            data-testid="impact-through"
            label={t('label.impact-through')}
            value={options.through}
            onChange={(through) => onChange({ through })}
          />
        </Field>
        <Field label={t('label.impact-avoiding')}>
          <LineageAssetSelect
            data-testid="impact-avoiding"
            label={t('label.impact-avoiding')}
            value={options.avoiding}
            onChange={(avoiding) => onChange({ avoiding })}
          />
        </Field>
      </SlideoutMenu.Content>
      <SlideoutMenu.Footer>
        <Box direction="row" justify="end">
          <Button
            color="secondary"
            data-testid="impact-reset-options"
            size="sm"
            onClick={reset}>
            {t('label.reset')}
          </Button>
        </Box>
      </SlideoutMenu.Footer>
    </SlideoutMenu>
  );
};

export default ImpactMoreOptions;
