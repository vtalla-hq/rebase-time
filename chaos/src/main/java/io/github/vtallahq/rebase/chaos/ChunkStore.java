package io.github.vtallahq.rebase.chaos;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** One small file per finished chunk, so a run stopped at any point carries on where it was. */
final class ChunkStore {
  private final Path dir;

  ChunkStore(Path data, String label, String experiment) throws IOException {
    dir = data.resolve(label);
    Files.createDirectories(dir);
    Path settings = dir.resolve("settings.txt");
    if (!Files.exists(settings)) {
      Files.writeString(settings, experiment);
    } else if (!Files.readString(settings).equals(experiment)) {
      throw new IllegalStateException(
          "Label "
              + label
              + " was started with other settings. Use another label, or these: "
              + Files.readString(settings));
    }
  }

  Path dir() {
    return dir;
  }

  int next() {
    int n = 1;
    while (Files.exists(file(n))) {
      n++;
    }
    return n;
  }

  void save(int chunk, Map<String, Long> metrics) throws IOException {
    List<String> lines = new ArrayList<>();
    new TreeMap<>(metrics).forEach((k, v) -> lines.add(k + "=" + v));
    Path half = dir.resolve("unfinished.tmp");
    Files.write(half, lines);
    Files.move(half, file(chunk), StandardCopyOption.ATOMIC_MOVE); // never half a chunk
  }

  /** Every metric added up, plus {@code chunks}. */
  Map<String, Long> total() throws IOException {
    Map<String, Long> sum = new TreeMap<>();
    int chunks = next() - 1;
    sum.put("chunks", (long) chunks);
    for (int n = 1; n <= chunks; n++) {
      for (String line : Files.readAllLines(file(n))) {
        String[] kv = line.split("=", 2);
        sum.merge(kv[0], Long.parseLong(kv[1]), Long::sum);
      }
    }
    return sum;
  }

  private Path file(int n) {
    return dir.resolve("chunk-%04d.txt".formatted(n));
  }
}
