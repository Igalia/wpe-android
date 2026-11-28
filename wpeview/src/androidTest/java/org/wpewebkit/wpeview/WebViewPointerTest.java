/**
 * Copyright (C) 2026 Igalia S.L.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA
 */

package org.wpewebkit.wpeview;

import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;

import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.rules.ActivityScenarioRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wpewebkit.wpe.WPERuntime;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeFalse;
import static org.junit.Assume.assumeTrue;

@RunWith(AndroidJUnit4.class)
public class WebViewPointerTest {
    private static final String PAGE = "<html><body></body></html>";

    // A target over the whole view. The page logs its pointer events as "type:pointerType", and its clicks. As in
    // WebViewTouchTest, the target listens to touchend without being passive, so that the click of a tap does not
    // reach the page before its touchend, and rendered tells when WebKit knows of that listener.
    private static final String TARGET_PAGE =
        "<!DOCTYPE html><html><head><meta name=viewport content='width=device-width'><style>"
        + "body { margin: 0 }"
        + "#target { position: fixed; top: 0; left: 0; width: 100vw; height: 100vh }"
        + "</style></head><body><div id=target></div><script>"
        + "var log = [];"
        + "target.addEventListener('touchend', () => {}, {passive: false});"
        + "for (const type of ['pointerover', 'pointerdown', 'pointerleave'])"
        + "  target.addEventListener(type, e => log.push(type + ':' + e.pointerType));"
        + "target.addEventListener('click', () => log.push('click'));"
        + "var rendered = false; requestAnimationFrame(() => requestAnimationFrame(() => { rendered = true; }));"
        + "</script></body></html>";

    // The device that the events of the ray come from, as the Quest numbers the ray of a controller. Android lists no
    // such device.
    private static final int RAY_DEVICE = 0x100001;

    // The values of the pointer and hover media features that match, as "pointer:coarse any-pointer:coarse|fine ...".
    private static final String POINTER =
        "[['pointer', 'none', 'coarse', 'fine'], ['any-pointer', 'none', 'coarse', 'fine'], ['hover', 'none', 'hover'],"
        + " ['any-hover', 'none', 'hover']].map(([feature, ...values]) => feature + ':' +"
        + " values.filter(value => matchMedia('(' + feature + ': ' + value + ')').matches).join('|')).join(' ')";
    private static final String TOUCH = "\"pointer:coarse any-pointer:coarse hover:none any-hover:none\"";
    private static final String TOUCH_AND_MOUSE =
        "\"pointer:fine any-pointer:coarse|fine hover:hover any-hover:hover\"";

    @Rule
    public ActivityScenarioRule<WebViewTestActivity> webViewActivityTestRule =
        new ActivityScenarioRule<>(WebViewTestActivity.class);

    private static boolean hasMouse() {
        for (int deviceId : InputDevice.getDeviceIds()) {
            InputDevice device = InputDevice.getDevice(deviceId);
            if (device != null && device.isEnabled() && device.supportsSource(InputDevice.SOURCE_MOUSE))
                return true;
        }
        return false;
    }

    // Whether WPEView takes the device for a headset whose rays emulate a touchscreen.
    private static boolean emulatesTouchscreen() {
        AtomicBoolean emulates = new AtomicBoolean();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(
            () -> emulates.set(WPERuntime.getInstance().getDisplay().emulatesTouchscreen()));
        return emulates.get();
    }

    private static boolean hasTouchscreen() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext().getPackageManager().hasSystemFeature(
            PackageManager.FEATURE_TOUCHSCREEN);
    }

    // Polls the pointer and hover features that the page matches until they are the expected ones, and returns the
    // last ones.
    private static String waitForPointer(ActivityScenario<WebViewTestActivity> scenario,
                                         TestWebViewClient webViewClient, String expected) throws Exception {
        String pointer = null;
        for (int i = 0; i < 50; i++) {
            pointer =
                WebViewActivityScenarioHelper.evaluateJavaScriptAndWaitForResult(scenario, webViewClient, POINTER);
            if (expected.equals(pointer))
                break;
            Thread.sleep(100);
        }
        return pointer;
    }

    // An event of the ray of a headset, at the middle of the view: its action, and the buttons held.
    private static final class RayEvent {
        final int action;
        final int buttons;

        RayEvent(int action, int buttons) {
            this.action = action;
            this.buttons = buttons;
        }
    }

    private static final RayEvent HOVER_ENTER = new RayEvent(MotionEvent.ACTION_HOVER_ENTER, 0);
    private static final RayEvent HOVER_MOVE = new RayEvent(MotionEvent.ACTION_HOVER_MOVE, 0);
    private static final RayEvent HOVER_EXIT = new RayEvent(MotionEvent.ACTION_HOVER_EXIT, 0);
    // The hover exit that comes before a press tells the button pressed.
    private static final RayEvent PRESS = new RayEvent(MotionEvent.ACTION_HOVER_EXIT, MotionEvent.BUTTON_PRIMARY);
    private static final RayEvent DOWN = new RayEvent(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY);
    private static final RayEvent UP = new RayEvent(MotionEvent.ACTION_UP, 0);

    /**
     * Sends the view the events of the ray of a headset, as the Quest sends them: hover events of a touchscreen while
     * the ray points, and touches while it presses. The events are 16 milliseconds apart.
     */
    private static void sendRay(ActivityScenario<WebViewTestActivity> scenario, RayEvent... events) {
        scenario.onActivity(activity -> {
            WebView view = activity.getWebView();
            long time = SystemClock.uptimeMillis();
            long downTime = time;
            for (RayEvent event : events) {
                time += 16;
                if (event.action == MotionEvent.ACTION_DOWN)
                    downTime = time;
                MotionEvent.PointerProperties[] properties = {new MotionEvent.PointerProperties()};
                properties[0].id = 0;
                properties[0].toolType = MotionEvent.TOOL_TYPE_FINGER;
                MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};
                coords[0].x = view.getWidth() / 2f;
                coords[0].y = view.getHeight() / 2f;
                MotionEvent motionEvent =
                    MotionEvent.obtain(downTime, time, event.action, 1, properties, coords, 0, event.buttons, 1, 1,
                                       RAY_DEVICE, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
                if (event.action == MotionEvent.ACTION_HOVER_ENTER || event.action == MotionEvent.ACTION_HOVER_MOVE ||
                    event.action == MotionEvent.ACTION_HOVER_EXIT)
                    view.dispatchGenericMotionEvent(motionEvent);
                else
                    view.dispatchTouchEvent(motionEvent);
                motionEvent.recycle();
            }
        });
    }

    private ActivityScenario<WebViewTestActivity> loadTargetPage(TestWebViewClient webViewClient) throws Throwable {
        ActivityScenario<WebViewTestActivity> scenario = webViewActivityTestRule.getScenario();
        scenario.moveToState(Lifecycle.State.RESUMED);
        WebViewActivityScenarioHelper.loadHtmlSync(scenario, webViewClient, TARGET_PAGE);
        assertEquals("The page was not rendered", "true",
                     WebViewActivityScenarioHelper.waitForJavaScriptResult(scenario, "rendered", "true"));
        return scenario;
    }

    /** On a touchscreen, the pointer is coarse and cannot hover, and pages get touch events. */
    @Test
    public void testTouchscreenIsACoarsePointer() throws Throwable {
        assumeTrue("The device has no touchscreen", hasTouchscreen());
        assumeFalse("The device has a mouse", hasMouse());
        ActivityScenario<WebViewTestActivity> scenario = webViewActivityTestRule.getScenario();
        scenario.moveToState(Lifecycle.State.RESUMED);
        TestWebViewClient webViewClient = new TestWebViewClient();
        WebViewActivityScenarioHelper.loadHtmlSync(scenario, webViewClient, PAGE);

        assertEquals(TOUCH, waitForPointer(scenario, webViewClient, TOUCH));
        assertEquals("true", WebViewActivityScenarioHelper.evaluateJavaScriptAndWaitForResult(
                                 scenario, webViewClient, "'ontouchstart' in window && 'TouchEvent' in window"));
    }

    /**
     * A mouse is a fine pointer that can hover, and the primary pointer while it is connected; the touchscreen stays
     * among the pointers.
     */
    @Test
    public void testMouseIsAFinePointerThatHovers() throws Throwable {
        assumeTrue("The device has no touchscreen", hasTouchscreen());
        assumeFalse("The device has a mouse", hasMouse());
        ActivityScenario<WebViewTestActivity> scenario = webViewActivityTestRule.getScenario();
        scenario.moveToState(Lifecycle.State.RESUMED);
        TestWebViewClient webViewClient = new TestWebViewClient();
        WebViewActivityScenarioHelper.loadHtmlSync(scenario, webViewClient, PAGE);
        assertEquals(TOUCH, waitForPointer(scenario, webViewClient, TOUCH));

        try (VirtualInputDevice mouse = VirtualInputDevice.mouse("WebViewPointerTest mouse")) {
            assertEquals("The page did not get the mouse", TOUCH_AND_MOUSE,
                         waitForPointer(scenario, webViewClient, TOUCH_AND_MOUSE));
        }
        assertEquals("The page did not lose the mouse", TOUCH, waitForPointer(scenario, webViewClient, TOUCH));
    }

    /**
     * A headset has no touchscreen, but the rays of its controllers and hands hover over the view and touch it: pages
     * get them as a mouse and a touchscreen, whatever input devices Android lists.
     */
    @Test
    public void testHeadsetRayIsAFinePointerThatHovers() throws Throwable {
        assumeTrue("The device does not emulate a touchscreen", emulatesTouchscreen());
        ActivityScenario<WebViewTestActivity> scenario = webViewActivityTestRule.getScenario();
        scenario.moveToState(Lifecycle.State.RESUMED);
        TestWebViewClient webViewClient = new TestWebViewClient();
        WebViewActivityScenarioHelper.loadHtmlSync(scenario, webViewClient, PAGE);

        assertEquals(TOUCH_AND_MOUSE, waitForPointer(scenario, webViewClient, TOUCH_AND_MOUSE));
        assertEquals("true", WebViewActivityScenarioHelper.evaluateJavaScriptAndWaitForResult(
                                 scenario, webViewClient, "'ontouchstart' in window && 'TouchEvent' in window"));
    }

    /**
     * The ray of a headset hovers over the page as a mouse, and presses as a finger. The pointer stays over the page
     * while the ray presses, and leaves it when the ray leaves the view.
     */
    @Test
    public void testHeadsetRayHoversAsAMouseAndPressesAsAFinger() throws Throwable {
        assumeTrue("The device does not emulate a touchscreen", emulatesTouchscreen());
        TestWebViewClient webViewClient = new TestWebViewClient();
        ActivityScenario<WebViewTestActivity> scenario = loadTargetPage(webViewClient);

        sendRay(scenario, HOVER_ENTER, HOVER_MOVE);
        assertEquals("The page did not get the hover", "true",
                     WebViewActivityScenarioHelper.waitForJavaScriptResult(
                         scenario, "target.matches(':hover') && log.join(' ') == 'pointerover:mouse'", "true"));

        // The press starts later than the pointer would leave after a hover exit that told no button.
        sendRay(scenario, PRESS);
        Thread.sleep(300);
        sendRay(scenario, DOWN, UP, HOVER_ENTER);
        String clicked =
            WebViewActivityScenarioHelper.waitForJavaScriptResult(scenario, "log.includes('click')", "true");
        String events =
            WebViewActivityScenarioHelper.evaluateJavaScriptAndWaitForResult(scenario, webViewClient, "log.join(' ')");
        assertEquals("The page did not get the click, with the events " + events, "true", clicked);
        assertEquals(
            "The page did not get the press as a touch, or lost the pointer, with the events " + events, "true",
            WebViewActivityScenarioHelper.evaluateJavaScriptAndWaitForResult(
                scenario, webViewClient, "log.includes('pointerdown:touch') && !log.includes('pointerleave:mouse')"));

        sendRay(scenario, HOVER_EXIT);
        assertEquals("The pointer did not leave the page", "true",
                     WebViewActivityScenarioHelper.waitForJavaScriptResult(
                         scenario, "log.includes('pointerleave:mouse')", "true"));
    }

    /**
     * A ray that lifts out of the view, as at the end of a drag, sends its next hover enter to another view: the
     * pointer leaves the page.
     */
    @Test
    public void testHeadsetRayThatLiftsOutOfTheViewLeavesThePage() throws Throwable {
        assumeTrue("The device does not emulate a touchscreen", emulatesTouchscreen());
        TestWebViewClient webViewClient = new TestWebViewClient();
        ActivityScenario<WebViewTestActivity> scenario = loadTargetPage(webViewClient);

        sendRay(scenario, HOVER_ENTER, HOVER_MOVE);
        assertEquals("The page did not get the hover", "true",
                     WebViewActivityScenarioHelper.waitForJavaScriptResult(
                         scenario, "target.matches(':hover') && log.join(' ') == 'pointerover:mouse'", "true"));

        sendRay(scenario, PRESS, DOWN, UP);
        assertEquals("The pointer did not leave the page", "true",
                     WebViewActivityScenarioHelper.waitForJavaScriptResult(
                         scenario, "log.includes('pointerleave:mouse') && !target.matches(':hover')", "true"));
    }
}
