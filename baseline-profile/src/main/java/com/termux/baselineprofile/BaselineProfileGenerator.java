package com.termux.baselineprofile;

import androidx.benchmark.macro.junit4.BaselineProfileRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.LargeTest;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import kotlin.Unit;

/**
 * Generates a basic startup Baseline Profile for the target app.
 *
 * Run with `./gradlew :app:generateBaselineProfile` and commit the generated
 * files in `app/src/main/generated/baselineProfiles/` (`baseline-prof.txt`
 * and `startup-prof.txt`).
 */
@RunWith(AndroidJUnit4.class)
@LargeTest
public class BaselineProfileGenerator {

    @Rule
    public final BaselineProfileRule rule = new BaselineProfileRule();

    @Test
    public void startup() {
        String packageName =
            InstrumentationRegistry.getArguments().getString("targetAppId", "com.termux");

        rule.collect(
            packageName,
            15,
            3,
            null,
            true,
            scope -> {
                // Startup journey; more terminal interactions can be added later.
                scope.pressHome();
                scope.startActivityAndWait();
                return Unit.INSTANCE;
            }
        );
    }
}
