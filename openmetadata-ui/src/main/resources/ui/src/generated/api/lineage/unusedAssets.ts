/**
 * One page of assets with nothing downstream and no use in the last 30 days.
 */
export interface UnusedAssets {
    /**
     * False when there are more assets in there than one request looks at, 10,000. Look in a
     * smaller container then.
     */
    complete: boolean;
    data:     any[];
    /**
     * Unused assets on every page together.
     */
    total: number;
    /**
     * False when no asset in there has any recorded use, which usually means that no usage is
     * ingested.
     */
    usageKnown: boolean;
}
