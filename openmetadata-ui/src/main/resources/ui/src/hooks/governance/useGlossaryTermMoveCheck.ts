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
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { GlossaryTermMoveCheck } from '../../generated/api/data/glossaryTermMoveCheck';
import { EntityReference } from '../../generated/entity/data/glossaryTerm';
import { checkGlossaryTermMove } from '../../rest/glossaryAPI';
import { getErrorText } from '../../utils/StringUtils';

export type GlossaryTermMoveCheckState =
  | { status: 'idle' }
  | { status: 'checking' }
  | { status: 'allowed' }
  | { status: 'blocked'; check: GlossaryTermMoveCheck }
  | { status: 'failed'; message: string; blocksMove: boolean };

// A refused check (circular move, no permission) will be refused again by the move; any other
// failure leaves the decision to the server when the move is made.
const REFUSAL_STATUSES = [400, 403];

export const isGlossaryTermMoveBlocked = (state: GlossaryTermMoveCheckState) =>
  state.status === 'checking' ||
  state.status === 'blocked' ||
  (state.status === 'failed' && state.blocksMove);

/**
 * Asks the server whether a term can move under `parent` as soon as a parent is chosen.
 * A response for an earlier parent is dropped when the choice changes.
 */
export const useGlossaryTermMoveCheck = (
  termId: string | undefined,
  parent: EntityReference | undefined
): GlossaryTermMoveCheckState => {
  const { t } = useTranslation();
  const key = termId && parent ? `${termId}>${parent.type}:${parent.id}` : '';
  const [settled, setSettled] = useState<{
    key: string;
    state: GlossaryTermMoveCheckState;
  }>();

  useEffect(() => {
    let isCurrent = true;
    if (termId && parent) {
      checkGlossaryTermMove(termId, { id: parent.id, type: parent.type })
        .then((check) => {
          if (isCurrent) {
            setSettled({
              key,
              state: check.problems.length
                ? { status: 'blocked', check }
                : { status: 'allowed' },
            });
          }
        })
        .catch((error: AxiosError) => {
          if (isCurrent) {
            setSettled({
              key,
              state: {
                status: 'failed',
                message: getErrorText(error, t('server.unexpected-error')),
                blocksMove: REFUSAL_STATUSES.includes(
                  error.response?.status ?? 0
                ),
              },
            });
          }
        });
    }

    return () => {
      isCurrent = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps -- key is termId plus parent's type and id
  }, [key]);

  let state: GlossaryTermMoveCheckState = { status: 'idle' };
  if (key) {
    state = settled?.key === key ? settled.state : { status: 'checking' };
  }

  return state;
};
