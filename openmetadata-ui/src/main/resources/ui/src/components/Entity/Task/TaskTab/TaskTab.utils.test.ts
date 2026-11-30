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
import { isMostlyRewritten } from './TaskTab.utils';

describe('isMostlyRewritten', () => {
  it('keeps an appended sentence as an edit', () => {
    expect(
      isMostlyRewritten(
        'The agreement is the top of the hierarchy.',
        'The agreement is the top of the hierarchy. Test change'
      )
    ).toBe(false);
  });

  it('treats a replaced description as a rewrite', () => {
    expect(
      isMostlyRewritten(
        'The interest rate a lender charges on a loan, expressed as an annual percentage.',
        "The annual cost of borrowing on a loan's outstanding principal, quoted as a fixed or floating percentage."
      )
    ).toBe(true);
  });

  it('does not treat two empty values as a rewrite', () => {
    expect(isMostlyRewritten('', '')).toBe(false);
  });
});
