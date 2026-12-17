package com.termux.baselineprofile;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.KeyEvent;

import androidx.benchmark.macro.MacrobenchmarkScope;
import androidx.benchmark.macro.junit4.BaselineProfileRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.LargeTest;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.BySelector;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;

import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.List;

import kotlin.Unit;

/**
 * Generates a startup + non-startup Baseline Profile for the target app.
 *
 * Run with `./gradlew :app:generateBaselineProfile` and commit the generated
 * files in `app/src/main/generated/baselineProfiles/` (`baseline-prof.txt`
 * and `startup-prof.txt`).
 *
 * The startup journey is collected into both profiles. All other journeys use
 * `includeInStartupProfile = false` so they only contribute to `baseline-prof.txt`.
 */
@RunWith(AndroidJUnit4.class)
@LargeTest
public class BaselineProfileGenerator {

    @Rule
    public final BaselineProfileRule rule = new BaselineProfileRule();

    @Test
    public void startup() {
        String packageName = targetPackageName();

        rule.collect(
            packageName,
            15,
            3,
            null,
            true,
            scope -> {
                // Startup journey.
                scope.pressHome();
                scope.startActivityAndWait();
                return Unit.INSTANCE;
            }
        );
    }

    @Test
    public void terminalInteraction() {
        String packageName = targetPackageName();
        UiDevice device = currentDevice();

        rule.collect(
            packageName,
            15,
            3,
            null,
            false,
            scope -> {
                launchTermux(scope, device, packageName);

                // Keyboard input: type and erase harmless characters in the terminal.
                UiObject2 terminal = waitForVisible(
                    device, By.res(packageName, "terminal_view"), 10_000);
                terminal.click();
                device.waitForIdle(500);
                for (int i = 0; i < 4; i++) {
                    device.pressKeyCode(KeyEvent.KEYCODE_A);
                }
                for (int i = 0; i < 4; i++) {
                    device.pressKeyCode(KeyEvent.KEYCODE_DEL);
                }
                device.waitForIdle(500);

                // Toolbar text input: send a benign command through the second pager page.
                UiObject2 textInput = swipeToolbarToTextInput(device, packageName);
                textInput.click();
                device.waitForIdle(400);
                textInput = waitForVisible(
                    device, By.res(packageName, "terminal_toolbar_text_input"), 3_000);
                textInput.setText("seq 1 120");
                device.waitForIdle(600);
                device.pressKeyCode(KeyEvent.KEYCODE_ENTER);
                waitForEmptyText(
                    device, By.res(packageName, "terminal_toolbar_text_input"), 5_000);
                SystemClock.sleep(1_200);

                // Scroll the generated transcript both ways to exercise terminal scrolling/rendering.
                UiObject2 terminalAfterOutput = waitForVisible(
                    device, By.res(packageName, "terminal_view"), 5_000);
                Rect terminalBounds = terminalAfterOutput.getVisibleBounds();
                int x = terminalBounds.centerX();
                int top = terminalBounds.top + terminalBounds.height() / 4;
                int bottom = terminalBounds.top + terminalBounds.height() * 3 / 4;
                device.swipe(x, top, x, bottom, 25);
                device.waitForIdle(300);
                device.swipe(x, bottom, x, top, 25);
                device.waitForIdle(500);

                return Unit.INSTANCE;
            }
        );
    }

    @Test
    public void drawersAndSessions() {
        String packageName = targetPackageName();
        UiDevice device = currentDevice();

        rule.collect(
            packageName,
            15,
            3,
            null,
            false,
            scope -> {
                launchTermux(scope, device, packageName);

                // Open the left drawer and create a second session.
                openLeftDrawer(device, packageName);
                waitForVisible(device, By.res(packageName, "new_session_button"), 5_000).click();
                device.waitForIdle(700);
                SystemClock.sleep(500);

                // Reopen the drawer, wait for both session rows, then switch to the first session.
                openLeftDrawer(device, packageName);
                waitForObjectCount(device, By.res(packageName, "session_title"), 2, 5_000);
                List<UiObject2> sessions = device.findObjects(By.res(packageName, "session_title"));
                sessions.get(0).click();
                device.waitForIdle(700);
                SystemClock.sleep(500);

                // Reopen the drawer, long-press the current session row, and cancel its menu.
                openLeftDrawer(device, packageName);
                waitForObjectCount(device, By.res(packageName, "session_title"), 2, 5_000);
                List<UiObject2> currentSessions = device.findObjects(By.res(packageName, "session_title"));
                currentSessions.get(0).longClick();
                BySelector cancel = By.res("android", "button2");
                waitForVisible(device, cancel, 5_000).click();
                waitUntilGone(device, cancel, 5_000);

                return Unit.INSTANCE;
            }
        );
    }

    @Test
    public void quickTools() {
        String packageName = targetPackageName();
        UiDevice device = currentDevice();

        rule.collect(
            packageName,
            15,
            3,
            null,
            false,
            scope -> {
                launchTermux(scope, device, packageName);

                // Open the right quick-tools drawer (lazily initialized on first slide).
                openRightDrawer(device, packageName);
                waitForVisible(device, By.res(packageName, "tool_name"), 5_000);

                // Enter manage mode, then tap the first tool to open its edit dialog.
                waitForVisible(device, By.res(packageName, "tools_reorder_button"), 5_000).click();
                waitForVisible(device, By.res(packageName, "add_tool_button"), 3_000);
                waitForVisible(device, By.res(packageName, "tool_name"), 3_000).click();

                // Cancel the edit dialog without changing ZDY.json.
                BySelector cancel = By.res("android", "button2");
                waitForVisible(device, cancel, 5_000).click();
                waitUntilGone(device, cancel, 5_000);

                return Unit.INSTANCE;
            }
        );
    }

    @Test
    public void settingsNavigation() {
        String packageName = targetPackageName();
        UiDevice device = currentDevice();

        rule.collect(
            packageName,
            15,
            3,
            null,
            false,
            scope -> {
                launchTermux(scope, device, packageName);

                // Open settings from the left drawer.
                openLeftDrawer(device, packageName);
                waitForVisible(device, By.res(packageName, "settings_button"), 5_000).click();
                waitForVisible(device, By.text("Termux"), 5_000).click();

                // Navigate each settings sub-screen without toggling any preference.
                waitForVisible(device, By.text("Debugging"), 5_000).click();
                waitForVisible(device, By.text("Log Level"), 5_000);
                device.pressBack();
                waitForVisible(device, By.text("Terminal I/O"), 5_000).click();
                waitForVisible(device, By.text("Soft Keyboard Enabled"), 5_000);
                device.pressBack();
                waitForVisible(device, By.text("Terminal View"), 5_000).click();
                waitForVisible(device, By.text("Terminal Margin Adjustment"), 5_000);
                device.pressBack();
                waitForVisible(device, By.text("Debugging"), 5_000);

                // Return to the settings root, then back to the terminal activity.
                device.pressBack();
                waitForVisible(device, By.text("About"), 5_000);
                device.pressBack();
                waitForVisible(device, By.res(packageName, "terminal_view"), 5_000);

                return Unit.INSTANCE;
            }
        );
    }

    private static String targetPackageName() {
        return InstrumentationRegistry.getArguments().getString("targetAppId", "com.termux");
    }

    private static UiDevice currentDevice() {
        return UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
    }

    private static void launchTermux(MacrobenchmarkScope scope, UiDevice device, String packageName) {
        scope.pressHome();
        scope.startActivityAndWait();

        // On a fresh install the bootstrap progress dialog is shown before the session starts.
        // Give it a moment to appear, then wait for extraction/install to finish.
        SystemClock.sleep(400);
        if (!Boolean.TRUE.equals(device.wait(
            Until.gone(By.textContains("Installing bootstrap packages")), 180_000))) {
            throw new AssertionError("Bootstrap installation dialog did not close");
        }
        waitForVisible(device, By.res(packageName, "terminal_view"), 30_000);
        // Allow the first TerminalSession and shell prompt to come up after the dialog closes.
        SystemClock.sleep(600);
    }

    private static void openLeftDrawer(UiDevice device, String packageName) {
        BySelector target = By.res(packageName, "new_session_button");
        for (int attempt = 0; attempt < 2; attempt++) {
            int width = device.getDisplayWidth();
            int height = device.getDisplayHeight();
            device.swipe(
                width * 8 / 100,
                height * 35 / 100,
                width * 65 / 100,
                height * 35 / 100,
                25);
            if (findVisible(device, target, 2_500) != null) {
                SystemClock.sleep(350);
                return;
            }
        }
        throw new AssertionError("Left drawer did not open");
    }

    private static void openRightDrawer(UiDevice device, String packageName) {
        BySelector target = By.res(packageName, "tools_reorder_button");
        for (int attempt = 0; attempt < 2; attempt++) {
            int width = device.getDisplayWidth();
            int height = device.getDisplayHeight();
            device.swipe(
                width * 92 / 100,
                height * 35 / 100,
                width * 35 / 100,
                height * 35 / 100,
                25);
            if (findVisible(device, target, 2_500) != null) {
                SystemClock.sleep(350);
                return;
            }
        }
        throw new AssertionError("Right drawer did not open");
    }

    private static UiObject2 swipeToolbarToTextInput(UiDevice device, String packageName) {
        BySelector textInput = By.res(packageName, "terminal_toolbar_text_input");
        for (int attempt = 0; attempt < 2; attempt++) {
            UiObject2 pager = waitForVisible(
                device, By.res(packageName, "terminal_toolbar_view_pager"), 5_000);
            Rect bounds = pager.getVisibleBounds();
            int y = bounds.centerY();
            device.swipe(
                bounds.right - bounds.width() / 8,
                y,
                bounds.left + bounds.width() / 8,
                y,
                20);
            UiObject2 input = findVisible(device, textInput, 2_500);
            if (input != null) {
                return input;
            }
        }
        throw new AssertionError("Toolbar text input page did not become visible");
    }

    private static void waitForEmptyText(UiDevice device, BySelector selector, long timeoutMs) {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < deadline) {
            UiObject2 object = device.findObject(selector);
            if (object != null) {
                String text = object.getText();
                if (text == null || text.isEmpty()) {
                    return;
                }
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Timed out waiting for empty text: " + selector);
    }

    private static void waitForObjectCount(
        UiDevice device, BySelector selector, int minCount, long timeoutMs) {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < deadline) {
            List<UiObject2> objects = device.findObjects(selector);
            if (objects.size() >= minCount) {
                return;
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError("Timed out waiting for " + minCount + " objects: " + selector);
    }

    private static void waitUntilGone(UiDevice device, BySelector selector, long timeoutMs) {
        if (!Boolean.TRUE.equals(device.wait(Until.gone(selector), timeoutMs))) {
            throw new AssertionError("Timed out waiting for selector to disappear: " + selector);
        }
    }

    private static UiObject2 waitForVisible(UiDevice device, BySelector selector, long timeoutMs) {
        UiObject2 object = findVisible(device, selector, timeoutMs);
        if (object == null) {
            throw new AssertionError("Timed out waiting for visible object: " + selector);
        }
        return object;
    }

    private static UiObject2 findVisible(UiDevice device, BySelector selector, long timeoutMs) {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        while (SystemClock.uptimeMillis() < deadline) {
            UiObject2 object = findVisibleNow(device, selector);
            if (object != null) {
                return object;
            }
            SystemClock.sleep(100);
        }
        return null;
    }

    private static UiObject2 findVisibleNow(UiDevice device, BySelector selector) {
        int width = device.getDisplayWidth();
        int height = device.getDisplayHeight();
        List<UiObject2> objects = device.findObjects(selector);
        for (UiObject2 object : objects) {
            Rect bounds = object.getVisibleBounds();
            if (bounds.width() > 0 && bounds.height() > 0
                && bounds.right > 0 && bounds.bottom > 0
                && bounds.left < width && bounds.top < height) {
                return object;
            }
        }
        return null;
    }
}
