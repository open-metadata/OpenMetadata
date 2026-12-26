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

package org.openmetadata.service.security.policyevaluator;

import java.util.List;
import java.util.Set;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.TagLabel;

/**
 * The stored resource together with the labels the current write adds or removes.
 *
 * <p>An update is authorized against the stored entity, so a condition can see the tags the asset
 * carries but not the ones the request is about to add or take away. Re-running the decision
 * against this context lets {@code matchAnyClassification()} answer from the write itself. Every other
 * attribute delegates to the stored resource, as {@link UpdatedDomainsResourceContext} does, so the
 * second pass can only differ on conditions that read the changed labels.
 */
public record ChangedTagsResourceContext(
    ResourceContextInterface storedResource, List<TagLabel> changedTags)
    implements ResourceContextInterface {

  public ChangedTagsResourceContext {
    changedTags = List.copyOf(changedTags);
  }

  @Override
  public String getResource() {
    return storedResource.getResource();
  }

  @Override
  public List<EntityReference> getOwners() {
    return storedResource.getOwners();
  }

  @Override
  public List<TagLabel> getTags() {
    return storedResource.getTags();
  }

  @Override
  public EntityInterface getEntity() {
    return storedResource.getEntity();
  }

  @Override
  public EntityInterface getResolvedEntity() {
    return storedResource.getResolvedEntity();
  }

  @Override
  public Set<String> getLoadedFields() {
    return storedResource.getLoadedFields();
  }

  @Override
  public EntityReference getServiceReference() {
    return storedResource.getServiceReference();
  }

  @Override
  public List<EntityReference> getDomains() {
    return storedResource.getDomains();
  }

  @Override
  public List<TagLabel> getChangedTags() {
    return changedTags;
  }
}
