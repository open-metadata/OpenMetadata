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
 * Context Health settings (a Collate feature), read and written by admins through
 * `/v1/system/settings` with config type `contextHealthSettings`. Rules have their own
 * endpoints and are not part of the settings.
 */
export interface ContextHealthSettings {
    /**
     * Settings for finding and judging conflicting definitions.
     */
    conflicts?: Conflicts;
    /**
     * Minimum evidence before a fix is proposed.
     */
    fixThresholds?: FixThresholds;
    /**
     * Who sees sample questions.
     */
    privacy?: Privacy;
    /**
     * Cron schedule of the analysis run.
     */
    schedule?: string;
    /**
     * Toggleable signals and their thresholds; see `GET /v1/contextHealth/signals` for limits.
     */
    signals?: SignalSetting[];
    /**
     * Surfaces left out of the analysis.
     */
    surfaces?: Surfaces;
    /**
     * Ranking weights.
     */
    weights?: Weights;
}

/**
 * Settings for finding and judging conflicting definitions.
 */
export interface Conflicts {
    /**
     * Maximum new definition pairs the conflict judge assesses per analysis run. Pairs over the
     * cap wait for later runs, and 0 turns judging off.
     */
    maxJudgedPerRun?: number;
    /**
     * Maximum changed definitions the look-alike search reads per analysis run. Remaining
     * definitions are searched in later runs, and 0 turns look-alike search off.
     */
    maxSearchedPerRun?: number;
}

/**
 * Minimum evidence before a fix is proposed.
 */
export interface FixThresholds {
    /**
     * Conversations.
     */
    minConversations?: number;
    /**
     * Distinct users.
     */
    minUsers?: number;
}

/**
 * Who sees sample questions.
 */
export interface Privacy {
    /**
     * Who sees sample questions.
     */
    sampleVisibility?: SampleVisibility;
}

/**
 * Who sees sample questions.
 */
export enum SampleVisibility {
    Admins = "ADMINS",
    Nobody = "NOBODY",
}

/**
 * One toggleable signal.
 */
export interface SignalSetting {
    /**
     * The signal code. Collate defines the codes and the server rejects unknown ones.
     */
    code: string;
    /**
     * Whether it is on.
     */
    enabled: boolean;
    /**
     * The threshold, for signals that have one.
     */
    threshold?: number | null;
}

/**
 * Surfaces left out of the analysis.
 */
export interface Surfaces {
    /**
     * Excluded surfaces.
     */
    excluded?: string[];
}

/**
 * Ranking weights.
 *
 * Ranking weights. The ranking uses users, accuracy, readiness and effort; tokens and speed
 * stay 0 and hidden until those figures exist.
 */
export interface Weights {
    /**
     * Weight of accuracy gain.
     */
    accuracy?: number;
    /**
     * Weight of effort.
     */
    effort?: number;
    /**
     * Weight of readiness gain.
     */
    readiness?: number;
    /**
     * Weight of speed. Not used in v1.
     */
    speed?: number;
    /**
     * Weight of token savings. Not used in v1.
     */
    tokens?: number;
    /**
     * Weight of users helped.
     */
    users?: number;
}
