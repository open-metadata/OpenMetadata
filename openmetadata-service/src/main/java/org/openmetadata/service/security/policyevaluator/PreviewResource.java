package org.openmetadata.service.security.policyevaluator;

import java.util.List;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.permissions.AccessCheck;
import org.openmetadata.schema.api.permissions.AccessPrincipal;
import org.openmetadata.schema.api.permissions.AccessWhatIf;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.service.Entity;
import org.openmetadata.service.ResourceRegistry;
import org.openmetadata.service.exception.EntityNotFoundException;

/** A missing override preserves the stored attribute. An empty array clears it for this check. */
record PreviewResource(
    String resource, ResourceContext<?> asset, AccessWhatIf overrides, List<EntityReference> owners)
    implements ResourceContextInterface {
  static PreviewResource type(String resource) {
    return new PreviewResource(resource, null, null, null);
  }

  static PreviewResource resolve(AccessCheck check) {
    final String resource = ResourceRegistry.getResourceDescriptor(check.getResource()).getName();
    final AccessWhatIf changes = check.getWhatIf();
    final ResourceContext<?> asset =
        check.getAssetFqn() == null
            ? null
            : new ResourceContext<>(resource, null, check.getAssetFqn(), Include.NON_DELETED);
    if (asset != null && asset.getEntity() == null) {
      throw EntityNotFoundException.byName(check.getAssetFqn());
    }
    final List<EntityReference> owners =
        changes != null && changes.getOwners() != null
            ? changes.getOwners().stream().map(PreviewResource::owner).toList()
            : asset == null ? null : asset.getOwners();
    return new PreviewResource(resource, asset, changes, owners);
  }

  private static EntityReference owner(AccessPrincipal owner) {
    if (owner == null) {
      throw new IllegalArgumentException("Missing whatIf.owners entry");
    }
    return Entity.getEntityReferenceByName(
        owner.getType().value(), owner.getName(), Include.NON_DELETED);
  }

  @Override
  public String getResource() {
    return resource;
  }

  @Override
  public boolean isEntityTypeLevel() {
    return asset == null
        && (overrides == null
            || (overrides.getOwners() == null
                && overrides.getTags() == null
                && overrides.getDomains() == null));
  }

  @Override
  public EntityInterface<?> getEntity() {
    return asset == null ? null : asset.getEntity();
  }

  @Override
  public List<EntityReference> getOwners() {
    return owners;
  }

  @Override
  public List<TagLabel> getTags() {
    return overrides != null && overrides.getTags() != null
        ? overrides.getTags().stream().map(tag -> new TagLabel().withTagFQN(tag)).toList()
        : asset == null ? null : asset.getTags();
  }

  @Override
  public List<EntityReference> getDomains() {
    return overrides != null && overrides.getDomains() != null
        ? overrides.getDomains().stream()
            .map(
                domain ->
                    new EntityReference().withType(Entity.DOMAIN).withFullyQualifiedName(domain))
            .toList()
        : asset == null ? null : asset.getDomains();
  }

  @Override
  public EntityReference getServiceReference() {
    return asset == null ? null : asset.getServiceReference();
  }

  @Override
  public List<TagLabel> getServiceTags() {
    return Entity.getServiceEntityTypes().contains(resource)
        ? getTags()
        : asset == null ? List.of() : asset.getServiceTags();
  }

  @Override
  public String getServiceType() {
    return asset == null ? null : asset.getServiceType();
  }

  @Override
  public String getServiceEnvironment() {
    return asset == null ? null : asset.getServiceEnvironment();
  }
}
