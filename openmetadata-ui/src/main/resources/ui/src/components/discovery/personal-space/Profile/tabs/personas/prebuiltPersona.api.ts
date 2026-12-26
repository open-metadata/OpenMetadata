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

import { cloneDeep, noop } from 'lodash';
import { EntityType } from '../../../../../../enums/entity.enum';
import { Document } from '../../../../../../generated/entity/docStore/document';
import { Persona } from '../../../../../../generated/entity/teams/persona';
import { EntityReference } from '../../../../../../generated/entity/type';
import {
  createDocument,
  getDocumentByFQN,
} from '../../../../../../rest/DocStoreAPI';
import { deleteEntity } from '../../../../../../rest/miscAPI';
import { createPersona } from '../../../../../../rest/PersonaAPI';
import { personaDocFqn } from '../../../../../../rest/queries/docStoreQuery';
import { patchTeamDetail } from '../../../../../../rest/teamsAPI';
import { savePersonaDocument } from './customize/customizeEditor.utils';
import {
  copyLayoutData,
  getCopyName,
  prebuiltLayoutFqn,
} from './prebuiltPersona.utils';

/** Writes the shipped layout over the persona's own one. */
export const resetToShippedLayout = async (
  personaFqn: string
): Promise<Document> => {
  const [current, shipped] = await Promise.all([
    getDocumentByFQN(`${EntityType.PERSONA}.${personaFqn}`),
    getDocumentByFQN(prebuiltLayoutFqn(personaFqn)),
  ]);

  return savePersonaDocument(current, (draft) => {
    draft.data = cloneDeep(shipped.data);
  });
};

/** Creates a custom persona with the same description and layout, without its users. */
export const duplicatePersona = async (
  source: Persona,
  displayName: string
): Promise<Persona> => {
  const layout = await getDocumentByFQN(personaDocFqn(source) ?? '');
  const copy = await createPersona({
    name: getCopyName(source),
    description: source.description,
    displayName,
  });
  const fullyQualifiedName = personaDocFqn(copy) ?? '';
  try {
    await createDocument({
      name: `${copy.name}-${copy.fullyQualifiedName}`,
      fullyQualifiedName,
      entityType: EntityType.PAGE,
      data: copyLayoutData(layout, source, copy),
    });
  } catch (error) {
    // A copy without its layout is not a copy, and a retry would add another.
    await deleteEntity('personas', copy.id, false, true).catch(noop);

    throw error;
  }

  return copy;
};

/** Teams hold a persona as their default one, so each change is a team update. */
export const saveTeamAssignments = async (
  persona: Persona,
  nextTeams: EntityReference[]
) => {
  const currentTeams = persona.teams ?? [];
  const currentIds = new Set(currentTeams.map(({ id }) => id));
  const nextIds = new Set(nextTeams.map(({ id }) => id));

  const results = await Promise.allSettled([
    ...nextTeams
      .filter(({ id }) => !currentIds.has(id))
      .map(({ id }) =>
        patchTeamDetail(id, [
          {
            op: 'add',
            path: '/defaultPersona',
            value: { id: persona.id, type: EntityType.PERSONA },
          },
        ])
      ),
    ...currentTeams
      .filter(({ id }) => !nextIds.has(id))
      .map(({ id }) =>
        patchTeamDetail(id, [
          // Fails instead of clearing a persona the team was given meanwhile.
          { op: 'test', path: '/defaultPersona/id', value: persona.id },
          { op: 'remove', path: '/defaultPersona' },
        ])
      ),
  ]);

  const failure = results.find(({ status }) => status === 'rejected');
  if (failure) {
    throw (failure as PromiseRejectedResult).reason;
  }
};
