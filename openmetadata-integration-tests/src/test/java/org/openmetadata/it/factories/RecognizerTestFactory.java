package org.openmetadata.it.factories;

import org.openmetadata.schema.type.PredefinedRecognizer;

/** Recognizer configs for the tag and recognizer ITs. */
public final class RecognizerTestFactory {
  // The server treats a recognizer config as predefined only when its type says so
  private static final String PREDEFINED_TYPE = "predefined";

  private RecognizerTestFactory() {}

  public static PredefinedRecognizer predefined(final PredefinedRecognizer.Name name) {
    return new PredefinedRecognizer().withType(PREDEFINED_TYPE).withName(name);
  }
}
