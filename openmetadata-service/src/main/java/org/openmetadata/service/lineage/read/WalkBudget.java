package org.openmetadata.service.lineage.read;

import java.time.Duration;

/** How much one walk may read before it stops and says why. */
public record WalkBudget(int maxNodes, int maxEdges, Duration maxTime) {}
