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
import type { TFunction } from 'i18next';
import {
  Consequence,
  ImpactResult,
} from '../../../generated/api/lineage/lineageAnswer';
import {
  ImpactGroup,
  ImpactSort,
  LineageChange,
  UnmappedEdges,
} from '../../../generated/api/lineage/lineageQuery';
import { Source } from '../../../generated/type/entityLineage';
import { EntityType } from '../../../enums/entity.enum';

type BadgeColor = 'error' | 'warning' | 'gray' | 'brand';

export const getResultLabels = (
  t: TFunction
): Record<ImpactResult, string> => ({
  [ImpactResult.Affected]: t('label.impacted'),
  [ImpactResult.PossiblyAffected]: t('label.impact-possibly-affected'),
  [ImpactResult.NoRecordedUse]: t('label.impact-no-recorded-use'),
});

export const RESULT_COLORS: Record<ImpactResult, BadgeColor> = {
  [ImpactResult.Affected]: 'error',
  [ImpactResult.PossiblyAffected]: 'warning',
  [ImpactResult.NoRecordedUse]: 'gray',
};

export const getConsequenceLabels = (
  t: TFunction
): Record<Consequence, string> => ({
  [Consequence.Affected]: t('label.impacted'),
  [Consequence.Breaks]: t('label.impact-breaks'),
  [Consequence.LosesSource]: t('label.impact-loses-source'),
  [Consequence.NeedsChecking]: t('label.impact-needs-checking'),
  [Consequence.Stale]: t('label.stale'),
  [Consequence.ValuesChange]: t('label.impact-values-change'),
});

const toOptions = (labels: Record<string, string>) =>
  Object.entries(labels).map(([value, label]) => ({ value, label }));

export const getResultOptions = (t: TFunction) => toOptions(getResultLabels(t));

export const getChangeOptions = (t: TFunction) =>
  toOptions({
    [LineageChange.Unspecified]: t('label.impact-change-unspecified'),
    [LineageChange.DeleteAsset]: t('label.impact-change-delete-asset'),
    [LineageChange.DropColumn]: t('label.impact-change-drop-column'),
    [LineageChange.ChangeColumnType]: t('label.impact-change-column-type'),
    [LineageChange.ChangeCalculation]: t('label.impact-change-calculation'),
    [LineageChange.BadLoad]: t('label.impact-change-bad-load'),
  });

export const getSortOptions = (t: TFunction) =>
  toOptions({
    [ImpactSort.Depth]: t('label.depth'),
    [ImpactSort.Name]: t('label.name'),
    [ImpactSort.Result]: t('label.result'),
    [ImpactSort.Tier]: t('label.tier'),
    [ImpactSort.Usage]: t('label.usage'),
    [ImpactSort.FurtherAssets]: t('label.impact-assets-behind'),
  });

export const getGroupOptions = (t: TFunction) =>
  toOptions({
    [ImpactGroup.EntityType]: t('label.type'),
    [ImpactGroup.Owner]: t('label.owner-plural'),
    [ImpactGroup.Domain]: t('label.domain-plural'),
    [ImpactGroup.DataProduct]: t('label.data-product'),
    [ImpactGroup.Service]: t('label.service'),
    [ImpactGroup.ServiceType]: t('label.service-type'),
    [ImpactGroup.Database]: t('label.database'),
    [ImpactGroup.DatabaseSchema]: t('label.schema'),
    [ImpactGroup.Tier]: t('label.tier'),
    [ImpactGroup.Tag]: t('label.tag-plural'),
    [ImpactGroup.GlossaryTerm]: t('label.glossary-term'),
    [ImpactGroup.Certification]: t('label.certification'),
    [ImpactGroup.Depth]: t('label.depth'),
    [ImpactGroup.Result]: t('label.result'),
  });

export const getUnmappedOptions = (t: TFunction) =>
  toOptions({
    [UnmappedEdges.PossiblyAffected]: t('label.impact-possibly-affected'),
    [UnmappedEdges.Affected]: t('label.impacted'),
    [UnmappedEdges.Hide]: t('label.hide'),
  });

/** What a connector can report an edge as. The server counts the rest itself. */
export const SOURCE_OPTIONS = Object.values(Source)
  .filter((source) => source !== Source.ChildAssets)
  .map((source) => ({ value: source, label: source }));

export const ASSET_TYPE_OPTIONS = [
  EntityType.TABLE,
  EntityType.TOPIC,
  EntityType.DASHBOARD,
  EntityType.CHART,
  EntityType.DASHBOARD_DATA_MODEL,
  EntityType.PIPELINE,
  EntityType.STORED_PROCEDURE,
  EntityType.MLMODEL,
  EntityType.CONTAINER,
  EntityType.SEARCH_INDEX,
  EntityType.API_ENDPOINT,
  EntityType.METRIC,
];

export const DEPTH_OPTIONS = ['1', '2', '3', '5', '10', '25'];
