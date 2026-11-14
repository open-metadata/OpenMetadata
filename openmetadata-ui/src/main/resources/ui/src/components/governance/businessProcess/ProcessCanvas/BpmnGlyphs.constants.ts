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

// The fallbacks are named colors so a diagram saved or rendered outside the
// app, where the --tw-* bridge variables do not exist, stays readable.
const FALLBACK = {
  gray: 'gray',
  brand: 'royalblue',
  success: 'green',
  error: 'crimson',
  warning: 'orange',
} as const;

export const utility = (
  colour: keyof typeof FALLBACK,
  step: 50 | 100 | 200 | 300 | 400 | 500 | 600 | 700 | 900
) => `var(--tw-color-utility-${colour}-${step}, ${FALLBACK[colour]})`;

export const INK = 'var(--tw-text-color-primary, black)';
export const INK_SECONDARY = 'var(--tw-text-color-secondary, dimgray)';
export const INK_TERTIARY = 'var(--tw-text-color-tertiary, gray)';
export const PAPER = 'var(--tw-background-color-primary, white)';
/** The canvas background, which the label halos blend into. */
export const BACKDROP = 'var(--tw-background-color-secondary_subtle, white)';

export const GRAY_50 = utility('gray', 50);
export const GRAY_300 = utility('gray', 300);
export const GRAY_400 = utility('gray', 400);
export const GRAY_500 = utility('gray', 500);
export const GRAY_600 = utility('gray', 600);
export const GRAY_700 = utility('gray', 700);
export const BRAND_50 = utility('brand', 50);
export const BRAND_200 = utility('brand', 200);
export const BRAND_500 = utility('brand', 500);
export const BRAND_600 = utility('brand', 600);
export const BRAND_700 = utility('brand', 700);
export const SUCCESS_50 = utility('success', 50);
export const SUCCESS_500 = utility('success', 500);
export const SUCCESS_600 = utility('success', 600);
export const ERROR_50 = utility('error', 50);
export const ERROR_600 = utility('error', 600);
export const WARNING_50 = utility('warning', 50);
export const WARNING_600 = utility('warning', 600);

export const FONT_FAMILY = 'var(--font-body, Arial, Helvetica, sans-serif)';
export const CHAR_WIDTH = 5.3;
export const THIN = 1.5;
export const START_WIDTH = 2;
export const END_WIDTH = 3.5;
export const CALL_WIDTH = 3;
export const GLYPH_WIDTH = 1.4;

export interface TextStyle {
  size: number;
  weight: number;
  lineHeight: number;
  color: string;
}

/** Names inside activities and notes. */
export const NAME_TEXT: TextStyle = {
  size: 13,
  weight: 500,
  lineHeight: 17,
  color: INK,
};
export const NOTE_TEXT: TextStyle = {
  size: 12,
  weight: 400,
  lineHeight: 17,
  color: INK_TERTIARY,
};
/** Names of events, gateways and data, outside their shape. */
export const LABEL_TEXT: TextStyle = {
  size: 12,
  weight: 500,
  lineHeight: 15,
  color: INK_SECONDARY,
};
export const EDGE_TEXT: TextStyle = { ...LABEL_TEXT, color: INK_TERTIARY };
export const EDGE_TEXT_SELECTED: TextStyle = {
  ...LABEL_TEXT,
  color: BRAND_700,
};
export const LANE_TEXT: TextStyle = {
  size: 13,
  weight: 600,
  lineHeight: 17,
  color: INK_SECONDARY,
};
export const BADGE_TEXT: TextStyle = {
  size: 10,
  weight: 600,
  lineHeight: 12,
  color: BRAND_700,
};

export const DASH_MESSAGE = '8 5';
export const DASH_DOTTED = '0.5 4';
export const DASH_NON_INTERRUPTING = '5 4';
export const DASH_EVENT_SUB_PROCESS = '1 4';
export const DASH_GROUP = '10 5 2 5';

export const ARROW_SIZE = 9;
/** The sequence flow arrow of the prototype: a 7px triangle whose tip is 0.7px past the line's end. */
export const FLOW_ARROW = 7;
export const DEFAULT_LABEL_WIDTH = 90;

export const CORNER_RADIUS = 8;
export const SELECTION_GAP = 6;
export const LANE_SELECTION_GAP = 3;
export const DASH_SELECTION = '4 3';
export const HALO_WIDTH = 4;
export const POOL_BAND = 30;
