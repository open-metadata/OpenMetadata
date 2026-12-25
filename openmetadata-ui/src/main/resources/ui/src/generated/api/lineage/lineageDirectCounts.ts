/**
 * How many assets each of some assets is joined to directly. Deleted assets, and those the
 * caller may not view, are not counted.
 */
export interface LineageDirectCounts {
    data: AssetCounts[];
}

export interface AssetCounts {
    downstream: number;
    id:         string;
    upstream:   number;
}
