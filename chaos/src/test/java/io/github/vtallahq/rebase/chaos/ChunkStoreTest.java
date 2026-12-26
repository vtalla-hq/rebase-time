package io.github.vtallahq.rebase.chaos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChunkStoreTest {
  @Test
  void resumesAfterTheLastFinishedChunkAndAddsUp(@TempDir Path data) throws Exception {
    ChunkStore store = new ChunkStore(data, "a", "rows=1");
    store.save(1, Map.of("kills", 4L));
    store.save(2, Map.of("kills", 5L, "live.double_runs", 1L));
    Files.writeString(store.dir().resolve("unfinished.tmp"), "kills=99"); // died while saving

    ChunkStore resumed = new ChunkStore(data, "a", "rows=1");
    assertThat(resumed.next()).isEqualTo(3);
    assertThat(resumed.total())
        .containsEntry("kills", 9L)
        .containsEntry("chunks", 2L)
        .containsEntry("live.double_runs", 1L);
    assertThat(Results.safe(resumed.total())).isFalse();
  }

  @Test
  void refusesToMixExperiments(@TempDir Path data) throws Exception {
    new ChunkStore(data, "a", "claim=coarse");
    assertThatThrownBy(() -> new ChunkStore(data, "a", "claim=row-level"))
        .hasMessageContaining("claim=coarse");
  }
}
