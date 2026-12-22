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

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.rules.ActivityScenarioRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wpewebkit.wpe.httpserver.HttpResponse;
import org.wpewebkit.wpe.httpserver.HttpServer;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Copy and paste between pages and Android's clipboard. A clip that the test sets is one of another app for WPEView,
 * which tells its own clips apart by a mark in their description. The pages come from a local server, since
 * navigator.clipboard needs a secure context. The activity keeps Android's input method away, so that the keyboard
 * keys of the test reach the page alone.
 */
@RunWith(AndroidJUnit4.class)
public class WebViewClipboardTest {
    private static final long TIMEOUT_MILLIS = 10000;

    // A button over the whole page, which a tap in the middle of the view presses.
    private static final String BUTTON_STYLE = "<style>button { position: fixed; inset: 0; }</style>";

    @Rule
    public ActivityScenarioRule<WebViewTestActivity> scenarioRule = new ActivityScenarioRule<>(
        WebViewTestActivity.withoutInputMethod(InstrumentationRegistry.getInstrumentation().getTargetContext()));

    private HttpServer httpServer;
    private ClipboardManager clipboard;
    private ContentResolver resolver;
    // The WebView that the helpers use: the activity's, or one that a test puts in its place.
    private Function<WebViewTestActivity, WebView> view = WebViewTestActivity::getWebView;

    @Before
    public void setUp() throws Exception {
        httpServer = HttpServer.start();
        clipboard =
            InstrumentationRegistry.getInstrumentation().getTargetContext().getSystemService(ClipboardManager.class);
        resolver = InstrumentationRegistry.getInstrumentation().getTargetContext().getContentResolver();
        clipboard.clearPrimaryClip();
    }

    @After
    public void tearDown() {
        scenarioRule.getScenario().onActivity(activity -> {
            WebView webView = view.apply(activity);
            if (webView.getInternalWebKitWebView() != null)
                webView.destroy();
        });
        if (httpServer != null)
            httpServer.shutdown();
        clipboard.clearPrimaryClip();
    }

    private ActivityScenario<WebViewTestActivity> scenario() { return scenarioRule.getScenario(); }

    // Loads the page and waits until it can use the clipboard, which Android gives only to the window with the focus.
    private void loadPage(@NonNull String body) throws InterruptedException {
        HttpResponse response = new HttpResponse();
        response.setStatusCode(200);
        response.setStatusMessage("OK");
        response.addHeader("Content-Type", "text/html; charset=utf-8");
        response.setBody("<!DOCTYPE html><meta name='viewport' content='width=device-width'>" + body);
        String url = httpServer.setResponse("/clipboard.html", response);
        TestWebViewClient client = new TestWebViewClient();
        scenario().onActivity(activity -> {
            WebView webView = view.apply(activity);
            webView.setWebViewClient(client);
            webView.loadUrl(url);
        });
        client.getOnPageFinishedHelper().waitForCallback(30, TimeUnit.SECONDS);
        scenario().onActivity(activity -> view.apply(activity).requestFocus());
        waitForWindowFocus(true);
    }

    private String run(@NonNull String script) throws Exception {
        TestWebViewClient.OnEvaluateJavaScriptResultHelper result =
            new TestWebViewClient.OnEvaluateJavaScriptResultHelper();
        scenario().onActivity(activity -> result.evaluateJavascript(view.apply(activity), script));
        assertTrue("No result from " + script, result.waitUntilHasValue(30, TimeUnit.SECONDS));
        return result.getResultAndClear();
    }

    private @NonNull String waitForScriptResult(@NonNull String script, @NonNull String expected) throws Exception {
        return WebViewActivityScenarioHelper.waitForJavaScriptResult(scenario(), view, script, expected);
    }

    private void assertScriptResult(@NonNull String script, @NonNull String expected) throws Exception {
        assertEquals(script, expected, waitForScriptResult(script, expected));
    }

    // Presses a key with Ctrl held, as a hardware keyboard sends it.
    private void pressWithCtrl(int keyCode) {
        scenario().onActivity(activity -> pressWithCtrl(view.apply(activity), keyCode));
    }

    private static void pressWithCtrl(@NonNull WebView webView, int keyCode) {
        int meta = KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON;
        long now = SystemClock.uptimeMillis();
        webView.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, meta));
        webView.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, meta));
    }

    // Selects the content of the element and copies it with Ctrl+C.
    private void copyElement(@NonNull String id) throws Exception {
        run("getSelection().selectAllChildren(document.getElementById('" + id + "'))");
        pressWithCtrl(KeyEvent.KEYCODE_C);
    }

    // A tap in the middle of the view, which gives the page the user activation that the clipboard API needs.
    private void tap() {
        int[] location = new int[2];
        int[] size = new int[2];
        scenario().onActivity(activity -> {
            WebView webView = view.apply(activity);
            webView.getLocationOnScreen(location);
            size[0] = webView.getWidth();
            size[1] = webView.getHeight();
        });
        float x = location[0] + size[0] / 2f;
        float y = location[1] + size[1] / 2f;
        long downTime = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0);
        MotionEvent up = MotionEvent.obtain(downTime, downTime + 50, MotionEvent.ACTION_UP, x, y, 0);
        InstrumentationRegistry.getInstrumentation().sendPointerSync(down);
        InstrumentationRegistry.getInstrumentation().sendPointerSync(up);
        down.recycle();
        up.recycle();
    }

    private void setClip(@NonNull ClipData clip) { scenario().onActivity(activity -> clipboard.setPrimaryClip(clip)); }

    private @Nullable ClipData getClip() {
        AtomicReference<ClipData> clip = new AtomicReference<>();
        scenario().onActivity(activity -> clip.set(clipboard.getPrimaryClip()));
        return clip.get();
    }

    private static @Nullable String textOf(@Nullable ClipData clip) {
        if (clip == null || clip.getItemCount() == 0 || clip.getItemAt(0).getText() == null)
            return null;
        return clip.getItemAt(0).getText().toString();
    }

    // Waits until Android's clip has the text, and returns the clip.
    private @NonNull ClipData waitForClip(@NonNull String text) throws InterruptedException {
        long end = SystemClock.uptimeMillis() + TIMEOUT_MILLIS;
        ClipData clip = getClip();
        while (!text.equals(textOf(clip)) && SystemClock.uptimeMillis() < end) {
            Thread.sleep(100);
            clip = getClip();
        }
        assertEquals("The text of Android's clip", text, textOf(clip));
        assertNotNull(clip);
        return clip;
    }

    // Whether the clip asks Android and other apps not to show or keep it.
    private static boolean isSensitive(@NonNull ClipData clip) {
        PersistableBundle extras = clip.getDescription().getExtras();
        return extras != null && extras.getBoolean("android.content.extra.IS_SENSITIVE");
    }

    private static @NonNull WebContext newContext(boolean ephemeral) {
        return WebPageTestHelper.onMainGet(
            () -> new WebContext(InstrumentationRegistry.getInstrumentation().getTargetContext(), false, ephemeral));
    }

    private interface Paste {
        void run() throws Exception;
    }

    // Focuses the element, selects its content and pastes until the script gives the expected result. WPEView hears of
    // a clip that another app sets a moment later, so the first paste may still find the clip before it.
    private void pasteUntil(@NonNull String id, @NonNull Paste paste, @NonNull String script, @NonNull String expected)
        throws Exception {
        String result = null;
        for (int i = 0; i < 20 && !expected.equals(result); i++) {
            run("document.getElementById('" + id + "').focus(); document.execCommand('selectAll')");
            paste.run();
            result = waitForScriptResult(script, expected);
        }
        assertEquals(script, expected, result);
    }

    private void pasteWithCtrlVUntil(@NonNull String id, @NonNull String script, @NonNull String expected)
        throws Exception {
        pasteUntil(id, () -> pressWithCtrl(KeyEvent.KEYCODE_V), script, expected);
    }

    // Waits until the WebView's window has the focus or has lost it.
    private void waitForWindowFocus(boolean focused) throws InterruptedException {
        AtomicBoolean hasFocus = new AtomicBoolean(!focused);
        long end = SystemClock.uptimeMillis() + TIMEOUT_MILLIS;
        while (hasFocus.get() != focused && SystemClock.uptimeMillis() < end) {
            Thread.sleep(50);
            scenario().onActivity(activity -> hasFocus.set(view.apply(activity).hasWindowFocus()));
        }
        assertEquals("The window focus of the WebView", focused, hasFocus.get());
    }

    // Focuses the element and returns the connection that the input method gets for it.
    private @NonNull InputConnection connectInputMethod(@NonNull String id) throws Exception {
        AtomicReference<InputConnection> connection = new AtomicReference<>();
        for (int i = 0; i < 60 && connection.get() == null; i++) {
            run("document.getElementById('" + id + "').focus()");
            scenario().onActivity(activity -> {
                WebView webView = view.apply(activity);
                if (webView.onCheckIsTextEditor())
                    connection.set(webView.onCreateInputConnection(new EditorInfo()));
            });
            if (connection.get() == null)
                Thread.sleep(250);
        }
        assertNotNull("The field gave the input method no connection", connection.get());
        return connection.get();
    }

    // Runs an action of the input method's editing panel, such as android.R.id.copy.
    private void performAction(@NonNull InputConnection connection, int id) {
        scenario().onActivity(activity -> assertTrue(connection.performContextMenuAction(id)));
    }

    /** Ctrl+C on text of the page puts the text on Android's clipboard, and its markup as the HTML of the clip. */
    @Test
    public void ctrlCPutsTheSelectedTextAndItsMarkupOnTheClipboard() throws Exception {
        loadPage("<p id='source'><b>bold</b> words</p>");
        copyElement("source");

        ClipData clip = waitForClip("bold words");
        assertTrue(clip.getDescription().hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML));
        String html = clip.getItemAt(0).getHtmlText();
        assertNotNull(html);
        assertTrue(html, html.matches("(?s).*<b[ >].*bold</b>.*"));
    }

    /** A page's own Copy button puts its text on Android's clipboard, with navigator.clipboard.writeText(). */
    @Test
    public void aCopyButtonOfThePagePutsItsTextOnTheClipboard() throws Exception {
        loadPage(BUTTON_STYLE + "<button onclick=\"navigator.clipboard.writeText('written by the page').then("
                 + "() => { document.title = 'written'; }, e => { document.title = 'refused ' + e.name; })\">"
                 + "Copy</button>");
        tap();

        assertScriptResult("document.title", "\"written\"");
        waitForClip("written by the page");
    }

    /** The same with document.execCommand('copy'), which copies the selection. */
    @Test
    public void theCopyCommandOfThePagePutsTheSelectionOnTheClipboard() throws Exception {
        loadPage(BUTTON_STYLE + "<p id='source'>chosen words</p><button onclick=\""
                 + "getSelection().selectAllChildren(document.getElementById('source'));"
                 + "document.title = document.execCommand('copy') ? 'copied' : 'refused'\">Copy</button>");
        tap();

        assertScriptResult("document.title", "\"copied\"");
        waitForClip("chosen words");
    }

    /**
     * A copy in a page of an ephemeral session is marked as sensitive, and one in a page of a session that keeps its
     * data is not. One view shows the pages in turn, as a browser does with its tabs.
     */
    @Test
    public void onlyACopyInAPrivatePageIsSensitive() throws Exception {
        WebContext normalContext = newContext(false);
        WebContext privateContext = newContext(true);
        try {
            for (int i = 0; i < 4; i++) {
                boolean isPrivate = i % 2 == 1;
                String words = "words of page " + i;
                WebPageTestHelper.RecordingClient client = new WebPageTestHelper.RecordingClient();
                WebPage page = WebPageTestHelper.newPage(isPrivate ? privateContext : normalContext, client);
                WebPageTestHelper.loadHtml(page, client, "<p id='source'>" + words + "</p>");
                scenario().onActivity(activity -> {
                    activity.getWebView().setPage(page);
                    activity.getWebView().requestFocus();
                });
                waitForWindowFocus(true);

                copyElement("source");
                assertEquals(words, isPrivate, isSensitive(waitForClip(words)));
            }
        } finally {
            WebPageTestHelper.onMain(() -> {
                normalContext.destroy();
                privateContext.destroy();
            });
        }
    }

    /**
     * The view of a private page marks the copies of the window only while the user sees it, since an app may keep a
     * view for each of its tabs in the window and hide all but one.
     */
    @Test
    public void aHiddenPrivatePageMakesNoCopySensitive() throws Exception {
        WebContext normalContext = newContext(false);
        WebContext privateContext = newContext(true);
        AtomicReference<WebView> normalView = new AtomicReference<>();
        scenario().onActivity(activity -> {
            activity.getWebView().setPage(new WebPage(privateContext));
            activity.getWebView().setVisibility(View.GONE);
            normalView.set(new WebView(activity, normalContext));
            ((ViewGroup)activity.getWebView().getParent())
                .addView(normalView.get(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                                                                         ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        });
        view = activity -> normalView.get();
        try {
            loadPage("<p id='first'>first words</p><p id='second'>second words</p>");
            copyElement("first");
            assertFalse(isSensitive(waitForClip("first words")));

            // WebKit does not tell which of two pages that the user sees copied.
            scenario().onActivity(activity -> activity.getWebView().setVisibility(View.VISIBLE));
            copyElement("second");
            assertTrue(isSensitive(waitForClip("second words")));
        } finally {
            scenario().onActivity(activity -> {
                normalView.get().destroy();
                normalContext.destroy();
                privateContext.destroy();
            });
        }
    }

    /** A copy whose markup is too large for a clip still puts its text on Android's clipboard. */
    @Test
    public void aCopyTooLargeWithItsMarkupKeepsItsText() throws Exception {
        int words = 20000;
        String span = "<span style='color: rgb(10, 20, 30); font-weight: bold; text-decoration: underline'>";
        String fill = "Array.from({length: " + words + "}, (_, i) => \"" + span + "w\" + i + '</span>').join(' ')";
        loadPage("<div id='source'></div><script>document.getElementById('source').innerHTML = " + fill + ";</script>");
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < words; i++)
            text.append(i > 0 ? " w" : "w").append(i);

        copyElement("source");
        long end = SystemClock.uptimeMillis() + TIMEOUT_MILLIS;
        ClipData clip = getClip();
        while (textOf(clip) == null && SystemClock.uptimeMillis() < end) {
            Thread.sleep(100);
            clip = getClip();
        }
        assertNotNull("Android's clip stayed empty", textOf(clip));
        assertEquals(text.toString(), textOf(clip).trim());
        assertFalse(clip.getDescription().hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML));
    }

    /** Ctrl+V pastes text that another app copied, and pastes its HTML as markup where the page takes markup. */
    @Test
    public void ctrlVPastesWhatAnotherAppCopied() throws Exception {
        loadPage("<textarea id='field'></textarea><div id='rich' contenteditable>x</div>");

        setClip(ClipData.newPlainText(null, "copied elsewhere"));
        pasteWithCtrlVUntil("field", "document.getElementById('field').value", "\"copied elsewhere\"");

        setClip(ClipData.newHtmlText(null, "rich words", "<b>rich</b> words"));
        pasteWithCtrlVUntil("rich", "(b => b ? b.textContent : '')(document.querySelector('#rich b'))", "\"rich\"");
    }

    /**
     * A clip that another app sets while the window of the WebView has not the focus, as when the user goes to that
     * app, pastes once the window has the focus again, of which Android tells instead of the change of the clip.
     */
    @Test
    public void aClipSetWhileTheWindowHadNoFocusPastesWhenItComesBack() throws Exception {
        loadPage("<textarea id='field'></textarea>");
        run("document.getElementById('field').focus()");
        AtomicReference<Dialog> dialog = new AtomicReference<>();
        scenario().onActivity(activity -> {
            dialog.set(new Dialog(activity));
            dialog.get().setContentView(new TextView(activity));
            dialog.get().show();
        });
        waitForWindowFocus(false);
        setClip(ClipData.newPlainText(null, "copied elsewhere"));
        // Android tells the app of the change while the WebView's window has no focus to read the clip with.
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(500);
        scenario().onActivity(activity -> dialog.get().dismiss());
        waitForWindowFocus(true);

        pressWithCtrl(KeyEvent.KEYCODE_V);
        assertScriptResult("document.getElementById('field').value", "\"copied elsewhere\"");
    }

    /**
     * A WebView that joins a window that has the focus already pastes a clip that another app set while no WebView was
     * in it, of which no change of focus tells.
     */
    @Test
    public void aWebViewThatJoinsAFocusedWindowPastesTheLatestClip() throws Exception {
        AtomicReference<ViewGroup> parent = new AtomicReference<>();
        scenario().onActivity(activity -> {
            parent.set((ViewGroup)activity.getWebView().getParent());
            parent.get().removeView(activity.getWebView());
        });
        setClip(ClipData.newPlainText(null, "copied elsewhere"));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(500);

        AtomicReference<WebView> joining = new AtomicReference<>();
        scenario().onActivity(activity -> {
            joining.set(new WebView(activity.getApplicationContext()));
            parent.get().addView(joining.get(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                                                                              ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        });
        view = activity -> joining.get();
        loadPage("<textarea id='field'></textarea>");
        run("document.getElementById('field').focus()");

        pressWithCtrl(KeyEvent.KEYCODE_V);
        assertScriptResult("document.getElementById('field').value", "\"copied elsewhere\"");
    }

    /**
     * A copy in another view of the app, such as an address field, pastes at the first Ctrl+V once the WebView takes
     * the focus. Android reports the clip only in a later task, so the copy, the focus and the paste come in one task.
     */
    @Test
    public void aCopyInAnotherViewOfTheAppPastesOnceTheWebViewHasTheFocus() throws Exception {
        loadPage("<textarea id='field'></textarea>");
        run("document.getElementById('field').focus()");
        scenario().onActivity(activity -> {
            TextView other = new TextView(activity);
            other.setFocusableInTouchMode(true);
            ((ViewGroup)activity.getWebView().getParent()).addView(other);
            assertTrue(other.requestFocus());
        });

        scenario().onActivity(activity -> {
            clipboard.setPrimaryClip(ClipData.newPlainText(null, "copied in the app"));
            assertTrue(activity.getWebView().requestFocus());
            pressWithCtrl(activity.getWebView(), KeyEvent.KEYCODE_V);
        });
        assertScriptResult("document.getElementById('field').value", "\"copied in the app\"");
    }

    /** Ctrl+V pastes an image that another app copied, which the clip names by a content URI. */
    @Test
    public void ctrlVPastesAnImageThatAnotherAppCopied() throws Exception {
        loadPage("<div id='rich' contenteditable>x</div>");
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, "clipboard-test.png");
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        assertNotNull(uri);
        try {
            Bitmap bitmap = Bitmap.createBitmap(4, 3, Bitmap.Config.ARGB_8888);
            bitmap.eraseColor(Color.RED);
            try (OutputStream stream = resolver.openOutputStream(uri)) {
                assertNotNull(stream);
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream));
            }

            setClip(ClipData.newUri(resolver, null, uri));
            pasteWithCtrlVUntil(
                "rich", "(i => i ? i.naturalWidth + 'x' + i.naturalHeight : '')(document.querySelector('#rich img'))",
                "\"4x3\"");
        } finally {
            resolver.delete(uri, null, null);
        }
    }

    /**
     * A file that is no image does not paste when a clip names it as one: the page gets none of its bytes. Android's
     * provider of media would open it, whatever type it is asked for.
     */
    @Test
    public void aFileThatIsNoImageDoesNotPasteAsOne() throws Exception {
        loadPage("<div id='rich' contenteditable>x</div><script>var pasted = '';"
                 + "document.addEventListener('paste', e => { const files = Array.from(e.clipboardData.files);"
                 + "pasted = Array.from(e.clipboardData.types).join() + files.reduce((sum, f) => sum + f.size, 0); });"
                 + "</script>");
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, "clipboard-test.txt");
        values.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
        Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        assertNotNull(uri);
        try {
            try (OutputStream stream = resolver.openOutputStream(uri)) {
                assertNotNull(stream);
                stream.write("private words".getBytes(StandardCharsets.UTF_8));
            }

            setClip(new ClipData(new ClipDescription(null, new String[] {"image/png"}), new ClipData.Item(uri)));
            pasteWithCtrlVUntil("rich", "pasted", "\"Files0\"");
        } finally {
            resolver.delete(uri, null, null);
        }
    }

    /**
     * Files of the app's own providers, which the app reads with its own rights, do not paste: not an image that a
     * clip names, also with a user id before the authority, nor the text behind the URI of a text clip, which pastes as
     * the URI. An image that does not paste leaves the page as it was.
     */
    @Test
    public void filesOfTheAppOwnProvidersDoNotPaste() throws Exception {
        loadPage("<textarea id='field'></textarea><div id='rich' contenteditable>x</div><script>var types = '';"
                 + "document.addEventListener('paste', e => { types = Array.from(e.clipboardData.types).join(); });"
                 + "</script>");
        // The provider serves its files to the app.
        try (InputStream stream = resolver.openInputStream(TestPrivateFilesProvider.uri("private.png"))) {
            assertNotNull(stream);
            assertNotEquals(-1, stream.read());
        }

        String[] authorities = {TestPrivateFilesProvider.AUTHORITY, "0@" + TestPrivateFilesProvider.AUTHORITY};
        for (String authority : authorities) {
            // A text clip between the images shows when the next one has reached the page.
            setClip(ClipData.newPlainText(null, "text"));
            pasteWithCtrlVUntil("rich", "types", "\"text/plain\"");
            setClip(new ClipData(new ClipDescription(null, new String[] {"image/png"}),
                                 new ClipData.Item(Uri.parse("content://" + authority + "/private.png"))));
            pasteWithCtrlVUntil("rich", "types", "\"Files\"");
            assertEquals(authority, "0", run("document.querySelectorAll('#rich img').length"));
        }

        Uri text = TestPrivateFilesProvider.uri("private.txt");
        setClip(new ClipData(new ClipDescription(null, new String[] {ClipDescription.MIMETYPE_TEXT_PLAIN}),
                             new ClipData.Item(text)));
        pasteWithCtrlVUntil("field", "document.getElementById('field').value", "\"" + text + "\"");
    }

    /**
     * A type of the page's own, which Android's clipboard cannot carry, pastes back into the page while the clip on
     * Android is still the one that the page copied, and its text reaches Android.
     */
    @Test
    public void aTypeOfThePageOwnPastesBackIntoThePage() throws Exception {
        loadPage("<p id='source'>plain words</p><textarea id='field'></textarea><script>"
                 + "document.addEventListener('copy', e => {"
                 + "  e.clipboardData.setData('text/plain', 'plain words');"
                 + "  e.clipboardData.setData('text/x-test', 'own type');"
                 + "  e.preventDefault();"
                 + "});"
                 + "var pasted = '';"
                 + "document.addEventListener('paste', e => {"
                 + "  pasted = e.clipboardData.getData('text/x-test');"
                 + "  e.preventDefault();"
                 + "});</script>");
        copyElement("source");
        waitForClip("plain words");

        // Android tells WPEView of the new clip a moment later; the paste has to come after that.
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(500);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();

        run("document.getElementById('field').focus()");
        pressWithCtrl(KeyEvent.KEYCODE_V);
        assertScriptResult("pasted", "\"own type\"");
    }

    /**
     * A page cannot read the clipboard that the user can paste from: navigator.clipboard.readText(), even after a tap,
     * and document.execCommand('paste') make WebKit ask for permission, and WPEView does not pass that request on, so
     * it is refused.
     */
    @Test
    public void aScriptCannotReadTheClipboard() throws Exception {
        loadPage(BUTTON_STYLE + "<textarea id='field'></textarea><button onclick=\"navigator.clipboard.readText().then("
                 + "t => { document.title = 'read ' + t; }, e => { document.title = 'refused ' + e.name; })\">"
                 + "Read</button>");
        setClip(ClipData.newPlainText(null, "copied elsewhere"));
        pasteWithCtrlVUntil("field", "document.getElementById('field').value", "\"copied elsewhere\"");

        tap();
        assertScriptResult("document.title", "\"refused NotAllowedError\"");

        run("document.getElementById('field').value = ''; document.getElementById('field').focus()");
        assertEquals("false", run("document.execCommand('paste')"));
        assertEquals("\"\"", run("document.getElementById('field').value"));
    }

    /** A page cannot change Android's clipboard, which other apps paste from, before the user does something in it. */
    @Test
    public void aScriptCannotCopyWithoutATap() throws Exception {
        setClip(ClipData.newPlainText(null, "copied elsewhere"));
        // A script of the page, since the ones that the app runs count as the user's.
        loadPage("<script>addEventListener('load', () => setTimeout(() => navigator.clipboard.writeText('of the page')"
                 + ".then(() => { document.title = 'copied'; }, e => { document.title = 'refused ' + e.name; })))"
                 + "</script>");
        assertScriptResult("document.title", "\"refused NotAllowedError\"");
        assertEquals("copied elsewhere", textOf(getClip()));
    }

    /** WebKit copies nothing from a password field, so its text never reaches Android's clipboard. */
    @Test
    public void ctrlCInAPasswordFieldCopiesNothing() throws Exception {
        loadPage("<input id='text' value='visible words'><input id='password' type='password' value='secret'>");
        // The same keys copy from a field of text.
        run("document.getElementById('text').select()");
        pressWithCtrl(KeyEvent.KEYCODE_C);
        waitForClip("visible words");

        run("document.getElementById('password').select()");
        pressWithCtrl(KeyEvent.KEYCODE_C);
        // WebKit writes the clipboard while it handles the key, before it answers a script sent after the key.
        run("0");
        assertEquals("visible words", textOf(getClip()));
    }

    /** The Select all, Copy, Cut and Paste of the keyboard's editing panel use Android's clipboard. */
    @Test
    public void theKeyboardEditingActionsUseTheClipboard() throws Exception {
        loadPage("<textarea id='field'>copied words</textarea>");
        InputConnection connection = connectInputMethod("field");

        performAction(connection, android.R.id.selectAll);
        performAction(connection, android.R.id.copy);
        waitForClip("copied words");

        run("document.getElementById('field').value = 'cut words'");
        performAction(connection, android.R.id.selectAll);
        performAction(connection, android.R.id.cut);
        waitForClip("cut words");
        assertScriptResult("document.getElementById('field').value", "\"\"");

        setClip(ClipData.newPlainText(null, "copied elsewhere"));
        Paste paste = () -> performAction(connection, android.R.id.paste);
        pasteUntil("field", paste, "document.getElementById('field').value", "\"copied elsewhere\"");
    }

    /** Paste as plain text of the keyboard pastes the text of a clip that has HTML, without its markup. */
    @Test
    public void theKeyboardPastesAsPlainText() throws Exception {
        loadPage("<div id='rich' contenteditable>x</div>");
        InputConnection connection = connectInputMethod("rich");
        setClip(ClipData.newHtmlText(null, "rich words", "<b>rich</b> words"));

        Paste paste = () -> performAction(connection, android.R.id.pasteAsPlainText);
        String script = "(r => r.querySelector('b') ? 'markup' : r.textContent)(document.getElementById('rich'))";
        pasteUntil("rich", paste, script, "\"rich words\"");
    }

    /** A keyboard that sets a clip and pastes it at once, as from the clips that it remembers, pastes that clip. */
    @Test
    public void theKeyboardPastesTheClipThatItJustSet() throws Exception {
        loadPage("<textarea id='field'></textarea>");
        InputConnection connection = connectInputMethod("field");
        // In one task, before Android can report the clip.
        scenario().onActivity(activity -> {
            clipboard.setPrimaryClip(ClipData.newPlainText(null, "remembered"));
            assertTrue(connection.performContextMenuAction(android.R.id.paste));
        });
        assertScriptResult("document.getElementById('field').value", "\"remembered\"");
    }

    /** Text that the keyboard types after its paste goes after the pasted text. */
    @Test
    public void theKeyboardTypesAfterItsPaste() throws Exception {
        loadPage("<textarea id='field'></textarea>");
        InputConnection connection = connectInputMethod("field");
        setClip(ClipData.newPlainText(null, "pasted"));

        performAction(connection, android.R.id.paste);
        assertScriptResult("document.getElementById('field').value", "\"pasted\"");
        scenario().onActivity(activity -> connection.commitText(" typed", 1));
        assertScriptResult("document.getElementById('field').value", "\"pasted typed\"");
    }

    /**
     * A paste of the keyboard while it composes a word keeps the word as it is, before the pasted text, and the
     * keyboard goes on after it. The page shows the word before the paste, as it does when a person types it.
     */
    @Test
    public void theKeyboardPastesAfterTheWordThatItComposes() throws Exception {
        loadPage("<textarea id='field'></textarea>");
        InputConnection connection = connectInputMethod("field");
        setClip(ClipData.newPlainText(null, " pasted"));

        scenario().onActivity(activity -> connection.setComposingText("word", 1));
        assertScriptResult("document.getElementById('field').value", "\"word\"");
        performAction(connection, android.R.id.paste);
        assertScriptResult("document.getElementById('field').value", "\"word pasted\"");
        scenario().onActivity(activity -> connection.commitText(" typed", 1));
        assertScriptResult("document.getElementById('field').value", "\"word pasted typed\"");
    }
}
