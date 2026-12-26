package io.github.vtallahq.rebase.chaos;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** The migrator is judged by the answer key, so nothing it is built from may know about it. */
class AnswerKeyIsolationTest {
  private static final Pattern KEY =
      Pattern.compile(
          "answer[-_]?key|rebase\\.seed|<artifactId>(seed|chaos)<", Pattern.CASE_INSENSITIVE);

  @Test
  void noServiceMentionsTheKeyOrTheSeedModule() throws Exception {
    for (String module : List.of("rules", "scheduler", "migrator")) {
      Path root = Path.of("..", module);
      try (Stream<Path> files = Files.walk(root)) {
        List<Path> main =
            files
                .filter(f -> !f.toString().contains("target"))
                .filter(f -> f.toString().matches(".*(main.*\\.(java|yml|sql)|pom\\.xml)"))
                .toList();
        assertThat(main).as(module).isNotEmpty();
        for (Path f : main) {
          assertThat(KEY.matcher(Files.readString(f)).find()).as(f.toString()).isFalse();
        }
      }
    }
  }
}
