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

/**
 * A card is refused when its own chart was refused, or when it draws from the
 * shared total-assets series and that series was refused. The total-assets
 * card has no chart of its own, so only the shared refusal applies to it.
 */
export const isCardRefused = ({
  isTotalAssetsChart,
  usesTotalAssets,
  isOwnChartRefused,
  totalAssetsRefused,
}: {
  isTotalAssetsChart: boolean;
  usesTotalAssets: boolean;
  isOwnChartRefused: boolean;
  totalAssetsRefused: boolean;
}): boolean =>
  (!isTotalAssetsChart && isOwnChartRefused) ||
  (usesTotalAssets && totalAssetsRefused);
