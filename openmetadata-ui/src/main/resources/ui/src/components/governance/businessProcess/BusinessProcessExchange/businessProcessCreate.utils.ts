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
import { TeamType } from '../../../../generated/entity/teams/team';
import {
  createBusinessProcess,
  deleteBusinessProcess,
  getBusinessProcessByFqn,
  getBusinessProcessDocument,
  getBusinessProcessDraft,
  getBusinessProcessLinks,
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
import { patchBusinessProcessLinksInParts } from '../ProcessDesigner/draftLinks.utils';
import { linkKey } from '../ProcessDesigner/ProcessDesigner.utils';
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

export interface ResolvedAssets {
  /** each asset whose entity was found, with the link that names it */
  found: { asset: ImportedAsset; link: ElementLink }[];
  unresolved: ImportedAsset[];
}

/** Finds the entity each imported asset names. */
export const resolveImportedAssets = async (
  assets: ImportedAsset[]
): Promise<ResolvedAssets> => {
  const resolved = await Promise.all(assets.map(resolveAsset));

  return {
    found: resolved.flatMap((item) =>
      item
        ? [
            {
              asset: item.asset,
              link: {
                elementId: item.asset.elementId,
                entity: { id: item.id, type: item.asset.type },
              },
            },
          ]
        : []
    ),
    unresolved: assets.filter((_, i) => !resolved[i]),
  };
};

/** The assets whose links are among `refused`. */
export const refusedAssets = (
  found: ResolvedAssets['found'],
  refused: ElementLink[]
) => {
  const keys = new Set(refused.map(linkKey));

  return found
    .filter(({ link }) => keys.has(linkKey(link)))
    .map(({ asset }) => asset);
};

/**
 * Links imported assets to a draft that already holds the document, as many per request as the
 * server takes. A request the server refuses for a link is halved until the refused links are
 * found, within a request budget; past it, or when a request fails as a whole, every asset of the
 * requests left is reported as refused.
 */
export const linkImportedAssets = async (
  id: string,
  assets: ImportedAsset[]
): Promise<LinkOutcome> => {
  const { found, unresolved } = await resolveImportedAssets(assets);
  const refused: ElementLink[] = [];
  await patchBusinessProcessLinksInParts(
    id,
    { add: found.map(({ link }) => link) },
    { onRefused: ({ add = [] }) => refused.push(...add) }
  );

  return { unresolved, refused: refusedAssets(found, refused) };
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

/** The server accepts a user or a Group team as an owner, so a team of any other type resolves to nothing. */
const resolveOwner = async (
  name?: string
): Promise<EntityReference | undefined> => {
  if (!name) {
    return undefined;
  }
  const team = await getTeamByName(name).catch(() => undefined);
  if (team?.teamType === TeamType.Group) {
    return { id: team.id, type: 'team' };
  }

  return getUserByName(name).then(
    (user) => ({ id: user.id, type: 'user' }),
    () => undefined
  );
};

/** What an import could not apply, which the import dialog shows. */
export interface ImportReport extends LinkOutcome {
  /** the owner the file names that the draft did not get: no user or Group team has that name */
  unresolvedOwner?: string;
}

export const hasImportIssues = ({
  unresolved,
  refused,
  unresolvedOwner,
}: ImportReport) =>
  unresolved.length + refused.length > 0 || unresolvedOwner !== undefined;

export interface ImportOutcome extends ImportReport {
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

  return {
    businessProcess,
    ...links,
    unresolvedOwner: imported.owner && !owner ? imported.owner : undefined,
  };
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
      fields: 'tags,domains,owners',
    }),
    loadSourceXml(source.id, newBusinessProcessXml(options.startEventName)),
  ]);
  const businessProcess = await createBusinessProcessDraft({
    displayName: copyDisplayName(source.displayName || source.name),
    description: full.description,
    domain: full.domains?.[0]?.fullyQualifiedName,
    // The copier stays an owner: an unowned draft is not editable or publishable by a non-admin.
    // Inherited owners are left out so the copy keeps following its domain.
    owners: [
      options.owner,
      ...(full.owners ?? []).filter(
        ({ id, inherited }) => !inherited && id !== options.owner.id
      ),
    ],
    name: `${source.name}Copy`,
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
  const byKey = new Map(copyable.map((link) => [linkKey(link), link]));
  await patchBusinessProcessLinksInParts(
    businessProcess.id,
    {
      add: copyable.map(({ elementId, entity }) => ({
        elementId,
        entity: { id: entity.id, type: entity.type },
      })),
    },
    {
      onRefused: ({ add = [] }) =>
        failed.push(...add.map((link) => byKey.get(linkKey(link)) ?? link)),
    }
  );

  return { businessProcess, failed, restricted: hiddenLinks };
};
