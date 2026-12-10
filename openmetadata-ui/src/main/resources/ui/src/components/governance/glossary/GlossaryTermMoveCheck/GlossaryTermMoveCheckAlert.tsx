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

import { Alert, Typography } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { MoveProblemKind } from '../../../../generated/api/data/glossaryTermMoveCheck';
import { GlossaryTermMoveCheckState } from '../../../../hooks/governance/useGlossaryTermMoveCheck';
import Loader from '../../../common/Loader/Loader';

const PROBLEM_MESSAGE_KEYS: Record<MoveProblemKind, string> = {
  [MoveProblemKind.ValueNotCovered]:
    'message.glossary-term-move-value-not-covered',
  [MoveProblemKind.NameClash]: 'message.glossary-term-move-name-clash',
  [MoveProblemKind.RequiredValueMissing]:
    'message.glossary-term-move-required-value-missing',
};

const GlossaryTermMoveCheckAlert = ({
  state,
}: {
  state: GlossaryTermMoveCheckState;
}) => {
  const { t } = useTranslation();
  let content = null;

  if (state.status === 'checking') {
    content = (
      <div
        className="tw:flex tw:items-center tw:gap-2"
        data-testid="glossary-term-move-checking">
        <Loader size="x-small" />
        <Typography as="span" className="tw:text-secondary" size="text-sm">
          {t('message.checking-glossary-term-move')}
        </Typography>
      </div>
    );
  } else if (state.status === 'blocked') {
    const { problems, total } = state.check;
    content = (
      <Alert data-testid="glossary-term-move-problems" variant="error">
        <ul className="tw:m-0 tw:list-disc tw:pl-4">
          {problems.map(({ term, property, kind }) => (
            <li key={`${kind}:${term}:${property}`}>
              {t(PROBLEM_MESSAGE_KEYS[kind], { term, property })}
            </li>
          ))}
        </ul>
        {total > problems.length && (
          <Typography as="p" className="tw:mt-1" size="text-sm">
            {t('label.and-count-more', { count: total - problems.length })}
          </Typography>
        )}
      </Alert>
    );
  } else if (state.status === 'failed') {
    content = (
      <Alert data-testid="glossary-term-move-check-error" variant="error">
        {state.message}
      </Alert>
    );
  }

  return content;
};

export default GlossaryTermMoveCheckAlert;
