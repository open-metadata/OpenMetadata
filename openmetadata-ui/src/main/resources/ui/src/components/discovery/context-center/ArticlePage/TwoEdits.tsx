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
import type { Editor } from '@tiptap/core';
import { AxiosError } from 'axios';
import { FC, useId, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { ARTICLE_BUTTON, CONFLICT_STYLES } from './ArticlePage.styles';
import ComparedText from './ComparedText';
import { compareDocuments, DocumentComparison } from './documentDiff.utils';
import { DraftSync } from './draftSync.utils';
import { toDocument } from './versions.utils';

interface ChoiceProps {
  name: string;
  action: string;
  comparison: DocumentComparison;
  'data-testid': string;
  onChoose: () => Promise<void>;
}

const Choice: FC<ChoiceProps> = ({
  name,
  action,
  comparison,
  'data-testid': testId,
  onChoose,
}) => {
  const headingId = useId();

  return (
    <section aria-labelledby={headingId} className={CONFLICT_STYLES.choice}>
      <div className={CONFLICT_STYLES.top}>
        <h2 className={CONFLICT_STYLES.heading} id={headingId}>
          {name}
        </h2>
        <button
          className={ARTICLE_BUTTON.neutralSmall}
          type="button"
          onClick={() =>
            void onChoose().catch((error) =>
              showErrorToast(error as AxiosError)
            )
          }>
          {action}
        </button>
      </div>
      <ComparedText comparison={comparison} data-testid={testId} label={name} />
    </section>
  );
};

interface ChoicesProps {
  editor: Editor;
  sync: DraftSync;
  otherText: string;
}

const Choices: FC<ChoicesProps> = ({ editor, sync, otherText }) => {
  const { t } = useTranslation();
  const { schema } = editor;
  const comparisons = useMemo(() => {
    const mine = toDocument(schema, sync.getText());
    const other = toDocument(schema, otherText);

    return {
      mine: compareDocuments(other, mine),
      other: compareDocuments(mine, other),
    };
  }, [otherText, schema, sync]);

  return (
    <div className={CONFLICT_STYLES.choices}>
      <Choice
        action={t('label.keep-mine')}
        comparison={comparisons.mine}
        data-testid="my-text"
        name={t('label.your-text')}
        onChoose={() => sync.keepMine()}
      />
      <Choice
        action={t('label.use-this-one')}
        comparison={comparisons.other}
        data-testid="other-text"
        name={t('label.saved-by-someone-else')}
        onChoose={() => sync.takeOther()}
      />
    </div>
  );
};

interface TwoEditsProps {
  editor: Editor | null;
  sync?: DraftSync;
  /** Set while the person has to choose between two versions. */
  otherText?: string;
}

/** Two people changed the same text: both versions side by side, each marked against the other. */
const TwoEdits: FC<TwoEditsProps> = ({ editor, sync, otherText }) =>
  editor && sync && otherText !== undefined ? (
    <Choices editor={editor} otherText={otherText} sync={sync} />
  ) : null;

export default TwoEdits;
