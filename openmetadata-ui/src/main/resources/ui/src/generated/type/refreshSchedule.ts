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
 * A refresh schedule configured at the source for a data asset, such as the scheduled
 * refresh of a Power BI semantic model.
 */
export interface RefreshSchedule {
    /**
     * Days of the week the refresh runs, in `timezone`.
     */
    days?: Weekday[];
    /**
     * Whether the source runs this schedule. Absent when the source has no on/off switch for it.
     */
    enabled?: boolean;
    /**
     * Minutes between refreshes, for a source that refreshes every N minutes instead of at set
     * times.
     */
    intervalMinutes?: number;
    /**
     * Whether the schedule reloads data or refreshes a query cache.
     */
    kind: RefreshScheduleKind;
    /**
     * Time zone id exactly as the source reported it, such as a Windows time zone id.
     */
    sourceTimezone?: string;
    /**
     * Times of day the refresh runs, as HH:mm in `timezone`.
     */
    times?: string[];
    /**
     * IANA time zone id of `days` and `times`, such as Europe/Berlin or UTC. Absent when the
     * source's time zone could not be mapped to one.
     */
    timezone?: string;
}

/**
 * A day of the week.
 */
export enum Weekday {
    Friday = "Friday",
    Monday = "Monday",
    Saturday = "Saturday",
    Sunday = "Sunday",
    Thursday = "Thursday",
    Tuesday = "Tuesday",
    Wednesday = "Wednesday",
}

/**
 * Whether the schedule reloads data or refreshes a query cache.
 *
 * Whether the schedule reloads the asset's data, or refreshes the cache of an asset that
 * queries its source directly.
 */
export enum RefreshScheduleKind {
    CacheRefresh = "CacheRefresh",
    DataRefresh = "DataRefresh",
}
