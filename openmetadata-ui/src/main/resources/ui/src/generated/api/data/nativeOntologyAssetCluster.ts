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
 * A native concept with the catalog assets bound to it that the caller may view.
 */
export interface NativeOntologyAssetCluster {
    /**
     * Cursor the concept's bindings endpoint accepts for the next page of viewable assets.
     * Absent when this page holds every viewable asset.
     */
    after?: string;
    /**
     * Number of bound assets the caller may view.
     */
    assetCount: number;
    /**
     * First page of viewable assets, ordered by asset id.
     */
    assets: Asset[];
    /**
     * Concept represented by the cluster.
     */
    concept: EntityReference;
    /**
     * How many records the concept has, from the stored profiles of its identity table. Absent
     * when the concept binds no table.
     */
    records?: NativeOntologyCount;
}

export interface Asset {
    asset: EntityReference;
    /**
     * Number of column paths bound on this asset.
     */
    columnCount: number;
    /**
     * Time the asset's latest stored profile was taken. Present only for a table the caller may
     * view the data profile of that has a stored profile.
     */
    profiledAt?: number;
    /**
     * Row count of the asset's latest stored profile, always measured on the whole table.
     * Present only for a table the caller may view the data profile of, whose latest profile
     * records a row count.
     */
    rowCount?: number;
    /**
     * True when that profile's column metrics were computed on a sample, as the profile itself
     * records through its profileSample and profileSampleType. Nothing else is read, so a
     * profile computed on a partition or a custom query reports false. Present exactly when
     * profiledAt is.
     */
    sampled?: boolean;
    /**
     * Service type of the asset, for asset types that record one.
     */
    serviceType?: string;
}

/**
 * This schema defines the EntityReference type used for referencing an entity.
 * EntityReference is used for capturing relationships from one entity to another. For
 * example, a table has an attribute called database of type EntityReference that captures
 * the relationship of a table `belongs to a` database.
 *
 * Concept represented by the cluster.
 */
export interface EntityReference {
    /**
     * If true the entity referred to has been soft-deleted.
     */
    deleted?: boolean;
    /**
     * Optional description of entity.
     */
    description?: string;
    /**
     * Display Name that identifies this entity.
     */
    displayName?: string;
    /**
     * Fully qualified name of the entity instance. For entities such as tables, databases
     * fullyQualifiedName is returned in this field. For entities that don't have name hierarchy
     * such as `user` and `team` this will be same as the `name` field.
     */
    fullyQualifiedName?: string;
    /**
     * Link to the entity resource.
     */
    href?: string;
    /**
     * Unique identifier that identifies an entity instance.
     */
    id: string;
    /**
     * If true the relationship indicated by this entity reference is inherited from the parent
     * entity.
     */
    inherited?: boolean;
    /**
     * Name of the entity instance.
     */
    name?: string;
    /**
     * Entity type/class name - Examples: `database`, `table`, `metrics`, `databaseService`,
     * `dashboardService`...
     */
    type: string;
}

/**
 * How many records the concept has, from the stored profiles of its identity table. Absent
 * when the concept binds no table.
 *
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
