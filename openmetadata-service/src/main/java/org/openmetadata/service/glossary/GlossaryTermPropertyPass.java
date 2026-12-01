package org.openmetadata.service.glossary;

/**
 * What property work one pass of an update does. A same-session edit replays the update: once
 * against the stored entity, once towards the pre-session version, and again from it. Only the
 * first pass diffs the stored entity against the edit the caller sent, so it alone checks the edit
 * and removes values below. The later passes compare against versions the edit never ran against,
 * so they only record the changes.
 */
public enum GlossaryTermPropertyPass {
  SKIP,
  RECORD,
  CHECK_AND_PURGE;

  public static GlossaryTermPropertyPass of(
      final boolean revertingToPreviousVersion, final boolean storedEditChecked) {
    if (revertingToPreviousVersion) {
      return SKIP;
    }
    return storedEditChecked ? RECORD : CHECK_AND_PURGE;
  }

  public boolean records() {
    return this != SKIP;
  }

  public boolean checks() {
    return this == CHECK_AND_PURGE;
  }

  public boolean purges() {
    return this == CHECK_AND_PURGE;
  }
}
