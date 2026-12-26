package io.github.vtallahq.rebase.seed;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/** The truth about each seeded payment. Kept in a file, never in the database. */
public final class AnswerKey {
  public static final String HEADER =
      "payment_id,storage_case,occurrence_no,intended_local,intended_zone,correct_due_at,"
          + "stored_due_at,writer_tzdb_version";

  public record Answer(
      UUID paymentId,
      String storageCase,
      int occurrenceNo,
      LocalDateTime intendedLocal,
      String intendedZone,
      Instant correctDueAt,
      Instant storedDueAt,
      String writerTzdbVersion) {

    /** The stored time is not what the customer meant. */
    public boolean stale() {
      return !correctDueAt.equals(storedDueAt);
    }
  }

  private AnswerKey() {}

  public static void write(Path file, List<Answer> answers) throws IOException {
    if (file.toAbsolutePath().getParent() != null) {
      Files.createDirectories(file.toAbsolutePath().getParent());
    }
    Files.deleteIfExists(file);
    if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
      Files.createFile(
          file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
    }
    Files.write(
        file,
        (Iterable<String>)
            Stream.concat(Stream.of(HEADER), answers.stream().map(AnswerKey::line))::iterator);
  }

  public static List<Answer> read(Path file) throws IOException {
    List<String> lines = Files.readAllLines(file);
    if (lines.isEmpty() || !lines.getFirst().equals(HEADER)) {
      throw new IOException(file + " is not an answer key");
    }
    return lines.stream().skip(1).map(AnswerKey::parse).toList();
  }

  private static String line(Answer a) {
    return String.join(
        ",",
        a.paymentId().toString(),
        a.storageCase(),
        String.valueOf(a.occurrenceNo()),
        DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(a.intendedLocal()),
        a.intendedZone(),
        a.correctDueAt().toString(),
        a.storedDueAt().toString(),
        a.writerTzdbVersion());
  }

  private static Answer parse(String line) {
    String[] f = line.split(",", -1);
    return new Answer(
        UUID.fromString(f[0]),
        f[1],
        Integer.parseInt(f[2]),
        LocalDateTime.parse(f[3]),
        f[4],
        Instant.parse(f[5]),
        Instant.parse(f[6]),
        f[7]);
  }
}
