package com.memfault.bort.reporting;

import java.io.File;
import java.util.List;
import org.junit.Test;

import static java.util.Arrays.asList;
import static java.util.Collections.emptyList;
import static java.util.Collections.singletonList;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public class CustomDataRecordingTest {
  private static final File FILE = new File("/data/coredump.bin");
  private static final String MIME_TYPE = "application/octet-stream";

  @Test
  public void validRecording() {
    CustomDataRecording recording =
        new CustomDataRecording(FILE, "mcu-coredump", singletonList(MIME_TYPE), 1000, 0);

    assertNull(recording.validate());
    assertEquals("coredump.bin", recording.fileName);
  }

  @Test
  public void acceptsAnyMimeTypes() {
    assertNull(new CustomDataRecording(FILE, "reason", emptyList(), 0, 0).validate());
    assertNull(new CustomDataRecording(FILE, "reason", null, 0, 0).validate());
    assertNull(new CustomDataRecording(FILE, "reason", asList(MIME_TYPE, ""), 0, 0).validate());
  }

  @Test
  public void acceptsListsThatRejectNullQueries() {
    assertNull(new CustomDataRecording(FILE, "reason", List.of(MIME_TYPE), 0, 0).validate());
  }

  @Test
  public void invalidRecordings() {
    assertNotNull(
        new CustomDataRecording((File) null, "reason", singletonList(MIME_TYPE), 0, 0).validate());
    assertNotNull(new CustomDataRecording(FILE, " ", singletonList(MIME_TYPE), 0, 0).validate());
    assertNotNull(
        new CustomDataRecording(FILE, "reason", asList(MIME_TYPE, null), 0, 0).validate());
    assertNotNull(
        new CustomDataRecording(FILE, "reason", singletonList(MIME_TYPE), 0, -1).validate());
    assertNotNull(
        new CustomDataRecording(null, "", "reason", singletonList(MIME_TYPE), 0, 0).validate());
  }

  @Test
  public void resultFromName() {
    assertEquals(CustomDataRecordingResult.SUCCESS,
        CustomDataRecordingResult.fromName("SUCCESS"));
    assertEquals(CustomDataRecordingResult.ERROR,
        CustomDataRecordingResult.fromName("SOMETHING_NEW"));
    assertEquals(CustomDataRecordingResult.ERROR, CustomDataRecordingResult.fromName(null));
  }
}
