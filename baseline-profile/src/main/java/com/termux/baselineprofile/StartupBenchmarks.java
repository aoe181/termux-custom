package com.termux.baselineprofile;

import androidx.benchmark.macro.BaselineProfileMode;
import androidx.benchmark.macro.CompilationMode;
import androidx.benchmark.macro.StartupMode;
import androidx.benchmark.macro.StartupTimingMetric;
import androidx.benchmark.macro.junit4.MacrobenchmarkRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.LargeTest;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Collections;

import kotlin.Unit;

/**
 * Measures cold startup with and without Baseline Profiles installed.
 *
 * Run on a physical device with
 * `./gradlew :baseline-profile:connectedBenchmarkReleaseAndroidTest`.
 */
@RunWith(AndroidJUnit4.class)
@LargeTest
public class StartupBenchmarks {

    @Rule
    public final MacrobenchmarkRule rule = new MacrobenchmarkRule();

    @Test
    public void startupCompilationNone() {
        benchmark(new CompilationMode.None());
    }

    @Test
    public void startupCompilationBaselineProfiles() {
        benchmark(new CompilationMode.Partial(BaselineProfileMode.Require));
    }

    private void benchmark(CompilationMode compilationMode) {
        String packageName =
            InstrumentationRegistry.getArguments().getString("targetAppId", "com.termux");

        rule.measureRepeated(
            packageName,
            Collections.singletonList(new StartupTimingMetric()),
            compilationMode,
            StartupMode.COLD,
            10,
            scope -> {
                scope.pressHome();
                return Unit.INSTANCE;
            },
            scope -> {
                scope.startActivityAndWait();
                return Unit.INSTANCE;
            }
        );
    }
}
