/*
 *  Copyright 2023 Collate.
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
import { capitalize, isNaN, isNil, toInteger, toNumber } from 'lodash';
import { DateTime, Duration, ToRelativeCalendarOptions } from 'luxon';
import {
  DAY_SECONDS,
  HOUR_SECONDS,
  MINUTE_SECONDS,
  MONTH_SECONDS,
  YEAR_SECONDS,
} from '../../constants/Date.constants';
import { DATE_TIME_SHORT_UNITS } from '../../enums/common.enum';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import { getCurrentLocaleForConstrue } from '../i18next/i18nextUtil';
import i18next from '../i18next/LocalUtil';

// cronstrue (~54 KB raw / ~15 KB brotli) is only needed by scheduler views.
// Defer the import so it doesn't ship in the entry / shared chunk.
type CronstrueModule = typeof import('cronstrue');
let cronstrueModule: CronstrueModule | null = null;
let cronstruePromise: Promise<CronstrueModule> | null = null;

const loadCronstrue = (): Promise<CronstrueModule> => {
  if (cronstrueModule) {
    return Promise.resolve(cronstrueModule);
  }
  if (!cronstruePromise) {
    cronstruePromise = import('cronstrue').then((m) => {
      cronstrueModule = m;

      return m;
    });
  }

  return cronstruePromise;
};

export const getLoadedCronstrue = (): CronstrueModule | null => cronstrueModule;
export const ensureCronstrueLoaded = loadCronstrue;

export const DATE_TIME_12_HOUR_FORMAT = 'MMM dd, yyyy, hh:mm a'; // e.g. Jan 01, 12:00 AM
export const DATE_TIME_WITH_OFFSET_FORMAT = "MMMM dd, yyyy, h:mm a '(UTC'ZZ')'"; // e.g. Jan 01, 12:00 AM (UTC+05:30)
export const DATE_TIME_WEEKDAY_WITH_ORDINAL = "ccc d'th' MMMM, yyyy, hh:mm a"; // e.g. Mon 1st January, 2025, 12:00 AM
export const DATE_TIME_WITH_OFFSET_SHORT = "MMM dd, yyyy, hh:mm a '(UTC'ZZ')'"; // e.g. Jan 01, 2025, 12:00 AM (UTC+05:30)

/**
 * Resolves the time format to use:
 * The tenant-wide default fetched at boot (server `defaultTimeFormat` config).
 * `12h` fallback if not configured.
 *
 * NOTE: Per-user override was removed from the UI. All users now see the
 * tenant-wide default configured by admins in Settings > Preferences.
 */
export const getActiveTimeFormat = (): '12h' | '24h' =>
  // Optional call: these formatters are pure helpers reached from every
  // component that renders a timestamp, so they must never throw when the
  // store is unavailable (e.g. a test that mocks the hook without `getState`).
  useApplicationStore.getState?.().timeFormat ?? '12h';

/**
 * Reactive hook that returns the active time format, re-evaluating whenever
 * the tenant-wide default changes. Use this in components that render
 * timestamps and need to update live when the admin changes the setting.
 *
 * Precedence: global/tenant preference -> '12h' default.
 * Example:
 *   const timeFormat = useActiveTimeFormat();
 *   const formatted = formatDateTime(timestamp, timeFormat);
 */
export const useActiveTimeFormat = (): '12h' | '24h' => {
  const timeFormat = useApplicationStore((state) => state.timeFormat);

  return timeFormat ?? '12h';
};

/**
 * Maps the time tokens of a luxon format string to the requested
 * 12h/24h representation; date tokens are left untouched.
 *
 * NOTE: In 12h mode, we leave the format EXACTLY as the caller provided it.
 * We do NOT rewrite explicit HH:mm formats to hh:mm a, because some components
 * (like agent run times) intentionally use 24h formats regardless of user preference.
 */
export const getMappedTimeFormat = (
  format: string,
  timeFormat: '12h' | '24h'
): string => {
  if (timeFormat === '24h') {
    // Handle optional seconds and an optional space before the meridiem token
    // (e.g., converts "h:mma" to "H:mm" and "hh:mm:ss a" to "HH:mm:ss")
    return format.replace(
      /\b(h{1,2})(:mm(?::ss)?)\s?a\b/g,
      (_, h: string, rest: string) => `${h.length === 2 ? 'HH' : 'H'}${rest}`
    );
  }

  // In 12h mode, return the format untouched.
  // Let callers who explicitly want 24h (like agent run times) keep their HH:mm formats.
  return format;
};

/**
 * @param date EPOCH millis
 * @returns Formatted date for valid input. Format: MMM DD, YYYY, HH:MM AM/PM
 */
export const formatDateTime = (date?: number, timeFormat?: '12h' | '24h') => {
  if (isNil(date)) {
    return '';
  }
  const activeFormat = timeFormat ?? getActiveTimeFormat();
  const dateTime = DateTime.fromMillis(date, { locale: i18next.language });

  return dateTime.toFormat(
    getMappedTimeFormat(DATE_TIME_WITH_OFFSET_SHORT, activeFormat)
  );
};

/**
 * @param date EPOCH millis
 * @returns Formatted date for valid input. Format: MMM DD, YYYY
 */
export const formatDate = (date?: number, supportUTC = false) => {
  if (isNil(date)) {
    return '';
  }
  const dateTime = DateTime.fromMillis(date, { locale: i18next.language });

  return supportUTC
    ? dateTime.toUTC().toLocaleString(DateTime.DATE_MED)
    : dateTime.setLocale(i18next.language).toLocaleString(DateTime.DATE_MED);
};

/**
 * @param date EPOCH millis
 * @returns Formatted month for valid input. Format: MMM (e.g. Jan, Feb, Mar)
 */
export const formatMonth = (date?: number) => {
  if (isNil(date) || isNaN(date)) {
    return '';
  }
  const dateTime = DateTime.fromMillis(date, { locale: i18next.language });
  if (!dateTime.isValid) {
    return '';
  }

  return dateTime.toFormat('MMM');
};

/**
 * @param date EPOCH millis
 * @returns Formatted date for valid input. Format: MMM DD, YYYY
 */
export const formatDateTimeLong = (
  timestamp?: number,
  format?: string,
  timeFormat?: '12h' | '24h'
) => {
  if (isNil(timestamp)) {
    return '';
  }
  const activeFormat = timeFormat ?? getActiveTimeFormat();

  return DateTime.fromMillis(toNumber(timestamp), {
    locale: i18next.language,
  }).toFormat(
    getMappedTimeFormat(format ?? DATE_TIME_WITH_OFFSET_FORMAT, activeFormat)
  );
};

/**
 * @returns Local time zone abbreviation (e.g., IST, EST)
 */
export const getTimeZone = (): string => {
  const timeZoneToString = new Date()
    .toLocaleDateString(i18next.language, {
      day: '2-digit',
      timeZoneName: 'long',
    })
    .slice(4);
  const abbreviation = timeZoneToString.match(/\b[A-Z]+/g)?.join('') || '';

  return abbreviation;
};

/**
 * Returns a zone's current UTC offset label, e.g. `UTC+05:30` / `UTC-07:00`:
 * the viewer's zone when none is given, the zone as written when it is not one
 * Luxon knows.
 */
export const getUtcOffsetLabel = (timezone?: string): string => {
  const now = timezone ? DateTime.now().setZone(timezone) : DateTime.local();

  return now.isValid ? now.toFormat("'UTC'ZZ") : timezone ?? '';
};

/**
 * A schedule's text followed by the offset of the zone it runs in, e.g.
 * `At 06:00 AM (UTC+05:30)`, the way run times are written. Text without a
 * zone is returned as is.
 */
export const withScheduleTimezone = (text: string, timezone?: string) =>
  text && timezone ? `${text} (${getUtcOffsetLabel(timezone)})` : text;

/** The viewer's IANA zone, the natural default for a new schedule. */
export const getBrowserTimezone = (): string =>
  Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';

// Intl.supportedValuesOf is ES2022, above the lib target, and absent in older
// browsers: the list then holds only UTC and the zone already saved.
export const getTimezoneOptions = (current?: string): string[] => {
  const intl = Intl as unknown as {
    supportedValuesOf?: (key: 'timeZone') => string[];
  };
  const zones = intl.supportedValuesOf?.('timeZone') ?? [];

  return Array.from(
    new Set(['UTC', ...zones, ...(current ? [current] : [])])
  ).sort((a, b) => a.localeCompare(b));
};

/**
 * @param timeStamp EPOCH millis
 * @returns Formatted date with timezone
 */
export const formatDateTimeWithTimezone = (
  timeStamp: number,
  timeFormat?: '12h' | '24h'
): string => {
  if (isNil(timeStamp)) {
    return '';
  }
  const activeFormat = timeFormat ?? getActiveTimeFormat();
  const dateTime = DateTime.fromMillis(timeStamp, {
    locale: i18next.language,
  });

  return dateTime.toLocaleString({
    ...DateTime.DATETIME_FULL,
    hour12: activeFormat === '12h',
  });
};

/**
 * @param seconds EPOCH seconds
 * @returns Formatted duration for valid input. Format: 00:09:31
 */
export const formatTimeDurationFromSeconds = (seconds: number) =>
  isNil(seconds) ? '' : Duration.fromObject({ seconds }).toFormat('hh:mm:ss');

/**
 * @param milliseconds EPOCH millis
 * @param format Custom format string
 * @returns Formatted date
 */
export const customFormatDateTime = (
  milliseconds?: number,
  format?: string,
  timeFormat?: '12h' | '24h'
) => {
  if (isNil(milliseconds)) {
    return '';
  }
  if (!format) {
    return formatDateTime(milliseconds, timeFormat);
  }
  const activeFormat = timeFormat ?? getActiveTimeFormat();

  return DateTime.fromMillis(milliseconds, {
    locale: i18next.language,
  }).toFormat(getMappedTimeFormat(format, activeFormat));
};

/**
 * @param timeStamp EPOCH millis
 * @returns Relative time string
 */
export const getRelativeTime = (timeStamp?: number): string => {
  return isNil(timeStamp)
    ? ''
    : DateTime.fromMillis(timeStamp, {
        locale: i18next.language,
      }).toRelative() ?? '';
};

/**
 * Returns a relative time like "10 mins ago" by converting the long form from Luxon.
 * Falls back to "" if timestamp is undefined or too recent.
 */
export const getShortRelativeTime = (timeStamp?: number): string => {
  if (isNil(timeStamp)) {
    return '';
  }
  const longForm = getRelativeTime(timeStamp);
  if (!longForm) {
    return '';
  }
  const shortForm = longForm
    .split(' ')
    .map(
      (word) =>
        DATE_TIME_SHORT_UNITS[
          word.toUpperCase() as keyof typeof DATE_TIME_SHORT_UNITS
        ] || word
    )
    .join(' ');

  return shortForm;
};
const ELAPSED_UNITS = [
  'years',
  'months',
  'weeks',
  'days',
  'hours',
  'minutes',
  'seconds',
] as const;

/**
 * Time since a moment in its largest whole unit and narrowest form, e.g. "23h"
 * or "3d", for a label that already says what the time is.
 */
export const getElapsedTime = (timeStamp?: number): string => {
  if (isNil(timeStamp)) {
    return '';
  }

  const elapsed = DateTime.now().diff(DateTime.fromMillis(timeStamp), [
    ...ELAPSED_UNITS,
  ]);
  const unit = ELAPSED_UNITS.find((u) => elapsed.get(u) >= 1) ?? 'seconds';

  return new Intl.NumberFormat(i18next.language, {
    style: 'unit',
    unit: unit.slice(0, -1),
    unitDisplay: 'narrow',
  }).format(Math.max(Math.floor(elapsed.get(unit)), 0));
};

/**
 *
 * @param timeStamp EPOCH millis
 * @param baseTimeStamp EPOCH millis
 * @returns Relative calendar string
 */
export const getRelativeCalendar = (
  timeStamp: number,
  baseTimeStamp?: number,
  // Without a unit Luxon picks the largest that differs, so two days ago
  // across a month boundary reads "Last month"; 'days' keeps it "2 days ago".
  unit?: ToRelativeCalendarOptions['unit']
): string => {
  return capitalize(
    DateTime.fromMillis(timeStamp, {
      locale: i18next.language,
    }).toRelativeCalendar({
      base: baseTimeStamp
        ? DateTime.fromMillis(baseTimeStamp, { locale: i18next.language })
        : DateTime.now(),
      unit,
    }) || ''
  );
};

export const getCurrentISODate = () =>
  DateTime.now().toISO({ includeOffset: false });
export const getCurrentMillis = () => DateTime.now().toMillis();
export const getCurrentUnixInteger = () => DateTime.now().toUnixInteger();
export const getEpochMillisForPastDays = (days: number) =>
  DateTime.now().minus({ days }).toMillis();
export const getEpochMillisForFutureDays = (days: number) =>
  DateTime.now().plus({ days }).toMillis();
export const getUnixSecondsForPastDays = (days: number) =>
  DateTime.now().minus({ days }).toUnixInteger();
export const getDaysRemaining = (timestamp: number) =>
  toInteger(
    -DateTime.now().diff(DateTime.fromMillis(timestamp), ['days']).days
  );

export const isValidDateFormat = (format: string) => {
  try {
    const dt = DateTime.fromFormat(DateTime.now().toFormat(format), format);

    return dt.isValid;
  } catch {
    return false;
  }
};

export const getIntervalInMilliseconds = (
  startTime: number,
  endTime: number
) => {
  const startDateTime = DateTime.fromMillis(startTime);
  const endDateTime = DateTime.fromMillis(endTime);
  const interval = endDateTime.diff(startDateTime);

  return interval.milliseconds;
};

export const calculateInterval = (
  startTime: number,
  endTime: number
): string => {
  try {
    const intervalInMilliseconds = getIntervalInMilliseconds(
      startTime,
      endTime
    );
    const duration = Duration.fromMillis(intervalInMilliseconds);
    const days = Math.floor(duration.as('days'));
    const hours = Math.floor(duration.as('hours')) % 24;

    return `${days} Days, ${hours} Hours`;
  } catch {
    return 'Invalid interval';
  }
};

/**
 * Joins the non-zero unit parts into a compact human-readable string, applying an
 * optional max-unit cap and a negative-value prefix. Returns '0s' when empty.
 */
const buildHumanReadableResult = (
  parts: string[],
  length: number | undefined,
  isNegative: boolean,
  prependForNegativeValue: string
): string => {
  if (parts.length === 0) {
    return '0s';
  }
  const limitedParts =
    length && parts.length > length ? parts.slice(0, length) : parts;
  const formattedResult = limitedParts.join(' ');

  return isNegative
    ? `${prependForNegativeValue}${formattedResult}`
    : formattedResult;
};

/**
 * Converts a given time in milliseconds to a human-readable format.
 * @param milliseconds - The time duration in milliseconds to be converted.
 * @returns A human-readable string representation of the time duration.
 */
export const convertMillisecondsToHumanReadableFormat = (
  milliseconds: number,
  length?: number,
  showMilliseconds = false,
  prependForNegativeValue = '-'
): string => {
  if (
    milliseconds === 0 ||
    (!showMilliseconds && milliseconds > 0 && milliseconds < 1000)
  ) {
    return '0s';
  }
  const isNegative = milliseconds < 0;
  const absoluteMilliseconds = Math.abs(milliseconds);
  const duration = Duration.fromMillis(absoluteMilliseconds);
  const units: Array<{ value: number; suffix: string }> = [
    { value: Math.floor(duration.as('years')), suffix: 'Y' },
    { value: Math.floor(duration.as('months')) % 12, suffix: 'M' },
    { value: Math.floor(duration.as('days')) % 30, suffix: 'd' },
    { value: Math.floor(duration.as('hours')) % 24, suffix: 'h' },
    { value: Math.floor(duration.as('minutes')) % 60, suffix: 'm' },
    { value: Math.floor(duration.as('seconds')) % 60, suffix: 's' },
  ];
  if (showMilliseconds) {
    units.push({
      value: Math.floor(duration.as('milliseconds')) % 1000,
      suffix: 'ms',
    });
  }
  const result = units
    .filter((unit) => unit.value > 0)
    .map((unit) => `${unit.value}${unit.suffix}`);

  return buildHumanReadableResult(
    result,
    length,
    isNegative,
    prependForNegativeValue
  );
};

/**
 * Convert backend-provided seconds into a compact human-readable string.
 * Uses fixed units (1Y=31104000s, 1M=2592000s, 1d=86400s, 1h=3600s, 1m=60s)
 * matching backend freshness calculations.
 * @param seconds Seconds (can be negative)
 * @param length Optional max number of units to include
 * @param prependForNegativeValue Prefix for negative values (default: '-')
 * @returns Compact string like "1Y 2M 5d 3h 15m 30s"
 */
export const convertSecondsToHumanReadableFormat = (
  seconds: number,
  length?: number,
  prependForNegativeValue = '-'
): string => {
  if (seconds === 0) {
    return '0s';
  }
  const isNegative = seconds < 0;
  let remainingSeconds = Math.abs(seconds);
  const result: string[] = [];
  const unitDivisors: Array<{ unitSeconds: number; suffix: string }> = [
    { unitSeconds: YEAR_SECONDS, suffix: 'Y' },
    { unitSeconds: MONTH_SECONDS, suffix: 'M' },
    { unitSeconds: DAY_SECONDS, suffix: 'd' },
    { unitSeconds: HOUR_SECONDS, suffix: 'h' },
    { unitSeconds: MINUTE_SECONDS, suffix: 'm' },
  ];
  unitDivisors.forEach(({ unitSeconds, suffix }) => {
    const value = Math.floor(remainingSeconds / unitSeconds);
    if (value > 0) {
      result.push(`${value}${suffix}`);
      remainingSeconds -= value * unitSeconds;
    }
  });
  const secs = Math.floor(remainingSeconds);
  if (secs > 0) {
    result.push(`${secs}s`);
  }

  return buildHumanReadableResult(
    result,
    length,
    isNegative,
    prependForNegativeValue
  );
};

export const formatIsoDuration = (iso: string): string => {
  const d = Duration.fromISO(iso);
  if (!d.isValid) {
    return iso;
  }

  return d.toHuman() || iso;
};

export const formatDuration = (milliseconds: number, length?: number) => {
  // Only clock skew between the runner and the server makes a negative duration.
  if (milliseconds < 0) {
    return '—';
  }
  if (milliseconds < 1) {
    return '<1ms';
  }
  // Fast queries finish in a few milliseconds, which one decimal of a second would show as 0.0s.
  if (Math.round(milliseconds) < 1000) {
    return `${Math.round(milliseconds)}ms`;
  }

  // Rounded before the unit is chosen, so 59,950 ms reads as a minute rather than "60.0s".
  const seconds = Math.round(milliseconds / 100) / 10;

  return seconds < 60
    ? `${seconds.toFixed(1)}s`
    : convertMillisecondsToHumanReadableFormat(
        Math.round(milliseconds / 1000) * 1000,
        length
      );
};

export const formatDurationToHHMMSS = (ms: number) => {
  if (ms > 0 && ms < 1000) {
    return `${Math.floor(ms)} ms`;
  }

  return Duration.fromMillis(ms).toFormat('hh:mm:ss');
};

export const getStartOfDayInMillis = (timestamp: number) =>
  DateTime.fromMillis(timestamp).toUTC().startOf('day').toMillis();
export const getEndOfDayInMillis = (timestamp: number) =>
  DateTime.fromMillis(timestamp).toUTC().endOf('day').toMillis();
export const getCurrentDayStartGMTinMillis = () =>
  DateTime.now().setZone('GMT').startOf('day').toMillis();
export const getCurrentDayEndGMTinMillis = () =>
  DateTime.now().setZone('GMT').endOf('day').toMillis();
export const getDayAgoStartGMTinMillis = (days: number) =>
  DateTime.now().setZone('GMT').minus({ days }).startOf('day').toMillis();
export const getSevenDaysStartGMTArrayInMillis = () => {
  const sevenDaysStartGMTArrayInMillis = [];
  for (let i = 6; i >= 0; i--) {
    sevenDaysStartGMTArrayInMillis.push(getDayAgoStartGMTinMillis(i));
  }

  return sevenDaysStartGMTArrayInMillis;
};

/**
 * A schedule as one phrase ("At 06:00", "At 00:00, only on Monday"). Falls
 * back to the raw value when it is not a cron expression or cronstrue has not
 * loaded yet (call `ensureCronstrueLoaded` first).
 */
export const getCronDescription = (cron: string): string => {
  let description = cron;

  try {
    description =
      cronstrueModule?.default.toString(cron, {
        use24HourTimeFormat: getActiveTimeFormat() === '24h',
        locale: getCurrentLocaleForConstrue(),
      }) ?? cron;
  } catch {
    description = cron;
  }

  return description;
};

export const getScheduleDescriptionTexts = (
  scheduleInterval: string,
  timezone?: string
) => {
  if (!cronstrueModule) {
    loadCronstrue();

    return { descriptionFirstPart: '', descriptionSecondPart: '' };
  }
  try {
    const scheduleDescription = cronstrueModule.default.toString(
      scheduleInterval,
      {
        use24HourTimeFormat: getActiveTimeFormat() === '24h',
        verbose: true,
        locale: getCurrentLocaleForConstrue(),
      }
    );
    const firstSentenceEndIndex = scheduleDescription.indexOf(',');
    const scheduleTime = scheduleDescription
      .slice(0, firstSentenceEndIndex)
      .trim();
    const descriptionFirstPart = withScheduleTimezone(scheduleTime, timezone);
    const descriptionSecondPart = capitalize(
      scheduleDescription.slice(firstSentenceEndIndex + 1).trim()
    );

    return { descriptionFirstPart, descriptionSecondPart };
  } catch {
    return { descriptionFirstPart: '', descriptionSecondPart: '' };
  }
};
