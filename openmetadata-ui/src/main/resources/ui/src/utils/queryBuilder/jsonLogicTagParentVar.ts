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
import { isEqual } from 'lodash';
import { EntityReferenceFields } from '../../enums/AdvancedSearch.enum';
import { TagSource } from '../../generated/type/tagLabel';
import { asPair, isObject, singleEntry } from './jsonLogicNegation';
import { isVar } from './jsonLogicTierVar';

// "Classification Any in PII" and "Glossary Any in Business" ask whether the asset carries a tag from that
// classification or a term from that glossary. A serialized entity has no such property, so RAQB's
// `in(var <field>, [parents])` is saved as plain JSON Logic over the asset's tag labels and folded back on load:
//
//   some(tags, and[ source == "Classification", or[ substr(tagFQN, 0, len("PII.")) == "PII.", ... ] ])
//
// The `source` check keeps a classification and a glossary that share a name apart; the FQN prefix includes the
// trailing dot so `PII` does not match `PIIExtended.Email`, and covers nested tags and terms. "Not in" is RAQB's
// `!in(...)`, so it becomes `!some(...)`: no tag from any of the parents, true for an untagged asset.

const PARENT_SOURCES: Record<string, TagSource> = {
  [EntityReferenceFields.TAG_CLASSIFICATION]: TagSource.Classification,
  [EntityReferenceFields.TERM_GLOSSARY]: TagSource.Glossary,
};

const TAGS_VAR = 'tags';
const SOURCE_VAR = 'source';
const TAG_FQN_VAR = 'tagFQN';
const FQN_SEPARATOR = '.';

type JsonLogicNode = Record<string, unknown>;

const operandsOf = (node: unknown, operator: string): unknown[] | undefined => {
  const [key, args] = singleEntry(node) ?? [];

  return key === operator && Array.isArray(args) ? args : undefined;
};

const prefixCondition = (parent: string): JsonLogicNode => {
  const prefix = `${parent}${FQN_SEPARATOR}`;

  return {
    '==': [{ substr: [{ var: TAG_FQN_VAR }, 0, prefix.length] }, prefix],
  };
};

// The parent whose `prefixCondition` is exactly `node`; a hand-edited length or missing separator is not read back.
const parentOfPrefixCondition = (node: unknown): string | undefined => {
  const [, prefix] = asPair(operandsOf(node, '==')) ?? [];
  const parent =
    typeof prefix === 'string' && prefix.endsWith(FQN_SEPARATOR)
      ? prefix.slice(0, -FQN_SEPARATOR.length)
      : '';

  return parent && isEqual(node, prefixCondition(parent)) ? parent : undefined;
};

const toTagsCondition = (field: string, parents: string[]): JsonLogicNode => ({
  some: [
    { var: TAGS_VAR },
    {
      and: [
        { '==': [{ var: SOURCE_VAR }, PARENT_SOURCES[field]] },
        { or: parents.map(prefixCondition) },
      ],
    },
  ],
});

const fieldOfSource = (node: unknown): string | undefined => {
  const [variable, source] = asPair(operandsOf(node, '==')) ?? [];

  return isVar(variable, SOURCE_VAR)
    ? Object.keys(PARENT_SOURCES).find(
        (field) => PARENT_SOURCES[field] === source
      )
    : undefined;
};

const toParentRule = (node: unknown): JsonLogicNode | undefined => {
  const [tags, condition] = asPair(operandsOf(node, 'some')) ?? [];
  const [sourceCheck, anyPrefix] = asPair(operandsOf(condition, 'and')) ?? [];
  const field = isVar(tags, TAGS_VAR) ? fieldOfSource(sourceCheck) : undefined;
  const parents = (operandsOf(anyPrefix, 'or') ?? []).map(
    parentOfPrefixCondition
  );
  const isParentRule =
    field !== undefined &&
    parents.length > 0 &&
    parents.every((parent) => parent !== undefined);

  return isParentRule ? { in: [{ var: field }, parents] } : undefined;
};

const toTagsRule = (node: unknown): JsonLogicNode | undefined => {
  const [variable, parents] = asPair(operandsOf(node, 'in')) ?? [];
  const field = Object.keys(PARENT_SOURCES).find((key) => isVar(variable, key));

  return field && Array.isArray(parents) && parents.length > 0
    ? toTagsCondition(field, parents.map(String))
    : undefined;
};

const mapTree = (
  node: unknown,
  rewrite: (node: unknown) => JsonLogicNode | undefined
): unknown => {
  const rewritten = rewrite(node);
  const visit = (child: unknown) => mapTree(child, rewrite);

  if (rewritten) {
    return rewritten;
  }

  if (Array.isArray(node)) {
    return node.map(visit);
  }

  return isObject(node)
    ? Object.fromEntries(
        Object.entries(node).map(([key, value]) => [key, visit(value)])
      )
    : node;
};

export const rewriteTagParentVarsToTags = (node: unknown): unknown =>
  mapTree(node, toTagsRule);

// Matches only the exact shape `rewriteTagParentVarsToTags` writes; any other `some` over tags (a Tags group, a Tier
// rule, a hand-written condition) is left for its own loader.
export const routeTagsToTagParents = (node: unknown): unknown =>
  mapTree(node, toParentRule);
