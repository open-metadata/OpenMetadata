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
import { isCardRefused } from './DataInsightChartCard.utils';

const base = {
  isTotalAssetsChart: false,
  usesTotalAssets: false,
  isOwnChartRefused: false,
  totalAssetsRefused: false,
};

describe('isCardRefused', () => {
  it('is refused when the card own chart was refused', () => {
    expect(isCardRefused({ ...base, isOwnChartRefused: true })).toBe(true);
  });

  it('is not refused when nothing was refused', () => {
    expect(isCardRefused(base)).toBe(false);
  });

  it('is refused when a card using the shared totals had them refused', () => {
    expect(
      isCardRefused({
        ...base,
        usesTotalAssets: true,
        totalAssetsRefused: true,
      })
    ).toBe(true);
  });

  it('ignores a refused shared total on a card that does not use it', () => {
    expect(isCardRefused({ ...base, totalAssetsRefused: true })).toBe(false);
  });

  it('ignores the own-chart flag on the total-assets card', () => {
    expect(
      isCardRefused({
        ...base,
        isTotalAssetsChart: true,
        usesTotalAssets: true,
        isOwnChartRefused: true,
      })
    ).toBe(false);
  });
});
