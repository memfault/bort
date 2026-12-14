package com.memfault.bort.java.reporting;

import android.annotation.SuppressLint;
import android.os.ParcelFileDescriptor;
import com.memfault.bort.reporting.CustomDataRecording;
import com.memfault.bort.reporting.CustomDataRecordingResult;
import com.memfault.bort.reporting.FinishReport;
import com.memfault.bort.reporting.MetricValue;
import com.memfault.bort.reporting.RemoteMetricsService;
import com.memfault.bort.reporting.StartReport;
import java.io.File;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static com.memfault.bort.java.reporting.Metric.timestamp;
import static com.memfault.bort.java.reporting.Metric.uptime;
import static com.memfault.bort.reporting.MetricValue.MetricJsonFields.REPORTING_CLIENT_VERSION;
import static com.memfault.bort.reporting.RemoteMetricsService.HEARTBEAT_REPORT;
import static com.memfault.bort.reporting.RemoteMetricsService.SESSION_REPORT;

/**
 * Entry point to Memfault's Reporting library.
 * <p>
 * Sample usage:
 * </p>
 * <pre>
 * Counter counter = Reporting.report().counter("api-count");
 * ...
 * counter.increment();
 * </pre>
 *
 * @see <a href="https://mflt.io/android-custom-metrics">Custom Metrics</a> for more information.
 */
public class Reporting {
  @SuppressLint("StaticFieldLeak")
  private static final RemoteMetricsService remoteMetricsService =
      new RemoteMetricsService.Builder()
          .immediate(true)
          .build();

  /**
   * Default report. Values are aggregated using the default Bort heartbeat period.
   */
  public static Report report() {
    return new Report(remoteMetricsService, HEARTBEAT_REPORT, null);
  }

  /**
   * Session. Values are aggregated by the length of each individual session with the same name.
   * <p>
   * Session names must match {@link RemoteMetricsService.SESSION_NAME_REGEX}, not be a
   * {@link RemoteMetricsService.RESERVED_REPORT_NAMES}, and not be null.
   * </p>
   */
  public static Report session(String name) {
    return new Report(remoteMetricsService, SESSION_REPORT, name);
  }

  /**
   * Start a session.
   * <p>
   * Session names must match {@link RemoteMetricsService.SESSION_NAME_REGEX}, not be a
   * {@link RemoteMetricsService.RESERVED_REPORT_NAMES}, and not be null.
   * </p>
   */
  public static CompletableFuture<Boolean> startSession(String name) {
    return startSession(name, timestamp(), uptime());
  }

  /**
   * Start a session.
   * <p>
   * Session names must match {@link RemoteMetricsService.SESSION_NAME_REGEX}, not be a
   * {@link RemoteMetricsService.RESERVED_REPORT_NAMES}, and not be null.
   * </p>
   *
   * @deprecated Consider using the startSession variant which takes an uptime, otherwise
   *     the current uptime will be used.
   */
  public static CompletableFuture<Boolean> startSession(String name, long timestampMs) {
    return startSession(name, timestampMs, MetricValue.INVALID_UPTIME);
  }

  /**
   * Start a session.
   * <p>
   * Session names must match {@link RemoteMetricsService.SESSION_NAME_REGEX}, not be a
   * {@link RemoteMetricsService.RESERVED_REPORT_NAMES}, and not be null.
   * </p>
   * the current uptime will be used.
   */
  public static CompletableFuture<Boolean> startSession(String name, long timestampMs,
      long uptimeMs) {
    return remoteMetricsService.startReport(
        new StartReport(
            timestampMs,
            uptimeMs,
            REPORTING_CLIENT_VERSION,
            SESSION_REPORT,
            name
        )
    );
  }

  /**
   * Finish a session.
   */
  public static CompletableFuture<Boolean> finishSession(String name) {
    return finishSession(name, timestamp(), uptime());
  }

  /**
   * Finish a session.
   *
   * @deprecated Consider using the finishSession variant that takes an uptime.
   */
  public static CompletableFuture<Boolean> finishSession(String name, long timestampMs) {
    return finishSession(name, timestampMs, MetricValue.INVALID_UPTIME);
  }

  /**
   * Finish a session.
   */
  public static CompletableFuture<Boolean> finishSession(String name,
      long timestampMs,
      long uptimeMs) {
    return remoteMetricsService.finishReport(
        new FinishReport(
            timestampMs,
            uptimeMs,
            REPORTING_CLIENT_VERSION,
            SESSION_REPORT,
            /* startNextReport */ false,
            name
        )
    );
  }

  /**
   * Uploads a file to Memfault as a Custom Data Recording.
   * See {@link #addCustomDataRecording(CustomDataRecording)}.
   *
   * @param reason why the recording was captured, e.g. "mcu-coredump".
   * @param mimeTypes the recording's mimetypes, e.g. "application/octet-stream". May be empty.
   */
  public static CompletableFuture<CustomDataRecordingResult> addCustomDataRecording(File file,
      String reason, List<String> mimeTypes) {
    return addCustomDataRecording(new CustomDataRecording(file, reason, mimeTypes, timestamp(), 0));
  }

  /**
   * Uploads the content of a file descriptor to Memfault as a Custom Data Recording. The caller
   * owns the file descriptor and must close it once the returned future completes. A pipe must
   * deliver all of its data within 1 minute, or the result is an error. See
   * {@link #addCustomDataRecording(CustomDataRecording)}.
   *
   * @param fileName the name of the recording's file, as shown in Memfault.
   * @param reason why the recording was captured, e.g. "mcu-coredump".
   * @param mimeTypes the recording's mimetypes, e.g. "application/octet-stream". May be empty.
   */
  public static CompletableFuture<CustomDataRecordingResult> addCustomDataRecording(
      ParcelFileDescriptor fileDescriptor, String fileName, String reason,
      List<String> mimeTypes) {
    return addCustomDataRecording(
        new CustomDataRecording(fileDescriptor, fileName, reason, mimeTypes, timestamp(), 0));
  }

  /**
   * Uploads a Custom Data Recording to Memfault.
   * <p>
   * The returned future completes once Bort has copied or rejected it.
   * The copy always runs on a background thread.
   * </p>
   */
  public static CompletableFuture<CustomDataRecordingResult> addCustomDataRecording(
      CustomDataRecording recording) {
    return remoteMetricsService.addCustomDataRecording(recording);
  }
}
