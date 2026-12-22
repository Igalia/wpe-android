package org.wpewebkit.wpeview;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.os.SystemClock;
import android.view.MotionEvent;

import androidx.annotation.NonNull;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.rules.ActivityScenarioRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wpewebkit.wpeview.WebPageChromeClient.DateTimeChooserCallback;
import org.wpewebkit.wpeview.WebPageChromeClient.DateTimeChooserParams;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A date or time field asks the chrome client for a value when the user taps it, and the page gets the chosen one with
 * an input and a change event. A cancelled request leaves the field as it was, and a field that goes away ends the
 * request.
 */
@RunWith(AndroidJUnit4.class)
public class WebViewDateTimeChooserTest {
    @Rule
    public ActivityScenarioRule<WebViewTestActivity> webViewActivityTestRule =
        new ActivityScenarioRule<>(WebViewTestActivity.class);

    private final TestWebViewClient webViewClient = new TestWebViewClient();

    private static class DateTimeChooserClient extends WebChromeClient {
        final AtomicInteger requests = new AtomicInteger();
        final AtomicInteger hidden = new AtomicInteger();
        final AtomicReference<DateTimeChooserCallback> callback = new AtomicReference<>();
        final AtomicReference<DateTimeChooserParams> params = new AtomicReference<>();

        @Override
        public boolean onShowDateTimeChooser(@NonNull WebView view, @NonNull DateTimeChooserParams dateTimeParams,
                                             @NonNull DateTimeChooserCallback dateTimeCallback) {
            callback.set(dateTimeCallback);
            params.set(dateTimeParams);
            requests.incrementAndGet();
            return true;
        }

        @Override
        public void onHideDateTimeChooser(@NonNull WebView view) {
            hidden.incrementAndGet();
        }
    }

    // Loads a page that a field with the attributes fills, so that a tap in the middle of the view is on it.
    private ActivityScenario<WebViewTestActivity> loadField(WebChromeClient client, String attributes) {
        ActivityScenario<WebViewTestActivity> scenario = webViewActivityTestRule.getScenario();
        scenario.onActivity(activity -> activity.getWebView().setWebChromeClient(client))
            .moveToState(Lifecycle.State.RESUMED);
        WebViewActivityScenarioHelper.loadHtmlSync(
            scenario, webViewClient,
            "<!doctype html><title>Date and time chooser</title><body style='margin:0'>"
                + "<input id=field " + attributes + " style='width:100vw;height:100vh;font-size:40px'>"
                + "<script>const field = document.getElementById('field'); let events = [];"
                + "field.oninput = () => events.push('input ' + field.value);"
                + "field.onchange = () => events.push('change ' + field.value);"
                + "let rendered = false;"
                + "requestAnimationFrame(() => requestAnimationFrame(() => rendered = true));</script>");
        return scenario;
    }

    private String run(ActivityScenario<WebViewTestActivity> scenario, String script) throws Throwable {
        return WebViewActivityScenarioHelper.evaluateJavaScriptAndWaitForResult(scenario, webViewClient, script);
    }

    private String waitForResult(ActivityScenario<WebViewTestActivity> scenario, String script, String expected)
        throws Throwable {
        return WebViewActivityScenarioHelper.waitForJavaScriptResult(scenario, script, expected);
    }

    // The user taps the field. A script would not move the focus into the field as a tap does.
    private void tap(ActivityScenario<WebViewTestActivity> scenario) throws Throwable {
        Assert.assertEquals("true", waitForResult(scenario, "rendered", "true"));
        float[] middle = new float[2];
        scenario.onActivity(activity -> {
            int[] corner = new int[2];
            activity.getWebView().getLocationOnScreen(corner);
            middle[0] = corner[0] + activity.getWebView().getWidth() / 2f;
            middle[1] = corner[1] + activity.getWebView().getHeight() / 2f;
        });
        long downTime = SystemClock.uptimeMillis();
        for (int action : new int[] {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event =
                MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, middle[0], middle[1], 0);
            InstrumentationRegistry.getInstrumentation().sendPointerSync(event);
            event.recycle();
        }
    }

    private static void waitFor(AtomicInteger counter, int value, String what) throws InterruptedException {
        for (int i = 0; i < 100 && counter.get() < value; i++)
            Thread.sleep(100);
        Assert.assertEquals(what, value, counter.get());
    }

    private DateTimeChooserParams paramsOf(String attributes) throws Throwable {
        DateTimeChooserClient client = new DateTimeChooserClient();
        ActivityScenario<WebViewTestActivity> scenario = loadField(client, attributes);
        tap(scenario);
        waitFor(client.requests, 1, "The field did not ask for a value");
        scenario.onActivity(activity -> client.callback.get().cancel());
        return client.params.get();
    }

    @Test
    public void testFieldAsksWithItsLimits() throws Throwable {
        DateTimeChooserParams date =
            paramsOf("type=date value=2026-12-22 min=2026-12-08 max=2027-01-05 step=7 required");
        Assert.assertEquals(DateTimeChooserParams.TYPE_DATE, date.getType());
        Assert.assertEquals("2026-12-22", date.getValue());
        Assert.assertEquals("2026-12-08", date.getMinimum());
        Assert.assertEquals("2027-01-05", date.getMaximum());
        Assert.assertEquals(7, date.getStep(), 0);
        Assert.assertEquals("2026-12-08", date.getStepBase());
        Assert.assertEquals(DateTimeChooserParams.PRECISION_MINUTE, date.getPrecision());
        Assert.assertTrue(date.isRequired());
    }

    @Test
    public void testFieldWithoutLimits() throws Throwable {
        DateTimeChooserParams time = paramsOf("type=time step=1");
        Assert.assertEquals(DateTimeChooserParams.TYPE_TIME, time.getType());
        Assert.assertEquals("", time.getValue());
        Assert.assertNull(time.getMinimum());
        Assert.assertNull(time.getMaximum());
        Assert.assertEquals(1, time.getStep(), 0);
        Assert.assertEquals(DateTimeChooserParams.PRECISION_SECOND, time.getPrecision());
        Assert.assertFalse(time.isRequired());
    }

    /** The request stays open after the tap: moving the focus into a part of the field does not end it. */
    @Test
    public void testConfirmReachesThePage() throws Throwable {
        DateTimeChooserClient client = new DateTimeChooserClient();
        ActivityScenario<WebViewTestActivity> scenario = loadField(client, "type=date");
        tap(scenario);
        waitFor(client.requests, 1, "The field did not ask for a value");
        Thread.sleep(1000);
        Assert.assertEquals("The request ended by itself", 0, client.hidden.get());
        scenario.onActivity(activity -> client.callback.get().confirm("2026-12-24"));
        String expected = "\"input 2026-12-24,change 2026-12-24\"";
        Assert.assertEquals(expected, waitForResult(scenario, "events.join(',')", expected));
        // An answer after the end does nothing.
        scenario.onActivity(activity -> client.callback.get().confirm("2026-12-25"));
        Thread.sleep(500);
        Assert.assertEquals("\"2026-12-24\"", run(scenario, "field.value"));
        Assert.assertEquals(0, client.hidden.get());
        Assert.assertEquals("The answer made the field ask again", 1, client.requests.get());
    }

    /**
     * The dialog of the app takes the focus of the window from the page, and the page may scroll under it, as when the
     * keyboard hides. Neither ends the request.
     */
    @Test
    public void testDialogOfTheAppKeepsTheRequest() throws Throwable {
        AtomicReference<Activity> owner = new AtomicReference<>();
        AtomicReference<Dialog> dialog = new AtomicReference<>();
        DateTimeChooserClient client = new DateTimeChooserClient() {
            @Override
            public boolean onShowDateTimeChooser(@NonNull WebView view, @NonNull DateTimeChooserParams dateTimeParams,
                                                 @NonNull DateTimeChooserCallback dateTimeCallback) {
                dialog.set(new AlertDialog.Builder(owner.get()).setTitle("Date").show());
                return super.onShowDateTimeChooser(view, dateTimeParams, dateTimeCallback);
            }
        };
        ActivityScenario<WebViewTestActivity> scenario = loadField(client, "type=date");
        scenario.onActivity(owner::set);
        tap(scenario);
        waitFor(client.requests, 1, "The field did not ask for a value");
        Assert.assertEquals("false", waitForResult(scenario, "document.hasFocus()", "false"));
        run(scenario, "document.body.style.height = '300vh'; scrollTo(0, 100)");
        Assert.assertEquals("true", waitForResult(scenario, "scrollY > 0", "true"));
        Thread.sleep(500);
        Assert.assertEquals("The request ended by itself", 0, client.hidden.get());
        scenario.onActivity(activity -> {
            dialog.get().dismiss();
            client.callback.get().confirm("2026-12-24");
        });
        Assert.assertEquals("\"2026-12-24\"", waitForResult(scenario, "field.value", "\"2026-12-24\""));
    }

    @Test
    public void testEmptyValueClearsTheField() throws Throwable {
        DateTimeChooserClient client = new DateTimeChooserClient();
        ActivityScenario<WebViewTestActivity> scenario = loadField(client, "type=month value=2026-12");
        tap(scenario);
        waitFor(client.requests, 1, "The field did not ask for a value");
        Thread thread = new Thread(() -> client.callback.get().confirm(""));
        thread.start();
        thread.join();
        Assert.assertEquals("\"input ,change \"", waitForResult(scenario, "events.join(',')", "\"input ,change \""));
        Assert.assertEquals("\"\"", run(scenario, "field.value"));
    }

    /** A value in another format ends the request too, so that the field can ask again. */
    @Test
    public void testCancelAndWrongValueLeaveTheField() throws Throwable {
        DateTimeChooserClient client = new DateTimeChooserClient();
        ActivityScenario<WebViewTestActivity> scenario =
            loadField(client, "type=datetime-local value=2026-12-22T14:30");
        tap(scenario);
        waitFor(client.requests, 1, "The field did not ask for a value");
        scenario.onActivity(activity -> client.callback.get().cancel());
        tap(scenario);
        waitFor(client.requests, 2, "The field did not ask again after a cancelled request");
        scenario.onActivity(activity -> client.callback.get().confirm("24/12/2026"));
        tap(scenario);
        waitFor(client.requests, 3, "The field did not ask again after a wrong value");
        Assert.assertEquals("\"2026-12-22T14:30\"", run(scenario, "field.value"));
        Assert.assertEquals("\"\"", run(scenario, "events.join(',')"));
    }

    @Test
    public void testPageEndsTheRequestWhenTheFieldGoesAway() throws Throwable {
        DateTimeChooserClient client = new DateTimeChooserClient();
        ActivityScenario<WebViewTestActivity> scenario = loadField(client, "type=date");
        tap(scenario);
        waitFor(client.requests, 1, "The field did not ask for a value");
        run(scenario, "field.remove()");
        waitFor(client.hidden, 1, "The client was not told that the page ended the request");
        // The callback of an ended request does nothing.
        scenario.onActivity(activity -> client.callback.get().confirm("2026-12-24"));
        Thread.sleep(500);
        Assert.assertEquals("\"\"", run(scenario, "events.join(',')"));
    }

    @Test
    public void testAnswerAfterDestroyIsDropped() throws Throwable {
        DateTimeChooserClient client = new DateTimeChooserClient();
        ActivityScenario<WebViewTestActivity> scenario = loadField(client, "type=date");
        tap(scenario);
        waitFor(client.requests, 1, "The field did not ask for a value");
        scenario.onActivity(activity -> {
            activity.getWebView().destroy();
            client.callback.get().confirm("2026-12-24");
            client.callback.get().cancel();
        });
        Assert.assertEquals(0, client.hidden.get());
    }

    @Test
    public void testFieldWithoutClientKeepsItsValue() throws Throwable {
        ActivityScenario<WebViewTestActivity> scenario = loadField(new WebChromeClient(), "type=date value=2026-12-22");
        tap(scenario);
        Assert.assertEquals("true", waitForResult(scenario, "document.activeElement == field", "true"));
        DateTimeChooserClient client = new DateTimeChooserClient();
        scenario.onActivity(activity -> activity.getWebView().setWebChromeClient(client));
        tap(scenario);
        waitFor(client.requests, 1, "The field did not ask again");
        Assert.assertEquals("\"2026-12-22\"", run(scenario, "field.value"));
        Assert.assertEquals("\"\"", run(scenario, "events.join(',')"));
    }
}
