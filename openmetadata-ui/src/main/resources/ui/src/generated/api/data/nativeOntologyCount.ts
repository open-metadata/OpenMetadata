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
 * A count that the stored profiles of a table give exactly, or the reason they do not. A
 * count is exact or it is absent: a profile's row count is never used, because the profiler
 * may take it from the engine's catalog, which can be an estimate.
 */
export interface NativeOntologyCount {
    /**
     * Time of the profile run whose metrics gave the count. Present exactly when state is exact.
     */
    profiledAt?: number;
    /**
     * exact: the stored profiles give the number. noIdentityTable: the class binds tables and
     * none is its identity table. identityTableHidden: the class has an identity table that the
     * caller may not view, or that is deleted. noProfile: the caller may not view the data
     * profile of the table, or the table has no stored profile. joinNotConfirmed: the relation
     * has a join onto the identity table of the related class and it is not confirmed. noJoin:
     * the relation has no join onto it. notDerivable: the stored profiles cannot give the exact
     * number, and a query over the table could.
     */
    state: RecordsState;
    /**
     * The count. Present exactly when state is exact.
     */
    value?: number;
}

/**
 * exact: the stored profiles give the number. noIdentityTable: the class binds tables and
 * none is its identity table. identityTableHidden: the class has an identity table that the
 * caller may not view, or that is deleted. noProfile: the caller may not view the data
 * profile of the table, or the table has no stored profile. joinNotConfirmed: the relation
 * has a join onto the identity table of the related class and it is not confirmed. noJoin:
 * the relation has no join onto it. notDerivable: the stored profiles cannot give the exact
 * number, and a query over the table could.
 */
export enum RecordsState {
    Exact = "exact",
    IdentityTableHidden = "identityTableHidden",
    JoinNotConfirmed = "joinNotConfirmed",
    NoIdentityTable = "noIdentityTable",
    NoJoin = "noJoin",
    NoProfile = "noProfile",
    NotDerivable = "notDerivable",
}
