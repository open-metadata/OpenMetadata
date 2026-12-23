/*
 *  Copyright 2022 Collate.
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

import { BASE_COLORS } from '../constants/DataInsight.constants';

const TW_TEXT_FG_WHITE = 'tw:text-fg-white';

export const getFirstAlphanumeric = (name: string): string => {
  /**
   * \p{L} → matches any kind of letter from any language (Latin, Cyrillic, Chinese, etc.).
   * \p{N} → matches any kind of numeric digit (Arabic-Indic, Roman numerals, etc.).
   * u flag → required for Unicode property escapes to work.
   */
  const match = name.match(/[\p{L}\p{N}]/u);

  return match ? match[0].toLowerCase() : name.charAt(0).toLowerCase();
};

export const getRandomColor = (name: string) => {
  const firstAlphabet = getFirstAlphanumeric(name);
  // Convert the user's name to a numeric value
  let nameValue = 0;
  for (let i = 0; i < name.length; i++) {
    nameValue += name.charCodeAt(i) * 8;
  }

  // Generate a random hue based on the name value
  const hue = nameValue % 360;

  return {
    hue,
    color: `hsl(${hue}, 70%, 40%)`,
    backgroundColor: `hsl(${hue}, 100%, 92%)`,
    borderColor: `hsl(${hue}, 70%, 80%)`,
    character: firstAlphabet.toUpperCase(),
  };
};

interface AvatarColorClass {
  container: string;
  text: string;
}

interface AvatarColorEntry {
  solid: AvatarColorClass;
  outlined: AvatarColorClass;
}

// Outlined tints sit over an opaque base: dark 50-step tints are translucent
// and would show the previous avatar through a stack overlap.
const AVATAR_COLOR_CLASSES: AvatarColorEntry[] = [
  {
    solid: { container: 'tw:bg-utility-blue-500', text: TW_TEXT_FG_WHITE },
    outlined: {
      container:
        'tw:bg-primary tw:bg-linear-to-r tw:from-utility-blue-50 tw:to-utility-blue-50 tw:border tw:border-utility-blue-200',
      text: 'tw:text-utility-blue-700',
    },
  },
  {
    solid: { container: 'tw:bg-utility-pink-500', text: TW_TEXT_FG_WHITE },
    outlined: {
      container:
        'tw:bg-primary tw:bg-linear-to-r tw:from-utility-pink-50 tw:to-utility-pink-50 tw:border tw:border-utility-pink-200',
      text: 'tw:text-utility-pink-700',
    },
  },
  {
    solid: { container: 'tw:bg-utility-purple-500', text: TW_TEXT_FG_WHITE },
    outlined: {
      container:
        'tw:bg-primary tw:bg-linear-to-r tw:from-utility-purple-50 tw:to-utility-purple-50 tw:border tw:border-utility-purple-200',
      text: 'tw:text-utility-purple-700',
    },
  },
  {
    solid: { container: 'tw:bg-utility-indigo-500', text: TW_TEXT_FG_WHITE },
    outlined: {
      container:
        'tw:bg-primary tw:bg-linear-to-r tw:from-utility-indigo-50 tw:to-utility-indigo-50 tw:border tw:border-utility-indigo-200',
      text: 'tw:text-utility-indigo-700',
    },
  },
  {
    solid: { container: 'tw:bg-utility-orange-500', text: TW_TEXT_FG_WHITE },
    outlined: {
      container:
        'tw:bg-primary tw:bg-linear-to-r tw:from-utility-orange-50 tw:to-utility-orange-50 tw:border tw:border-utility-orange-200',
      text: 'tw:text-utility-orange-700',
    },
  },
  {
    solid: { container: 'tw:bg-utility-green-500', text: TW_TEXT_FG_WHITE },
    outlined: {
      container:
        'tw:bg-primary tw:bg-linear-to-r tw:from-utility-green-50 tw:to-utility-green-50 tw:border tw:border-utility-green-200',
      text: 'tw:text-utility-green-700',
    },
  },
  {
    solid: { container: 'tw:bg-utility-fuchsia-500', text: TW_TEXT_FG_WHITE },
    outlined: {
      container:
        'tw:bg-primary tw:bg-linear-to-r tw:from-utility-fuchsia-50 tw:to-utility-fuchsia-50 tw:border tw:border-utility-fuchsia-200',
      text: 'tw:text-utility-fuchsia-700',
    },
  },
  {
    solid: { container: 'tw:bg-utility-yellow-500', text: TW_TEXT_FG_WHITE },
    outlined: {
      container:
        'tw:bg-primary tw:bg-linear-to-r tw:from-utility-yellow-50 tw:to-utility-yellow-50 tw:border tw:border-utility-yellow-200',
      text: 'tw:text-utility-yellow-700',
    },
  },
];

export const getAvatarColorClass = (
  name: string,
  isSolid: boolean
): AvatarColorClass => {
  let nameValue = 0;
  for (let i = 0; i < name.length; i++) {
    nameValue += name.charCodeAt(i);
  }
  const palette = AVATAR_COLOR_CLASSES[nameValue % AVATAR_COLOR_CLASSES.length];

  return isSolid ? palette.solid : palette.outlined;
};

/**
 * @param color hex have color code
 * @param opacity take opacity how much to reduce it
 * @returns hex color string
 */
export const reduceColorOpacity = (hex: string, opacity: number): string => {
  hex = hex.replace(/^#/, ''); // Remove the "#" if it's there
  hex = hex.length === 3 ? hex.replace(/./g, '$&$&') : hex; // Expand short hex to full hex format
  const [red, green, blue] = [0, 2, 4].map((i) =>
    Number.parseInt(hex.slice(i, i + 2), 16)
  ); // Parse hex values

  return `rgba(${red}, ${green}, ${blue}, ${opacity})`; // Create RGBA color
};

/**
 * Convert hex color to RGBA
 * @param hex - Hex color string
 * @param opacity - Opacity value (0-1)
 * @returns {string} - RGBA color string
 */
const hexToRgba = (hex: string, opacity: number): string => {
  const bigint = Number.parseInt(hex.replace('#', ''), 16);
  const r = (bigint >> 16) & 255;
  const g = (bigint >> 8) & 255;
  const b = bigint & 255;

  return `rgba(${r}, ${g}, ${b}, ${opacity.toFixed(2)})`;
};

/**
 * Generate a color with decreasing opacity after the first 24 colors.
 * @param index - The index of the label
 * @returns {string} - RGBA color string
 */
export const entityChartColor = (index: number): string => {
  const baseColor = BASE_COLORS[index % BASE_COLORS.length]; // Cycle through base colors
  const opacity =
    index < BASE_COLORS.length
      ? 1 // Full opacity for the first 24 labels
      : Math.max(1 - Math.floor(index / BASE_COLORS.length) * 0.1, 0.1); // Decrease opacity for subsequent labels

  return hexToRgba(baseColor, opacity);
};

/**
 * Check if the color is a linear gradient
 * @param color - Color string
 * @returns {boolean} - True if the color is a linear gradient, false otherwise
 */
export const isLinearGradient = (color: string) => {
  return color.toLowerCase().includes('linear-gradient');
};
