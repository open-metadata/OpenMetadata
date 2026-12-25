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
 * App-wide UI configuration. It exists both in the server configuration (yaml/env) and in
 * the database, and configSource.app (APP_CONFIG_SOURCE, default DB) decides which one
 * wins. In DB mode the stored value wins, and the server configuration only fills values
 * the stored setting lacks.
 */
export interface AppConfiguration {
    /**
     * Tenant-wide 'first impression' app-mode default. Seeds the app mode for users who have
     * not chosen one; user preference and persona-level app mode still win over this default.
     * Null means no tenant default is configured.
     */
    defaultAppMode?: DefaultAppMode | null;
    /**
     * Tenant-wide default order of columns in table schema views. Users can still change the
     * order per page from the Sort menu; that choice is not saved. Null means no tenant default
     * is configured, and columns are ordered alphabetically.
     */
    defaultColumnOrder?: DefaultColumnOrder | null;
    /**
     * Tenant-wide default time format for UI display.
     */
    defaultTimeFormat?: DefaultTimeFormat;
    /**
     * Reusable units and initial selections for the metric creation form.
     */
    metricSettings?: MetricSettings;
}

export enum DefaultAppMode {
    AI = "ai",
    Classic = "classic",
}

export enum DefaultColumnOrder {
    Alphabetical = "alphabetical",
    SourceOrder = "sourceOrder",
}

/**
 * Tenant-wide default time format for UI display.
 */
export enum DefaultTimeFormat {
    The12H = "12h",
    The24H = "24h",
}

/**
 * Reusable units and initial selections for the metric creation form.
 */
export interface MetricSettings {
    /**
     * Additional measurement units stored on metrics as OTHER with a custom unit.
     */
    customUnits?:        string[];
    defaultGranularity?: MetricGranularity;
    defaultType?:        MetricType;
    /**
     * A built-in measurement unit code or a reusable unit name.
     */
    defaultUnit?: string;
}

/**
 * This schema defines the type of Metric's granularity.
 */
export enum MetricGranularity {
    Day = "DAY",
    Hour = "HOUR",
    Minute = "MINUTE",
    Month = "MONTH",
    Quarter = "QUARTER",
    Second = "SECOND",
    Week = "WEEK",
    Year = "YEAR",
}

/**
 * This schema defines the type of Metric.
 */
export enum MetricType {
    Average = "AVERAGE",
    Conversion = "CONVERSION",
    Count = "COUNT",
    Cumulative = "CUMULATIVE",
    Derived = "DERIVED",
    Max = "MAX",
    Median = "MEDIAN",
    Min = "MIN",
    Mode = "MODE",
    Other = "OTHER",
    Percentage = "PERCENTAGE",
    Ratio = "RATIO",
    Simple = "SIMPLE",
    StandardDeviation = "STANDARD_DEVIATION",
    Sum = "SUM",
    Variance = "VARIANCE",
}
