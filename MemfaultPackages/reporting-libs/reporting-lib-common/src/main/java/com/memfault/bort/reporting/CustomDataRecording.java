package com.memfault.bort.reporting;

import android.os.ParcelFileDescriptor;
import java.io.File;
import java.util.Collections;
import java.util.List;

/**
 * A Custom Data Recording, an arbitrary file uploaded to Memfault.
 *
 * <p>Either a {@link File} or a {@link ParcelFileDescriptor} provides the content. A file is
 * opened and closed by the library. A file descriptor is owned by the caller, who must close it
 * once the returned future completes.</p>
 */
public class CustomDataRecording {
  public final File file;
  public final ParcelFileDescriptor fileDescriptor;
  public final String fileName;
  public final String reason;
  public final List<String> mimeTypes;
  public final long startTimeMs;
  public final long durationMs;

  /**
   * Creates a recording from a file.
   *
   * @param file the recording, the file name is used as the CDR name.
   * @param reason why the recording was captured, e.g. "mcu-coredump".
   * @param mimeTypes the recording's mimetypes, e.g. "application/octet-stream". May be empty.
   * @param startTimeMs wall clock time when the recording started.
   * @param durationMs how long the recording spans, or 0.
   */
  public CustomDataRecording(File file, String reason, List<String> mimeTypes, long startTimeMs,
      long durationMs) {
    this(file, null, file != null ? file.getName() : null, reason, mimeTypes, startTimeMs,
        durationMs);
  }

  /**
   * Creates a recording from a file descriptor.
   *
   * @param fileDescriptor the recording's content, read from its current position to its end. A
   *     pipe must deliver all of its data within 1 minute, or the result is an error.
   * @param fileName the name of the recording's file.
   * @param reason why the recording was captured, e.g. "mcu-coredump".
   * @param mimeTypes the recording's mimetypes, e.g. "application/octet-stream". May be empty.
   * @param startTimeMs wall clock time when the recording started.
   * @param durationMs how long the recording spans, or 0.
   */
  public CustomDataRecording(ParcelFileDescriptor fileDescriptor, String fileName, String reason,
      List<String> mimeTypes, long startTimeMs, long durationMs) {
    this(null, fileDescriptor, fileName, reason, mimeTypes, startTimeMs, durationMs);
  }

  private CustomDataRecording(File file, ParcelFileDescriptor fileDescriptor, String fileName,
      String reason, List<String> mimeTypes, long startTimeMs, long durationMs) {
    this.file = file;
    this.fileDescriptor = fileDescriptor;
    this.fileName = fileName;
    this.reason = reason;
    this.mimeTypes = mimeTypes != null ? mimeTypes : Collections.emptyList();
    this.startTimeMs = startTimeMs;
    this.durationMs = durationMs;
  }

  /**
   * Checks whether the recording is valid, returning the error message if it isn't.
   */
  public String validate() {
    if (file == null && fileDescriptor == null) {
      return "Custom data recording must have a file or a file descriptor";
    }
    if (fileName == null || fileName.trim().isEmpty()) {
      return "Custom data recording file name must not be empty";
    }
    if (reason == null || reason.trim().isEmpty()) {
      return "Custom data recording reason must not be empty";
    }
    for (String mimeType : mimeTypes) {
      if (mimeType == null) {
        return "Custom data recording mimetypes must not be null";
      }
    }
    if (durationMs < 0) {
      return "Custom data recording duration must not be negative";
    }
    return null;
  }

  @Override public String toString() {
    return "CustomDataRecording{"
        + "fileName='" + fileName + '\''
        + ", reason='" + reason + '\''
        + ", mimeTypes=" + mimeTypes
        + '}';
  }
}
