package com.memfault.bort.reporting;

/**
 * Outcome of submitting a {@link CustomDataRecording} to Bort.
 */
public enum CustomDataRecordingResult {
  /** Bort accepted the recording and enqueued it for upload. */
  SUCCESS,
  /** The recording is larger than the maximum size allowed by the Bort SDK settings. */
  TOO_LARGE,
  /** Too many recordings were submitted recently, or are being copied, on this device. */
  RATE_LIMITED,
  /** Bort is installed but not enabled. */
  BORT_DISABLED,
  /** Bort is not installed, or is too old to accept custom data recordings. */
  BORT_UNAVAILABLE,
  /** The recording is missing a required field, or its file could not be opened. */
  INVALID_ARGUMENTS,
  /** Any other error. */
  ERROR;

  /**
   * Parses the result name returned by Bort, mapping unknown values to {@link #ERROR}.
   */
  public static CustomDataRecordingResult fromName(String name) {
    if (name == null) {
      return ERROR;
    }
    try {
      return valueOf(name);
    } catch (IllegalArgumentException e) {
      return ERROR;
    }
  }
}
