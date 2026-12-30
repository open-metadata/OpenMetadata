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
import { applyPatch, deepClone, Operation } from 'fast-json-patch';
import { load } from 'js-yaml';
import { get } from 'lodash';
import { http, HttpResponse } from 'msw';
import { CreateDataContract } from '../../../generated/api/data/createDataContract';
import {
  ContractSLA,
  DataContract,
  EntityStatus,
} from '../../../generated/entity/data/dataContract';
import {
  ContractExecutionStatus,
  DataContractResult,
} from '../../../generated/entity/datacontract/dataContractResult';
import { EntityReference } from '../../../generated/type/entityReference';
import { EMPTY_LIST, worker } from '../msw';
import { SearchCorpus } from './search';

export const CONTRACT_ID = '0a8f0c1e-0000-4000-8000-00000000c001';
const RESULT_ID = '0a8f0c1e-0000-4000-8000-00000000c101';

/** What the page sent to the data contract API, in order. */
export interface ContractServer {
  /** The contract the server holds now, or none. */
  current: () => DataContract | undefined;
  creates: CreateDataContract[];
  patches: Operation[][];
  /** Each hard DELETE's contract id. */
  deletes: string[];
  validations: string[];
  /** Each ODCS / native YAML import: the route, its query and its body. */
  imports: { path: string; params: URLSearchParams; body: string }[];
  /** Each export: the route and its query. */
  exports: { path: string; params: URLSearchParams }[];
  /** Replaces the stored contract, e.g. to seed a saved one. */
  replace: (next: DataContract | undefined) => void;
  /** Sets the result the next validation run reports. */
  setLatestResult: (result: DataContractResult | undefined) => void;
}

/**
 * DataContractRepository.setFullyQualifiedName: `<entity fqn>.dataContract_<name>`.
 * The entity reference the server returns carries the entity's own fqn.
 */
const toStored = (
  create: CreateDataContract,
  entity: EntityReference
): DataContract => ({
  ...(create as unknown as DataContract),
  id: CONTRACT_ID,
  entity,
  fullyQualifiedName: `${entity.fullyQualifiedName}.dataContract_${create.name}`,
  // CreateDataContract carries terms of use as a string; the entity wraps it.
  termsOfUse:
    typeof create.termsOfUse === 'string'
      ? { content: create.termsOfUse }
      : create.termsOfUse,
  entityStatus: create.entityStatus ?? EntityStatus.Draft,
  version: 0.1,
  updatedAt: 1_767_225_600_000,
  updatedBy: 'admin',
  deleted: false,
});

/** A result with the given semantics outcome, as DataContractRepository writes it. */
export const contractResult = (
  fqn: string,
  status: ContractExecutionStatus,
  semantics?: { passed: number; failed: number }
): DataContractResult => ({
  id: RESULT_ID,
  dataContractFQN: fqn,
  timestamp: 1_767_225_600_000,
  contractExecutionStatus: status,
  ...(semantics && {
    semanticsValidation: {
      ...semantics,
      total: semantics.passed + semantics.failed,
      failedRules: [],
    },
  }),
});

interface OdcsDocument {
  name?: string;
  description?: { purpose?: string };
  slaProperties?: { property: string; value: string; unit: string }[];
}

/**
 * The fields an ODCS import maps that the tab shows (ODCSConverter): the
 * name, the purpose as the description and the freshness, latency and
 * retention SLA properties.
 */
const fromOdcs = (yaml: string): Partial<DataContract> => {
  const odcs = load(yaml) as OdcsDocument;
  const sla = Object.fromEntries(
    (odcs.slaProperties ?? []).map(({ property, value, unit }) => {
      const amount = Number(value);

      return [
        property,
        {
          freshness: ['refreshFrequency', { interval: amount, unit }],
          latency: ['maxLatency', { value: amount, unit }],
          retention: ['retention', { period: amount, unit }],
        }[property],
      ];
    })
  );
  const slaFields = Object.fromEntries(
    Object.values(sla).filter(Boolean) as [string, unknown][]
  ) as ContractSLA;

  return {
    name: odcs.name,
    displayName: odcs.name,
    description: odcs.description?.purpose,
    ...(Object.keys(slaFields).length > 0 && { sla: slaFields }),
  };
};

/**
 * Serves `/api/v1/dataContracts/*` for one entity the way DataContractResource
 * does: GET by entity answers 404 until a contract exists, POST creates it,
 * PATCH applies the JSON patch, DELETE (hard) removes it, the ODCS and native
 * YAML imports store what they parse. Records every write for assertions.
 */
export const serveDataContracts = (
  entity: EntityReference,
  initial?: DataContract
): ContractServer => {
  let stored = initial && deepClone(initial);
  let latest: DataContractResult | undefined;
  const server: ContractServer = {
    current: () => stored,
    creates: [],
    patches: [],
    deletes: [],
    validations: [],
    imports: [],
    exports: [],
    replace: (next) => {
      stored = next && deepClone(next);
    },
    setLatestResult: (result) => {
      latest = result;
    },
  };
  const notFound = () =>
    HttpResponse.json(
      { code: 404, message: `dataContract for ${entity.id} not found` },
      { status: 404 }
    );
  const recordImport = async (request: Request) => {
    const url = new URL(request.url);
    const body = await request.text();
    server.imports.push({ path: url.pathname, params: url.searchParams, body });

    return body;
  };

  worker.use(
    http.get('/api/v1/dataContracts/entity', () =>
      stored ? HttpResponse.json(stored) : notFound()
    ),
    // Edit diffs against the stored contract, read by id; the entity view can carry the parent's
    // status and description, so it is not what a patch applies to.
    http.get('/api/v1/dataContracts/:id', ({ params }) =>
      stored?.id === params.id ? HttpResponse.json(stored) : notFound()
    ),
    http.post('/api/v1/dataContracts', async ({ request }) => {
      const create = (await request.json()) as CreateDataContract;
      server.creates.push(create);
      stored = toStored(create, entity);

      return HttpResponse.json(stored, { status: 201 });
    }),
    http.patch('/api/v1/dataContracts/:id', async ({ request }) => {
      const ops = (await request.json()) as Operation[];
      server.patches.push(ops);
      stored = applyPatch(deepClone(stored), ops).newDocument;

      return HttpResponse.json(stored);
    }),
    http.delete('/api/v1/dataContracts/:id', ({ params }) => {
      server.deletes.push(String(params.id));
      stored = undefined;
      latest = undefined;

      return HttpResponse.json({});
    }),
    // A run stores its result and points the contract's latestResult at it,
    // as DataContractRepository.validateContract does.
    http.post('/api/v1/dataContracts/:id/validate', ({ params }) => {
      server.validations.push(String(params.id));
      if (latest && stored) {
        stored = {
          ...stored,
          latestResult: {
            resultId: latest.id,
            status: latest.contractExecutionStatus,
            timestamp: latest.timestamp,
          },
        };
      }

      return HttpResponse.json(latest ?? {});
    }),
    // The import modal: the server parses an ODCS document's schema objects
    // and reports what an import would keep; both are clean here.
    http.post('/api/v1/dataContracts/odcs/parse/yaml', () =>
      HttpResponse.json({ schemaObjects: [], hasMultipleObjects: false })
    ),
    http.post('/api/v1/dataContracts/odcs/validate/yaml', () =>
      HttpResponse.json({ valid: true })
    ),
    http.post('/api/v1/dataContracts/validate/yaml', () =>
      HttpResponse.json({ valid: true })
    ),
    // A native import is validated as the request Import will send.
    http.post('/api/v1/dataContracts/validate', () =>
      HttpResponse.json({ valid: true })
    ),
    // A new contract from an ODCS document.
    http.post('/api/v1/dataContracts/odcs/yaml', async ({ request }) => {
      const body = await recordImport(request);
      stored = toStored(
        fromOdcs(body) as unknown as CreateDataContract,
        entity
      );

      return HttpResponse.json(stored);
    }),
    // Over an existing contract the contract keeps its id and name
    // (DataContractOdcsImportIT#testODCSYamlMergeKeepsWhatTheUpdateOmits):
    // merge also keeps what the document leaves out, replace drops it
    // (#testODCSReplaceModeClearsPassthrough).
    http.put('/api/v1/dataContracts/odcs/yaml', async ({ request }) => {
      const body = await recordImport(request);
      const mode = new URL(request.url).searchParams.get('mode');
      const {
        name: _name,
        displayName: _displayName,
        ...imported
      } = fromOdcs(body);
      const kept = {
        id: CONTRACT_ID,
        name: stored?.name,
        displayName: stored?.displayName,
        fullyQualifiedName: stored?.fullyQualifiedName,
        entity: stored?.entity ?? entity,
      };
      stored = {
        ...(mode === 'replace' ? {} : stored),
        ...imported,
        ...kept,
      } as DataContract;

      return HttpResponse.json(stored);
    }),
    http.get('/api/v1/dataContracts/:id/odcs/yaml', ({ request }) => {
      const url = new URL(request.url);
      server.exports.push({ path: url.pathname, params: url.searchParams });

      return HttpResponse.text(
        `apiVersion: v3.1.0\nkind: DataContract\nname: ${stored?.name}\n`
      );
    }),
    http.get('/api/v1/dataContracts/:id/results/latest', () =>
      latest ? HttpResponse.json(latest) : notFound()
    ),
    http.get('/api/v1/dataContracts/:id/results/:resultId', () =>
      latest ? HttpResponse.json(latest) : notFound()
    ),
    http.get('/api/v1/dataContracts/:id/results', () =>
      HttpResponse.json(latest ? { data: [latest] } : EMPTY_LIST)
    )
  );

  return server;
};

/**
 * Answers `GET /api/v1/search/aggregate` the way a terms aggregation with an
 * `include` regex and a `top_hits` sub-aggregation does: one bucket per
 * distinct value of `field` among the documents of the requested indexes,
 * each carrying its document, as the query builder's value suggestions read
 * them.
 */
export const serveSuggestions = (corpus: SearchCorpus) =>
  worker.use(
    http.get('/api/v1/search/aggregate', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const field = params.get('field') ?? '';
      const path = field.replace(/\.(keyword|actualCase)$/, '');
      const include = new RegExp(`^${params.get('value') ?? '.*'}$`, 'i');
      const buckets = (params.get('index') ?? '')
        .split(',')
        .flatMap((index) => corpus[index] ?? [])
        .map((doc) => ({ key: String(get(doc, path, '')), doc }))
        .filter(({ key }) => key && include.test(key))
        .map(({ key, doc }) => ({
          key,
          doc_count: 1,
          'top_hits#top': { hits: { hits: [{ _source: doc }] } },
        }));

      return HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: { [`sterms#${field}`]: { buckets } },
      });
    })
  );
