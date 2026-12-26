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
import { FC } from 'react';
import { createPortal } from 'react-dom';
import NewBlockEditor from './NewBlockEditor';
import { ReviewMarksInput } from './reviewMarks';
import SuggestedBlock from './SuggestedBlock';
import { NEW_BLOCK_ID } from './suggestedBlocks.utils';
import { useNewBlock } from './useNewBlock';

interface SuggestedBlocksProps {
  marks: ReviewMarksInput;
  newBlock: ReturnType<typeof useNewBlock>;
  onAccept: (id: string) => void;
  onReject: (id: string) => void;
  onSelect: (id: string) => void;
}

/** Fills the places the editor keeps in the text for suggested blocks. */
const SuggestedBlocks: FC<SuggestedBlocksProps> = ({
  marks: { reviews, hosts, selectedId, canDecide },
  newBlock: { isSending, takeEarly, change, submit, cancel },
  ...actions
}) => (
  <>
    {reviews.map((review) => {
      const host = hosts.get(review.id);

      return (
        host &&
        createPortal(
          review.id === NEW_BLOCK_ID ? (
            <NewBlockEditor
              // A new one starts empty when the last was sent.
              isSending={isSending}
              key={JSON.stringify(review.anchor)}
              takeEarly={takeEarly}
              onCancel={cancel}
              onChange={change}
              onSubmit={submit}
            />
          ) : (
            <SuggestedBlock
              {...actions}
              canDecide={canDecide}
              isSelected={review.id === selectedId}
              review={review}
            />
          ),
          host,
          review.id
        )
      );
    })}
  </>
);

export default SuggestedBlocks;
