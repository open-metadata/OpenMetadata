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
 * DatabaseService Profiler Pipeline Configuration.
 */
export interface DatabaseServiceProfilerPipeline {
    /**
     * Regex to only compute metrics for table that matches the given tag, tiers, gloassary
     * pattern.
     */
    classificationFilterPattern?: FilterPattern;
    /**
     * Option to turn on/off column metric computation. If enabled, profiler will compute column
     * level metrics.
     */
    computeColumnMetrics?: boolean;
    /**
     * Option to turn on/off table metric computation. If enabled, profiler will compute table
     * level metrics.
     */
    computeTableMetrics?: boolean;
    /**
     * Regex to only fetch databases that matches the pattern.
     */
    databaseFilterPattern?: FilterPattern;
    /**
     * Use the partition metadata collected during metadata ingestion to only profile the most
     * recent time or integer range partitions of tables without an explicit partition
     * configuration. Tables with a partition configuration defined in their profiler settings
     * are not affected.
     */
    enableAutoPartitionDetection?: boolean;
    /**
     * Optional configuration to turn off fetching metadata for views.
     */
    includeViews?: boolean;
    /**
     * List of metrics to compute. If empty, then all metrics will be computed
     */
    metrics?:             MetricType[];
    processingEngine?:    ProcessingEngine;
    profileSampleConfig?: ProfileSampleConfig;
    /**
     * Whether to randomize the sample data or not.
     */
    randomizedSample?: boolean;
    /**
     * Regex to only fetch tables or databases that matches the pattern.
     */
    schemaFilterPattern?: FilterPattern;
    /**
     * Only the system metric uses this list of additional BigQuery projects that run jobs
     * against these tables. The billing project (or the table project if unset) is always
     * included. The profiler needs bigquery.jobs.listAll in each project.
     */
    systemMetricsJobProjectIds?: string[];
    /**
     * Number of UTC calendar days of activity to collect for the system metric (1–30),
     * including the day the run starts. The default of 2 covers today and yesterday in UTC.
     * Available history depends on database retention.
     */
    systemMetricsLookbackDays?: number;
    /**
     * Regex exclude tables or databases that matches the pattern.
     */
    tableFilterPattern?: FilterPattern;
    /**
     * Number of threads to use during metric computations
     */
    threadCount?: number | null;
    /**
     * Profiler Timeout in Seconds
     */
    timeoutSeconds?: number;
    /**
     * Pipeline type
     */
    type?: ProfilerConfigType;
    /**
     * Regex will be applied on fully qualified name (e.g
     * service_name.db_name.schema_name.table_name) instead of raw name (e.g. table_name)
     */
    useFqnForFiltering?: boolean;
    /**
     * Use system tables to extract table metrics. Metrics that cannot be gathered from system
     * tables will use the default methods. Using system tables can be faster but requires
     * gathering statistics before running (for example using the ANALYZE procedure). More
     * information can be found in the documentation:
     * https://docs.openmetadata.org/latest/profler
     */
    useStatistics?: boolean;
}

/**
 * Regex to only compute metrics for table that matches the given tag, tiers, gloassary
 * pattern.
 *
 * Regex to only fetch entities that matches the pattern.
 *
 * Regex to only fetch databases that matches the pattern.
 *
 * Regex to only fetch tables or databases that matches the pattern.
 *
 * Regex exclude tables or databases that matches the pattern.
 */
export interface FilterPattern {
    /**
     * List of strings/regex patterns to match and exclude only database entities that match.
     */
    excludes?: string[];
    /**
     * List of strings/regex patterns to match and include only database entities that match.
     */
    includes?: string[];
}

/**
 * This schema defines all possible metric types in OpenMetadata.
 */
export enum MetricType {
    CardinalityDistribution = "cardinalityDistribution",
    ColumnCount = "columnCount",
    ColumnNames = "columnNames",
    CountInSet = "countInSet",
    DistinctCount = "distinctCount",
    DistinctProportion = "distinctProportion",
    DuplicateCount = "duplicateCount",
    FirstQuartile = "firstQuartile",
    Histogram = "histogram",
    ILikeCount = "iLikeCount",
    ILikeRatio = "iLikeRatio",
    InterQuartileRange = "interQuartileRange",
    LikeCount = "likeCount",
    LikeRatio = "likeRatio",
    Max = "max",
    MaxLength = "maxLength",
    Mean = "mean",
    Median = "median",
    Min = "min",
    MinLength = "minLength",
    NonParametricSkew = "nonParametricSkew",
    NotLikeCount = "notLikeCount",
    NotRegexCount = "notRegexCount",
    NullCount = "nullCount",
    NullMissingCount = "nullMissingCount",
    NullProportion = "nullProportion",
    RegexCount = "regexCount",
    RowCount = "rowCount",
    Stddev = "stddev",
    Sum = "sum",
    System = "system",
    ThirdQuartile = "thirdQuartile",
    UniqueCount = "uniqueCount",
    UniqueProportion = "uniqueProportion",
    ValueRank = "valueRank",
    ValuesCount = "valuesCount",
}

/**
 * Processing Engine Configuration. If not provided, the Native Engine will be used by
 * default.
 *
 * Configuration for the native metadata ingestion engine
 *
 * This schema defines the configuration for a Spark Engine runner.
 */
export interface ProcessingEngine {
    /**
     * The type of the engine configuration
     */
    type:    Type;
    config?: Config;
    /**
     * Spark Connect Remote URL.
     */
    remote?: string;
}

export interface Config {
    /**
     * Additional Spark configuration properties as key-value pairs.
     */
    extraConfig?: { [key: string]: any };
    /**
     * Temporary path to store the data.
     */
    tempPath?: string;
    [property: string]: any;
}

/**
 * The type of the engine configuration
 */
export enum Type {
    Native = "Native",
    Spark = "Spark",
}

/**
 * Profile sample configuration supporting static and dynamic sampling strategies.
 */
export interface ProfileSampleConfig {
    config?: ICSamplingConfig;
    /**
     * Type of sampling to apply. STATIC: fixed sample size. DYNAMIC: sample size determined at
     * runtime based on row count thresholds.
     */
    sampleConfigType?: SampleConfigType;
}

/**
 * Configuration for dynamic sampling based on table row count.
 *
 * Configuration for static sampling based on table row count.
 */
export interface ICSamplingConfig {
    /**
     * Set to true to dynamically determine sampling percentage based on row count thresholds.
     * If false, the thresholds values passed will be used as the sampling configuration.
     */
    smartSampling?: boolean;
    /**
     * Row count thresholds for sampling. Evaluated in order from highest to lowest threshold.
     * Tables below the lowest threshold are profiled at 100% (no sampling).
     */
    thresholds?: Threshold[];
    /**
     * Percentage of data or no. of rows used to compute the profiler metrics and run data
     * quality tests
     */
    profileSample?:      number;
    profileSampleType?:  ProfileSampleType;
    samplingMethodType?: SamplingMethodType;
}

/**
 * Type of Profile Sample (percentage or rows)
 */
export enum ProfileSampleType {
    Percentage = "PERCENTAGE",
    Rows = "ROWS",
}

/**
 * Type of Sampling Method (BERNOULLI or SYSTEM)
 */
export enum SamplingMethodType {
    Bernoulli = "BERNOULLI",
    System = "SYSTEM",
}

export interface Threshold {
    /**
     * Sample percentage or row count to use for tables at or above this threshold
     */
    profileSample:      number;
    profileSampleType?: ProfileSampleType;
    /**
     * Minimum row count for this tier to apply
     */
    rowCountThreshold:   number;
    samplingMethodType?: SamplingMethodType;
}

/**
 * Type of sampling to apply. STATIC: fixed sample size. DYNAMIC: sample size determined at
 * runtime based on row count thresholds.
 */
export enum SampleConfigType {
    Dynamic = "DYNAMIC",
    Static = "STATIC",
}

/**
 * Pipeline type
 *
 * Profiler Source Config Pipeline type
 */
export enum ProfilerConfigType {
    Profiler = "Profiler",
}
