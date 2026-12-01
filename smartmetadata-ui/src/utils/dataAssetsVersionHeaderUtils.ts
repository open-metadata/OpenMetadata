/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

/**
 * Vue port of official DataAssetsVersionHeaderUtils.getDataAssetsVersionHeaderInfo.
 * Returns structured extra-info items; the header renders them with VersionDiffText.
 * Table (and other unlisted types) return an empty list — official default is null.
 */
import type { AssetDetail } from '@/types/api';
import type { ChangeDescription } from '@/api/entities';
import {
  EntityField,
  getDiffByFieldName,
  getChangedEntityName,
  getEntityVersionByField,
  type TextDiffResult,
} from '@/ingestion/versionDiff';
import { getEntityName } from '@/components/shared/profilePictureUtils';

export function getSafeHttpUrl(url?: string): string | undefined {
  if (!url) {
    return undefined;
  }
  try {
    const parsed = new URL(url);
    if (parsed.protocol === 'http:' || parsed.protocol === 'https:') {
      return parsed.toString();
    }
  } catch {
    return undefined;
  }
  return undefined;
}

export type VersionExtraInfoItem =
  | { kind: 'label'; label: string; value: TextDiffResult; dataTestId?: string }
  | { kind: 'link'; value: TextDiffResult; href?: string; text?: string };

function fieldOrPlain(changeDescription: ChangeDescription | undefined, field: string, current: string): TextDiffResult {
  return getEntityVersionByField(changeDescription ?? {}, field, current);
}

function isEmptyDiff(value: TextDiffResult): boolean {
  if (value.type === 'plain') {
    return !value.text;
  }
  return !value.parts.some((part) => part.value);
}

export function getDataAssetsVersionHeaderInfo(
  entityType: string,
  currentVersionData: AssetDetail,
): VersionExtraInfoItem[] {
  const changeDescription = currentVersionData.changeDescription;
  if (entityType === 'topic') {
    const items: VersionExtraInfoItem[] = [];
    const partitions = fieldOrPlain(
      changeDescription,
      EntityField.PARTITIONS,
      currentVersionData.partitions == null ? '' : String(currentVersionData.partitions),
    );
    const replicationFactor = fieldOrPlain(
      changeDescription,
      EntityField.REPLICATION_FACTOR,
      currentVersionData.replicationFactor == null ? '' : String(currentVersionData.replicationFactor),
    );
    if (!isEmptyDiff(partitions)) {
      items.push({ kind: 'label', label: 'label.partition-plural', value: partitions });
    }
    if (!isEmptyDiff(replicationFactor)) {
      items.push({ kind: 'label', label: 'label.replication-factor', value: replicationFactor });
    }
    return items;
  }

  if (entityType === 'pipeline' || entityType === 'dashboard' || entityType === 'chart') {
    const sourceUrl = fieldOrPlain(
      changeDescription,
      EntityField.SOURCE_URL,
      currentVersionData.sourceUrl ? String(currentVersionData.sourceUrl) : '',
    );
    if (isEmptyDiff(sourceUrl)) {
      return [];
    }
    const fieldDiff = getDiffByFieldName(EntityField.SOURCE_URL, changeDescription, true);
    const href = getSafeHttpUrl(currentVersionData.sourceUrl);
    if (!getChangedEntityName(fieldDiff)) {
      return [
        {
          kind: 'link',
          value: { type: 'plain', text: getEntityName(currentVersionData) || currentVersionData.name || '' },
          href,
          text: getEntityName(currentVersionData) || currentVersionData.name || '',
        },
      ];
    }
    return [{ kind: 'link', value: sourceUrl, href }];
  }

  if (entityType === 'metric') {
    const metricType = fieldOrPlain(changeDescription, 'metricType', currentVersionData.metricType ? String(currentVersionData.metricType) : '');
    const unitOfMeasurement = fieldOrPlain(
      changeDescription,
      'unitOfMeasurement',
      currentVersionData.unitOfMeasurement ? String(currentVersionData.unitOfMeasurement) : '',
    );
    const customUnit = fieldOrPlain(
      changeDescription,
      'customUnitOfMeasurement',
      currentVersionData.customUnitOfMeasurement ? String(currentVersionData.customUnitOfMeasurement) : '',
    );
    const displayUnit =
      currentVersionData.unitOfMeasurement === 'Other' && !isEmptyDiff(customUnit) ? customUnit : unitOfMeasurement;
    const granularity = fieldOrPlain(
      changeDescription,
      'granularity',
      currentVersionData.granularity ? String(currentVersionData.granularity) : '',
    );
    const items: VersionExtraInfoItem[] = [];
    if (!isEmptyDiff(metricType)) {
      items.push({ kind: 'label', label: 'label.metric-type', value: metricType, dataTestId: 'metric-type-version-info' });
    }
    if (!isEmptyDiff(displayUnit)) {
      items.push({
        kind: 'label',
        label: 'label.unit-of-measurement',
        value: displayUnit,
        dataTestId: 'unit-of-measurement-version-info',
      });
    }
    if (!isEmptyDiff(granularity)) {
      items.push({ kind: 'label', label: 'label.granularity', value: granularity, dataTestId: 'granularity-version-info' });
    }
    return items;
  }

  return [];
}
