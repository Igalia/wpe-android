package org.wpewebkit.wpeview;

import android.view.KeyEvent;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.rules.ActivityScenarioRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(AndroidJUnit4.class)
public class WebViewKeyEventTest {
    @Rule
    public ActivityScenarioRule<WebViewTestActivity> activityRule =
        new ActivityScenarioRule<>(WebViewTestActivity.class);

    /**
     * The volume keys, Back and the other keys that Android handles are not sent to the page, and the WebView does
     * not consume them, so the app and the system get them. Other keys go to the page.
     */
    @Test
    public void keysForAndroidAreNotSentToThePage() throws Throwable {
        ActivityScenario<WebViewTestActivity> scenario = activityRule.getScenario();
        WebViewActivityScenarioHelper.loadHtmlSync(
            scenario, new TestWebViewClient(),
            "<script>var keys = []; addEventListener('keydown', function(e) { keys.push(e.key); });</script>");

        int[] keysForAndroid = {KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
                                KeyEvent.KEYCODE_BACK,      KeyEvent.KEYCODE_FORWARD,     KeyEvent.KEYCODE_MENU,
                                KeyEvent.KEYCODE_SEARCH,    KeyEvent.KEYCODE_HEADSETHOOK};
        AtomicReference<String> consumed = new AtomicReference<>();
        AtomicBoolean pageKeyConsumed = new AtomicBoolean();
        scenario.onActivity(activity -> {
            WebView view = activity.getWebView();
            view.requestFocus();
            StringBuilder keys = new StringBuilder();
            for (int keyCode : keysForAndroid) {
                boolean down = view.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
                boolean up = view.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keyCode));
                if (down || up)
                    keys.append(KeyEvent.keyCodeToString(keyCode)).append(' ');
            }
            consumed.set(keys.toString().trim());
            pageKeyConsumed.set(view.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)));
            view.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A));
        });
        Assert.assertEquals("Keys consumed by the WebView", "", consumed.get());
        Assert.assertTrue("The A key was not consumed", pageKeyConsumed.get());

        // The page gets the keys in order, so once it has the A key, it would have any key sent before.
        Assert.assertEquals("\"a\"",
                            WebViewActivityScenarioHelper.waitForJavaScriptResult(scenario, "keys.join(' ')", "\"a\""));
    }

    /**
     * A letter pressed with Ctrl held reaches the page as that letter, as the shortcuts of pages and WebKit's own, such
     * as Ctrl+C for Copy, need. With Shift too, it is the capital letter. Neither Ctrl nor Meta types the letter in the
     * focused field.
     */
    @Test
    public void lettersWithCtrlReachThePageAsLetters() throws Throwable {
        ActivityScenario<WebViewTestActivity> scenario = activityRule.getScenario();
        WebViewActivityScenarioHelper.loadHtmlSync(
            scenario, new TestWebViewClient(),
            "<textarea id='field'></textarea><script>document.getElementById('field').focus(); var keys = [];"
                + " addEventListener('keydown', function(e) { if (e.ctrlKey) keys.push('Ctrl+' + e.key); });</script>");

        int ctrl = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
        int meta = KeyEvent.META_META_ON | KeyEvent.META_META_LEFT_ON;
        int shift = KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON;
        scenario.onActivity(activity -> {
            WebView view = activity.getWebView();
            view.requestFocus();
            int[][] keys = {{KeyEvent.KEYCODE_Z, ctrl},
                            {KeyEvent.KEYCODE_Z, ctrl | shift},
                            {KeyEvent.KEYCODE_V, meta},
                            {KeyEvent.KEYCODE_A, 0}};
            for (int[] key : keys) {
                view.dispatchKeyEvent(new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, key[0], 0, key[1]));
                view.dispatchKeyEvent(new KeyEvent(0, 0, KeyEvent.ACTION_UP, key[0], 0, key[1]));
            }
        });

        // The page gets the keys in order, so once the A key has typed its letter, the keys before it are done.
        String expected = "\"a Ctrl+z Ctrl+Z\"";
        Assert.assertEquals(expected,
                            WebViewActivityScenarioHelper.waitForJavaScriptResult(
                                scenario, "document.getElementById('field').value + ' ' + keys.join(' ')", expected));
    }
}
