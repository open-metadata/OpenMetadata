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
import { deepClone } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import {
    DataContract,
    EntityStatus
} from '../../../generated/entity/data/dataContract';
import { EntityReference } from '../../../generated/type/entityReference';
import { ContractServer } from '../fixtures/dataContracts';
import { worker } from '../msw';

/**
 * DataContractRepository.inheritFromParentContract: the parent's contract,
 * pointed at the asset, without its execution state, every part flagged.
 */
const inherit = (
  parent: DataContract,
  entity: EntityReference
): DataContract => {
  const {
    schema: _schema,
    qualityExpectations: _quality,
    testSuite: _suite,
    latestResult: _result,
    ...copy
  } = deepClone(parent) as DataContract;

  return {
    ...copy,
    entity,
    entityStatus: EntityStatus.Draft,
    inherited: true,
    ...(copy.termsOfUse && {
      termsOfUse: { ...copy.termsOfUse, inherited: true },
    }),
    ...(copy.sla && { sla: { ...copy.sla, inherited: true } }),
    ...(copy.security && { security: { ...copy.security, inherited: true } }),
    ...(copy.semantics && {
      semantics: copy.semantics.map((rule) => ({ ...rule, inherited: true })),
    }),
  };
};

/**
 * DataContractRepository.mergeContracts: the asset's own parts win; what it
 * leaves out comes from the parent, flagged; parent rules the asset does not
 * name come first.
 */
const merge = (own: DataContract, parent: DataContract): DataContract => {
  const parentRules = (parent.semantics ?? [])
    .filter((rule) => !own.semantics?.some((r) => r.name === rule.name))
    .map((rule) => ({ ...rule, inherited: true }));

  return {
    ...deepClone(own),
    termsOfUse:
      own.termsOfUse ??
      (parent.termsOfUse && { ...parent.termsOfUse, inherited: true }),
    sla: own.sla ?? (parent.sla && { ...parent.sla, inherited: true }),
    security:
      own.security ??
      (parent.security && { ...parent.security, inherited: true }),
    semantics: parent.semantics
      ? [...parentRules, ...(own.semantics ?? [])]
      : own.semantics,
  };
};

export interface InheritanceServer {
  /** Each `POST /dataContracts/entity/validate`: its entity id and type. */
  entityValidations: string[];
}

/**
 * Answers the asset's contract the way `GET /dataContracts/entity` does when
 * it belongs to a data product (or a schema) with an approved contract: the
 * asset's own contract merged with `parent`, or `parent` alone, inherited.
 * Writes still go through `server` (serveDataContracts), which holds the
 * asset's own contract. DataContractInheritanceIT pins the real answers.
 */
export const serveInheritedContract = (
  server: ContractServer,
  entity: EntityReference,
  parent: DataContract
): InheritanceServer => {
  const inheritance: InheritanceServer = { entityValidations: [] };
  const answer = () => {
    const own = server.current();

    return own ? merge(own, parent) : inherit(parent, entity);
  };

  worker.use(
    http.get('/api/v1/dataContracts/entity', () => HttpResponse.json(answer())),
    http.post('/api/v1/dataContracts/entity/validate', ({ request }) => {
      const params = new URL(request.url).searchParams;
      inheritance.entityValidations.push(
        `${params.get('entityType')}:${params.get('entityId')}`
      );

      return HttpResponse.json({});
    })
  );

  return inheritance;
};
