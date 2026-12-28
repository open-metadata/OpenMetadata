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

import { Badge, Box, Typography } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import {
  Effect,
  Rule,
} from '../../../../../../generated/entity/policies/policy';
import { getPluralizeEntityName } from '../../../../../../utils/EntityNameUtils';
import { operationLabel } from './PermissionMatrix.utils';

import type { TFunction } from 'i18next';

export function conditionDescription(condition: string, t: TFunction) {
  if (condition === 'isTaskFiler()') {
    return t('label.access-filed-condition');
  }
  if (/^isTaskAssignee\(\)\s*\|\|\s*isTaskReviewer\(\)$/.test(condition)) {
    return t('label.access-assigned-review-condition');
  }
  if (condition === 'isOwner()') {
    return t('label.debug-owner-condition');
  }
  const excludedDomain = /^!\s*matchAnyDomain\('([^']+)'\)$/.exec(condition);
  if (excludedDomain) {
    return t('label.access-outside-domain', { name: excludedDomain[1] });
  }
  // Keep unfamiliar expressions verbatim, especially negations and mixed conjunctions.
  const domain =
    /^matchAnyDomain\('([^']+)'\)(?:\s*&&\s*matchAnyTag\('([^']+)'\))?$/.exec(
      condition
    );
  if (!domain) {
    return condition;
  }
  const location = t('label.debug-domain-condition', { name: domain[1] });

  return domain[2]
    ? location + ' ' + t('label.debug-tag-condition', { name: domain[2] })
    : location;
}

function joinLabels(list: string[], t: TFunction) {
  return list.length < 2
    ? list.join('')
    : list.slice(0, -1).join(', ') +
        ' ' +
        t('label.and-lowercase') +
        ' ' +
        list[list.length - 1];
}

function describeScope(rule: Rule, t: TFunction, includeCondition = true) {
  const assets = rule.resources.map((resource) => {
    if (resource === 'task' || resource === 'conversation') {
      return t('label.' + resource + '-plural').toLocaleLowerCase();
    }
    if (resource === 'contextMemory') {
      return t('label.access-memories');
    }
    if (resource.toLowerCase() === 'all') {
      return t('label.access-any-asset').toLocaleLowerCase();
    }

    return (getPluralizeEntityName(resource) || resource).toLocaleLowerCase();
  });

  const label = assets.length
    ? joinLabels(assets, t)
    : t('label.access-unpicked');

  return includeCondition && rule.condition
    ? label + ', ' + conditionDescription(rule.condition, t)
    : label;
}

export function describeRule(
  rule: Rule,
  t: TFunction,
  includeEffect = true,
  additionalScopes: Rule[] = []
) {
  const operations = rule.operations.map((op) => {
    if (
      rule.resources.length === 1 &&
      rule.resources[0] === 'task' &&
      (op === 'ResolveTask' || op === 'CloseTask')
    ) {
      return t(
        op === 'ResolveTask' ? 'label.resolve' : 'label.close'
      ).toLocaleLowerCase();
    }
    if (op === 'EditCertification') {
      return t('label.access-certify-action');
    }
    if (op === 'CreateTask') {
      return t('label.access-file-task');
    }
    if (op === 'ViewAll') {
      return t('label.debug-view-all');
    }
    const label =
      op === 'ViewSampleData' ? t('label.debug-sample') : operationLabel(op, t);

    return label.toLocaleLowerCase();
  });
  const multiple = additionalScopes.length > 0;
  const assets = joinLabels(
    [
      describeScope(rule, t, multiple),
      ...additionalScopes.map(
        (scope) => t('label.on-lowercase') + ' ' + describeScope(scope, t)
      ),
    ],
    t
  );
  const createOnly =
    rule.operations.length === 1 &&
    rule.operations[0] === 'Create' &&
    !rule.resources.includes('all');
  const summary =
    createOnly && !multiple && rule.resources.length
      ? t('label.create-entity', { entity: assets }).toLocaleLowerCase()
      : t('label.access-rule-sentence', {
          operations: joinLabels(operations, t),
          assets,
        });
  const effect =
    rule.effect === 'allow' ? 'label.debug-can' : 'label.debug-cannot';

  const text = includeEffect ? t(effect, { summary }) : summary;

  return !multiple && rule.condition
    ? text + ', ' + conditionDescription(rule.condition, t)
    : text;
}

export function RuleSentence({
  rule,
  showDescription = true,
  additionalScopes,
}: {
  rule: Rule;
  showDescription?: boolean;
  additionalScopes?: Rule[];
}) {
  const { t } = useTranslation();
  const allow = rule.effect === Effect.Allow;

  return (
    <Box
      align={showDescription ? 'start' : 'center'}
      className="tw:min-w-0 tw:flex-1"
      gap={3}>
      <Badge
        className={showDescription ? 'tw:mt-1 tw:shrink-0' : 'tw:shrink-0'}
        color={allow ? 'success' : 'error'}
        size="sm"
        type="color">
        {t(allow ? 'label.access-can' : 'label.access-cannot')}
      </Badge>
      <Box
        className={
          showDescription
            ? 'tw:min-w-0 tw:flex-1 tw:pt-1'
            : 'tw:min-w-0 tw:flex-1'
        }
        direction="col">
        <Typography className="tw:text-primary tw:break-words" size="text-sm">
          {describeRule(rule, t, false, additionalScopes)}
        </Typography>
        {showDescription && rule.description && (
          <Typography className="tw:text-tertiary" size="text-xs">
            {rule.description}
          </Typography>
        )}
      </Box>
    </Box>
  );
}
