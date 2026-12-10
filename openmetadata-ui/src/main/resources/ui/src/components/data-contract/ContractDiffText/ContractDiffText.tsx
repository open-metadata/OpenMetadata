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
import { diffArrays } from 'diff';
import type { ContractDiffStatus } from '../../../utils/DataContract/DataContractVersionUtils';
import { DIFF_TEXT_CLASS } from './ContractDiffText.constants';

export interface ContractDiffTextProps {
  value?: string;
  /** `undefined` renders `value` as is; any string is diffed word by word against `value`. */
  previousValue?: string;
  /** Marks the whole value, for an item that exists in only one of the two versions. */
  status?: ContractDiffStatus;
}

// Whole whitespace-separated tokens, so `09:00` → `08:00` or `NULL` → `NOT_NULL` reads as one swap.
const tokenize = (text: string) => text.split(/(\s+)/).filter(Boolean);

const ContractDiffText = ({
  value = '',
  previousValue,
  status,
}: ContractDiffTextProps) => {
  if (status === 'added' || status === 'removed') {
    return (
      <span className={DIFF_TEXT_CLASS[status]} data-testid={`diff-${status}`}>
        {value}
      </span>
    );
  }

  if (previousValue === undefined || previousValue === value) {
    return <>{value}</>;
  }

  return (
    <>
      {diffArrays(tokenize(previousValue), tokenize(value)).map(
        (part, index) => {
          const text = part.value.join('');
          const key = `${index}-${text}`;

          if (part.added) {
            return (
              <span
                className={DIFF_TEXT_CLASS.added}
                data-testid="diff-added"
                key={key}>
                {text}
              </span>
            );
          }

          if (part.removed) {
            return (
              <span
                className={DIFF_TEXT_CLASS.removed}
                data-testid="diff-removed"
                key={key}>
                {text}
              </span>
            );
          }

          return <span key={key}>{text}</span>;
        }
      )}
    </>
  );
};

export default ContractDiffText;
