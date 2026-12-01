package org.openmetadata.service.glossary;

/**
 * What property work one pass of a term update does. A same-session edit replays the update:
 * once against the stored term, once towards the pre-session version, and again from it. Only the
 * first pass diffs the stored term against the edit the caller sent, so it alone may remove
 * values below, and the pass towards the old version must not check the edit against it.
 */
public enum GlossaryTermPropertyPass {
  SKIP,
  CHECK,
  CHECK_AND_PURGE;

  public static GlossaryTermPropertyPass of(
      final boolean revertingToPreviousVersion, final boolean entriesPurged) {
    if (revertingToPreviousVersion) {
      return SKIP;
    }
    return entriesPurged ? CHECK : CHECK_AND_PURGE;
  }

  public boolean checks() {
    return this != SKIP;
  }

  public boolean purges() {
    return this == CHECK_AND_PURGE;
  }
}
