package org.openmetadata.mcp.tools;

import jakarta.ws.rs.core.SecurityContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.openmetadata.mcp.util.ResponseBudget;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.BusinessProcessUsage;
import org.openmetadata.schema.api.data.BusinessProcessUsageList;
import org.openmetadata.service.Entity;
import org.openmetadata.service.businessprocess.ElementLinks;
import org.openmetadata.service.jdbi3.BusinessProcessRepository;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ViewPermissionFilter;

/**
 * The published business processes that use an asset, and the steps that do. The asset's own page
 * answers "what depends on this" without a call per process.
 */
final class BusinessProcessUsages {
  static final int MAX_PROCESSES = 25;

  /** A fraction of the response budget, so a busy asset cannot crowd out the rest of its read. */
  private static final double BUDGET_SHARE = 0.25;

  private BusinessProcessUsages() {}

  /** What fits of the first {@link #MAX_PROCESSES}, and how many business processes use it. */
  record Page(List<Map<String, Object>> processes, int total) {
    boolean truncated() {
      return processes.size() < total;
    }
  }

  static Page of(Authorizer authorizer, SecurityContext securityContext, EntityInterface<?> asset) {
    BusinessProcessRepository repository =
        (BusinessProcessRepository) Entity.getEntityRepository(Entity.BUSINESS_PROCESS);
    List<BusinessProcessUsage> usages = repository.usages(asset.getEntityReference());
    Set<UUID> hidden =
        new ViewPermissionFilter(authorizer)
            .hiddenIds(
                securityContext,
                usages.stream().map(BusinessProcessUsage::getBusinessProcess).toList());
    BusinessProcessUsageList shown = ElementLinks.shownUsages(usages, hidden, MAX_PROCESSES);
    List<Map<String, Object>> processes =
        shown.getData().stream().map(BusinessProcessUsages::entry).toList();
    long budget = (long) (ResponseBudget.defaultBudgetChars() * BUDGET_SHARE);
    return new Page(
        processes.subList(0, ResponseBudget.fitWithin(processes, budget).count()),
        shown.getTotal());
  }

  private static Map<String, Object> entry(BusinessProcessUsage usage) {
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("businessProcess", usage.getBusinessProcess().getFullyQualifiedName());
    entry.put(
        "steps",
        usage.getSteps().stream()
            .map(
                step ->
                    Map.of(
                        "id",
                        step.getId(),
                        "name",
                        step.getName(),
                        "access",
                        step.getAccess().value()))
            .toList());
    entry.put("stepCount", usage.getStepCount());
    return entry;
  }
}
