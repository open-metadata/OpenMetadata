package org.openmetadata.service.search.lineage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.type.EntityReference;

class HiddenAssetsTest {
  private static final EntityReference SHOWN = asset();
  private static final EntityReference SECRET = asset();
  private static final EntityReference LATER = asset();

  private final List<EntityReference> asked = new ArrayList<>();
  private final HiddenAssets hidden =
      new HiddenAssets(
          assets -> {
            asked.addAll(assets);
            return Set.of(SECRET.getId());
          });

  @Test
  void namesTheAssetsTheCallerMayNotView() {
    assertEquals(Set.of(SECRET.getId()), hidden.apply(List.of(SHOWN, SECRET)));
  }

  @Test
  void decidesEachAssetOnce() {
    hidden.apply(List.of(SHOWN, SECRET));
    hidden.apply(List.of(SHOWN, SECRET, LATER));
    assertEquals(List.of(SHOWN, SECRET, LATER), asked);
  }

  @Test
  void remembersThatAnAssetIsHidden() {
    hidden.apply(List.of(SECRET));
    assertEquals(Set.of(SECRET.getId()), hidden.apply(List.of(SECRET)));
  }

  @Test
  void doesNotNameHiddenAssetsNobodyAskedAbout() {
    hidden.apply(List.of(SECRET));
    assertEquals(Set.of(), hidden.apply(List.of(SHOWN)));
  }

  private static EntityReference asset() {
    return new EntityReference().withId(UUID.randomUUID()).withType("table");
  }
}
