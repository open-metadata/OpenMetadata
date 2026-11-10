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

import { AxiosError } from 'axios';
import { ElementLink } from '../../../../generated/api/data/businessProcessLinks';
import {
  CreateBusinessProcess,
  EntityReference,
  ProcessCategory,
} from '../../../../generated/api/data/createBusinessProcess';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import {
  createBusinessProcess,
  deleteBusinessProcess,
  getBusinessProcessByFqn,
  getBusinessProcessDocument,
  getBusinessProcessDraft,
  getBusinessProcessLinks,
  patchBusinessProcessLinks,
  putBusinessProcessDraft,
} from '../../../../rest/businessProcessAPI';
import { getDomainByName } from '../../../../rest/domainAPI';
import { getTeamByName } from '../../../../rest/teamsAPI';
import { getUserByName } from '../../../../rest/userAPI';
import {
  addElement,
  blankDiagramXml,
  editXml,
} from '../ProcessCanvas/bpmnEdit.utils';
import { modelChildren } from '../ProcessCanvas/bpmnParse.utils';
import { ImportedAsset, ImportedProcess } from './bpmnImport.utils';

const NAME_PATTERN = /^[A-Za-z_][A-Za-z0-9_.-]{0,255}$/;
const CONFLICT = 409;
const NAME_ATTEMPTS = 3;
const PROCESS_REFERENCES = ['bpmnElement', 'processRef', 'calledElement'];

const randomSuffix = (length: number) =>
  Array.from({ length }, () =>
    Math.floor(Math.random() * 36).toString(36)
  ).join('');

export const randomProcessName = () => `Process_${randomSuffix(8)}`;

export const isProcessName = (name: string | undefined): name is string =>
  NAME_PATTERN.test(name ?? '');

export const copyDisplayName = (displayName: string) => `${displayName} (copy)`;

/** Gives the first process the entity's name and display name and points every reference at the new id. */
export const withProcessIdentity = (
  xml: string,
  identity: { id: string; name: string }
): string =>
  editXml(xml, (doc) => {
    const process = modelChildren(doc.documentElement, 'process')[0];
    const previous = process?.getAttribute('id');
    if (!process || !previous) {
      return;
    }
    process.setAttribute('id', identity.id);
    process.setAttribute('name', identity.name);
    if (previous !== identity.id) {
      doc.querySelectorAll('*').forEach((el) =>
        PROCESS_REFERENCES.forEach((attribute) => {
          if (el.getAttribute(attribute) === previous) {
            el.setAttribute(attribute, identity.id);
          }
        })
      );
    }
  }).xml;

/** A diagram holding one start event. */
export const newBusinessProcessXml = (startEventName: string): string =>
  editXml(blankDiagramXml(), (doc) =>
    addElement(doc, {
      kind: 'startEvent',
      at: { x: 160, y: 200 },
      name: startEventName,
    })
  ).xml;

export interface DraftSeed {
  displayName: string;
  description?: string;
  domain?: string;
  owners: EntityReference[];
  category?: ProcessCategory;
  tags?: CreateBusinessProcess['tags'];
  /** the entity name to try first; a taken or invalid one is replaced by a generated name */
  name?: string;
  xml: string;
}

const statusOf = (error: unknown) => (error as AxiosError).response?.status;

const createUnderFreeName = async (seed: DraftSeed) => {
  for (let attempt = 1; ; attempt++) {
    const base = isProcessName(seed.name) ? seed.name : randomProcessName();
    const name = attempt === 1 ? base : `${base}_${randomSuffix(4)}`;
    try {
      return await createBusinessProcess({
        name,
        displayName: seed.displayName,
        description: seed.description,
        domains: seed.domain ? [seed.domain] : undefined,
        owners: seed.owners,
        processCategory: seed.category ?? ProcessCategory.Core,
        tags: seed.tags,
      });
    } catch (error) {
      if (statusOf(error) !== CONFLICT || attempt === NAME_ATTEMPTS) {
        throw error;
      }
    }
  }
};

/**
 * Creates a business process and saves `seed.xml` as its draft; a draft that
 * cannot be saved takes the new entity with it.
 */
export const createBusinessProcessDraft = async (
  seed: DraftSeed
): Promise<BusinessProcess> => {
  const businessProcess = await createUnderFreeName(seed);
  try {
    await putBusinessProcessDraft(
      businessProcess.id,
      withProcessIdentity(seed.xml, {
        id: businessProcess.name,
        name: seed.displayName,
      })
    );
  } catch (error) {
    await deleteBusinessProcess(businessProcess.id, true).catch(() => null);

    throw error;
  }

  return businessProcess;
};

export interface LinkOutcome {
  /** no entity with that name and type exists, or the caller cannot see it */
  unresolved: ImportedAsset[];
  /** the server refused the link: no EditLineage on the target, or the element is not in the draft */
  refused: ImportedAsset[];
}

const resolveAsset = async (asset: ImportedAsset) => {
  const { getEntityByFqnUtil } = await import(
    '../../../../utils/EntityByFqnUtils'
  );
  try {
    const entity = await getEntityByFqnUtil(
      asset.type,
      asset.fullyQualifiedName
    );

    return entity?.id ? { asset, id: entity.id } : undefined;
  } catch {
    return undefined;
  }
};

const wait = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

/**
 * Links imported assets to a draft. A change that fails as a whole is retried one link at a time to
 * learn which ones the server refuses; `retries` waits `retryAfterMs` and tries the refused ones again,
 * for a draft that is still being saved.
 */
export const linkImportedAssets = async (
  id: string,
  assets: ImportedAsset[],
  options: { retries?: number; retryAfterMs?: number } = {}
): Promise<LinkOutcome> => {
  const resolved = await Promise.all(assets.map(resolveAsset));
  const unresolved = assets.filter((_, i) => !resolved[i]);
  let pending = resolved.flatMap((r) => r ?? []);
  const patch = (items: typeof pending) =>
    patchBusinessProcessLinks(id, {
      add: items.map(({ asset, id: entityId }) => ({
        elementId: asset.elementId,
        entity: { id: entityId, type: asset.type },
      })),
    });

  for (let attempt = 0; pending.length > 0; attempt++) {
    try {
      await patch(pending);
      pending = [];
    } catch {
      const failed: typeof pending = [];
      for (const item of pending) {
        await patch([item]).catch(() => failed.push(item));
      }
      pending = failed;
    }
    if (pending.length === 0 || attempt >= (options.retries ?? 0)) {
      break;
    }
    await wait(options.retryAfterMs ?? 0);
  }

  return { unresolved, refused: pending.map(({ asset }) => asset) };
};

const resolveDomain = async (name?: string) => {
  if (!name) {
    return undefined;
  }
  try {
    return (await getDomainByName(name)).fullyQualifiedName;
  } catch {
    return undefined;
  }
};

const resolveOwner = async (
  name?: string
): Promise<EntityReference | undefined> => {
  if (!name) {
    return undefined;
  }
  try {
    const team = await getTeamByName(name);

    return { id: team.id, type: 'team' };
  } catch {
    return getUserByName(name).then(
      (user) => ({ id: user.id, type: 'user' }),
      () => undefined
    );
  }
};

export interface ImportOutcome extends LinkOutcome {
  businessProcess: BusinessProcess;
}

/**
 * Creates a draft from an imported file and links its assets; the importer
 * stays an owner so the draft is theirs to edit.
 */
export const importAsNewDraft = async (
  imported: ImportedProcess,
  importer: EntityReference,
  fallbackDisplayName: string
): Promise<ImportOutcome> => {
  const [domain, owner] = await Promise.all([
    resolveDomain(imported.domain),
    resolveOwner(imported.owner),
  ]);
  const businessProcess = await createBusinessProcessDraft({
    name: imported.processId,
    displayName: imported.displayName ?? fallbackDisplayName,
    description: imported.description,
    domain,
    owners: owner && owner.id !== importer.id ? [owner, importer] : [importer],
    category: imported.category,
    xml: imported.xml,
  });
  const links = await linkImportedAssets(businessProcess.id, imported.assets);

  return { businessProcess, ...links };
};

export interface DuplicateOutcome {
  businessProcess: BusinessProcess;
  /** visible links that could not be copied */
  failed: ElementLink[];
  /** links the caller cannot see, which a copy cannot carry */
  restricted: number;
}

const isForbiddenOrMissing = (error: unknown) =>
  [403, 404].includes(statusOf(error) ?? 0);

/** The source's draft when the caller may read it, else what it published. */
export const loadSourceXml = async (id: string, fallbackXml: string) => {
  try {
    const { xml } = await getBusinessProcessDraft(id);
    if (xml) {
      return { xml, scope: 'draft' as const };
    }
  } catch (error) {
    if (!isForbiddenOrMissing(error)) {
      throw error;
    }
  }
  try {
    return {
      xml: await getBusinessProcessDocument(id),
      scope: 'published' as const,
    };
  } catch (error) {
    if (!isForbiddenOrMissing(error)) {
      throw error;
    }

    return { xml: fallbackXml, scope: 'published' as const };
  }
};

export const duplicateBusinessProcess = async (
  source: Pick<BusinessProcess, 'id' | 'fullyQualifiedName' | 'name'> & {
    displayName?: string;
  },
  options: { owner: EntityReference; startEventName: string }
): Promise<DuplicateOutcome> => {
  const [full, { xml, scope }] = await Promise.all([
    getBusinessProcessByFqn(source.fullyQualifiedName ?? source.name, {
      fields: 'tags,domains',
    }),
    loadSourceXml(source.id, newBusinessProcessXml(options.startEventName)),
  ]);
  const businessProcess = await createBusinessProcessDraft({
    displayName: copyDisplayName(source.displayName || source.name),
    description: full.description,
    domain: full.domains?.[0]?.fullyQualifiedName,
    owners: [options.owner],
    category: full.processCategory as ProcessCategory | undefined,
    tags: full.tags,
    xml,
  });
  const { links, hiddenLinks } = await getBusinessProcessLinks(
    source.id,
    scope
  );
  const copyable = links.filter(
    ({ dangling, deleted }) => !dangling && !deleted
  );
  const failed: ElementLink[] = [];
  const patch = (items: ElementLink[]) =>
    patchBusinessProcessLinks(businessProcess.id, {
      add: items.map(({ elementId, entity }) => ({
        elementId,
        entity: { id: entity.id, type: entity.type },
      })),
    });
  if (copyable.length > 0) {
    await patch(copyable).catch(async () => {
      for (const link of copyable) {
        await patch([link]).catch(() => failed.push(link));
      }
    });
  }

  return { businessProcess, failed, restricted: hiddenLinks };
};
