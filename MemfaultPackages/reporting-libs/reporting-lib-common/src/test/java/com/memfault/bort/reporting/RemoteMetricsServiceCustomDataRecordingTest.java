package com.memfault.bort.reporting;

import android.content.ContentResolver;
import android.content.ContextWrapper;
import java.io.File;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

import static java.util.Collections.emptyList;
import static org.junit.Assert.assertEquals;

public class RemoteMetricsServiceCustomDataRecordingTest {
  private final AtomicInteger sends = new AtomicInteger();
  private final ContextWrapper context = new ContextWrapper(null) {
    @Override public ContentResolver getContentResolver() {
      sends.incrementAndGet();
      return null;
    }
  };
  private final CustomDataRecording recording =
      new CustomDataRecording(new File("/data/coredump.bin"), "reason", emptyList(), 0, 0);

  @Test
  public void immediateDoesNotSendAfterShutdown() throws Exception {
    RemoteMetricsService service =
        new RemoteMetricsService.Builder().context(context).immediate(true).build();

    service.shutdown();

    assertEquals(CustomDataRecordingResult.ERROR, service.addCustomDataRecording(recording).get());
    assertEquals(0, sends.get());
  }

  @Test
  public void defaultDoesNotSendAfterShutdown() throws Exception {
    RemoteMetricsService service = new RemoteMetricsService.Builder().context(context).build();

    service.shutdown();

    assertEquals(CustomDataRecordingResult.ERROR, service.addCustomDataRecording(recording).get());
    assertEquals(0, sends.get());
  }
}
