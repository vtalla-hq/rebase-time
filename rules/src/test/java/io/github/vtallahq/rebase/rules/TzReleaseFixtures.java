package io.github.vtallahq.rebase.rules;

import java.util.HashMap;
import java.util.Map;

/** Small made-up releases for cases the real data does not contain. */
final class TzReleaseFixtures {
  private TzReleaseFixtures() {}

  static Map<String, String> files(String version, String publishedAt, String zones) {
    Map<String, String> files = new HashMap<>();
    for (String name :
        "africa antarctica asia australasia northamerica southamerica etcetera factory backward"
            .split(" ")) {
      files.put(name, "");
    }
    files.put("europe", zones);
    files.put("version", version + "\n");
    files.put("NEWS", "News\n\nRelease " + version + " - " + publishedAt + "\n");
    return files;
  }

  static TzRelease release(String version, String publishedAt, String zones) {
    return TzRelease.fromFiles(files(version, publishedAt, zones));
  }
}
