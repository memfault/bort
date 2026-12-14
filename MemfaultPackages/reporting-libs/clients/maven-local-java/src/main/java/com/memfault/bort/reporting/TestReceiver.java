package com.memfault.bort.reporting;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import com.memfault.bort.java.reporting.Distribution;
import com.memfault.bort.java.reporting.Reporting;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;

import static com.memfault.bort.reporting.NumericAgg.COUNT;
import static com.memfault.bort.reporting.NumericAgg.MAX;
import static com.memfault.bort.reporting.NumericAgg.MEAN;
import static com.memfault.bort.reporting.NumericAgg.MIN;
import static com.memfault.bort.reporting.NumericAgg.SUM;
import static com.memfault.bort.reporting.StateAgg.TIME_PER_HOUR;
import static com.memfault.bort.reporting.StateAgg.TIME_TOTALS;
import static java.util.Arrays.asList;
import static java.util.Collections.singletonList;

public class TestReceiver extends BroadcastReceiver {
  private static final String TAG = "ReportingMavenJava";

  @Override
  public void onReceive(Context context, Intent intent) {
    if (intent == null) {
      return;
    }

    if ("com.memfault.intent.action.ADD_CDR".equals(intent.getAction())) {
      addCustomDataRecording(context, intent);
      return;
    }

    if ("com.memfault.intent.action.LOG_METRIC".equals(intent.getAction())) {

      List<NumericAgg> numericAggs = asList(COUNT, NumericAgg.LATEST_VALUE, MAX, MEAN, MIN, SUM);
      List<StateAgg> stateAggs = asList(TIME_TOTALS, TIME_PER_HOUR, StateAgg.LATEST_VALUE);

      Reporting.report()
          .counter("reporting-maven-local-java-counter")
          .increment();
      Reporting.report()
          .sync(true)
          .record(true);
      Reporting.report()
          .successOrFailure("reporting-maven-local-java-sf")
          .record(false);
      Reporting.report()
          .distribution("reporting-maven-local-java-dist", numericAggs)
          .record(100.0);
      Reporting.report()
          .stringStateTracker("reporting-maven-local-java-sst", stateAggs)
          .state("stated");
      Reporting.report()
          .boolStateTracker("reporting-maven-local-java-bst", stateAggs)
          .state(false);
      Reporting.report()
          .stringProperty("reporting-maven-local-java-sp", true)
          .update("record");
      Reporting.report()
          .numberProperty("reporting-maven-local-java-np", true)
          .update(200L);
      Reporting.report()
          .event("reporting-maven-local-java-event", true, true)
          .add("evented");

      Reporting.startSession("reporting-maven-local-session");

      Distribution session = Reporting.session("reporting-maven-local-session")
          .distribution("reporting-maven-local-session-dist", numericAggs);
      session.record(2000L);
      session.record(8000L);

      Reporting.finishSession("reporting-maven-local-session");
    }
  }

  private void addCustomDataRecording(Context context, Intent intent) {
    int sizeBytes = intent.getIntExtra("size_bytes", 1024);
    String reason = intent.getStringExtra("reason");
    if (reason == null) {
      reason = "reporting-maven-local-java-cdr";
    }
    String finalReason = reason;

    byte[] content = new byte[sizeBytes];
    for (int i = 0; i < sizeBytes; i++) {
      content[i] = (byte) ('a' + i % 26);
    }
    File file = new File(context.getFilesDir(), reason + ".txt");
    try (FileOutputStream output = new FileOutputStream(file)) {
      output.write(content);
    } catch (IOException e) {
      Log.w(TAG, "Failed to write CDR", e);
      return;
    }

    PendingResult pendingResult = goAsync();
    Reporting.addCustomDataRecording(file, reason, singletonList("text/plain"))
        .whenComplete((result, error) -> {
          Log.i(TAG, "CDR result=" + (result != null ? result : error) + " reason=" + finalReason);
          file.delete();
          pendingResult.finish();
        });
  }
}
