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

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.wpewebkit.wpeview.WebPageTestHelper.TIMEOUT_SECONDS;
import static org.wpewebkit.wpeview.WebPageTestHelper.evaluate;
import static org.wpewebkit.wpeview.WebPageTestHelper.loadHtml;
import static org.wpewebkit.wpeview.WebPageTestHelper.newPage;
import static org.wpewebkit.wpeview.WebPageTestHelper.onMain;
import static org.wpewebkit.wpeview.WebPageTestHelper.onMainGet;

/**
 * Scripts that the app runs in worlds of its own with {@link WebPage#callAsyncJavascriptFunction}: apart from the
 * scripts of the page, awaited, and not as user gestures.
 */
@RunWith(AndroidJUnit4.class)
public class WebPageScriptWorldTest {
    private static final String WORLD = "app";
    // A page that asks before it is left, once the user interacted with it.
    private static final String ASKING_PAGE =
        "<html><body onbeforeunload=\"event.preventDefault(); event.returnValue = ''\">asks</body></html>";

    private WebContext context;
    private WebPage page;
    private final WebPageTestHelper.RecordingClient client = new WebPageTestHelper.RecordingClient();
    private final BlockingQueue<String> beforeUnloads = new LinkedBlockingQueue<>();

    @Before
    public void setUp() {
        android.content.Context appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        onMain(() -> context = new WebContext(appContext, false, true));
        page = newPage(context, client);
        onMain(() -> {
            page.setChromeClient(new WebPageChromeClient() {
                @Override
                public boolean onJsBeforeUnload(@NonNull WebPage source, @Nullable String url, @Nullable String message,
                                                @NonNull WPEJsResult result) {
                    beforeUnloads.add(String.valueOf(url));
                    result.confirm();
                    return true;
                }
            });
        });
    }

    @After
    public void tearDown() {
        onMain(() -> context.destroy());
    }

    private String call(@NonNull String body) throws InterruptedException {
        BlockingQueue<String> result = new LinkedBlockingQueue<>();
        onMain(() -> page.callAsyncJavascriptFunction(body, WORLD, result::add));
        String value = result.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertNotNull("The script gave no result: " + body, value);
        return value;
    }

    private String call(@NonNull String body, @NonNull Map<String, ?> arguments) throws InterruptedException {
        BlockingQueue<String> result = new LinkedBlockingQueue<>();
        onMain(() -> page.callAsyncJavascriptFunction(body, arguments, WORLD, result::add));
        String value = result.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertNotNull("The script gave no result: " + body, value);
        return value;
    }

    /**
     * The world shares the document of the page, but neither the globals of the page nor its built in objects, and the
     * page does not see the globals of the world.
     */
    @Test
    public void testScriptRunsApartFromThePage() throws Exception {
        loadHtml(page, client, "<html><head><title>shared</title><script>var secret = 'page';</script></head></html>");
        assertEquals("\"shared\"", call("return document.title"));
        assertEquals("\"undefined\"", call("return typeof secret"));

        assertEquals("\"app\"", call("window.kept = 'app'; return kept"));
        assertEquals("\"undefined\"", evaluate(page, "typeof kept"));

        // Scripts that run at the same time share the globals of their world.
        BlockingQueue<String> waiting = new LinkedBlockingQueue<>();
        onMain(()
                   -> page.callAsyncJavascriptFunction(
                       "window.shared = 'set'; await new Promise(resolve => setTimeout(resolve, 1000)); return 0",
                       WORLD, waiting::add));
        Thread.sleep(200);
        assertEquals("\"set\"", call("return shared"));
        assertEquals("0", waiting.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));

        evaluate(page, "Array.prototype.join = () => 'changed'");
        assertEquals("\"a,b\"", call("return ['a', 'b'].join()"));
    }

    /**
     * The arguments reach the function as variables, as they are: strings, numbers, and maps of them as objects, also a
     * map that is in two places.
     */
    @Test
    public void testArguments() throws Exception {
        loadHtml(page, client, "<html><body></body></html>");
        String text = "\"quoted\" 'text'\nwith \\, ${x}, </script>, \u00e9 and \ud83d\ude42";
        Map<String, Object> site = new HashMap<>();
        site.put("name", text);
        site.put("size", 2.5);
        site.put("inner", Collections.singletonMap("deep key", -7));
        Map<String, Object> arguments = new HashMap<>();
        arguments.put("site", site);
        arguments.put("again", site);
        arguments.put("count", 3);
        arguments.put("empty", "");
        arguments.put("none", Collections.emptyMap());
        arguments.put("$_9", 0);
        JSONArray values = new JSONArray(call("return [site.name, site.size, site.inner['deep key'], again.name, "
                                                  + "typeof count, count, empty, Object.keys(none).length, $_9]",
                                              arguments));
        assertEquals(text, values.getString(0));
        assertEquals(2.5, values.getDouble(1), 0);
        assertEquals(-7, values.getInt(2));
        assertEquals(text, values.getString(3));
        assertEquals("number", values.getString(4));
        assertEquals(3, values.getInt(5));
        assertEquals("", values.getString(6));
        assertEquals(0, values.getInt(7));
        assertEquals(0, values.getInt(8));
        assertEquals("\"none\"", call("return typeof site === 'undefined' ? 'none' : 'some'", Collections.emptyMap()));
    }

    /**
     * Scripts reach WebKit whole, also with a null character in them, and a string argument with a surrogate that has
     * no pair reaches the function with U+FFFD in its place, rather than go missing.
     */
    @Test
    public void testScriptsKeepTheirText() throws Exception {
        loadHtml(page, client, "<html><body></body></html>");
        assertEquals("3", call("return 'a\0b'.length"));
        String text = call("return [typeof text === 'string' ? text : null]",
                           Collections.singletonMap("text", "a\ud83d \ud83d\ude42"));
        assertEquals("a\ufffd \ud83d\ude42", new JSONArray(text).getString(0));
    }

    /**
     * Arguments that WebKit would not pass, or names that are not those of variables, are refused before anything runs,
     * also by a WebView.
     */
    @Test
    @SuppressWarnings("unchecked")
    public void testRefusedArguments() throws Exception {
        loadHtml(page, client, "<html><body></body></html>");
        Map<String, Object> holdsItself = new HashMap<>();
        holdsItself.put("self", holdsItself);
        Map<Object, Object> numberKey = new HashMap<>();
        numberKey.put(1, "one");
        Map<String, ?>[] refused = new Map[] {
            Collections.singletonMap("flag", true),
            Collections.singletonMap("list", Collections.singletonList("a")),
            Collections.singletonMap("missing", null),
            Collections.singletonMap("nested", numberKey),
            Collections.singletonMap("nested", holdsItself),
            Collections.singletonMap("two words", "a"),
            Collections.singletonMap("9lives", "a"),
            Collections.singletonMap("a){}//", "a"),
            Collections.singletonMap("\u00e9t\u00e9", "a"),
            Collections.singletonMap("class", "a"),
            Collections.singletonMap("await", "a"),
            Collections.singletonMap("", "a"),
            Collections.singletonMap("text", "a\0b"),
            Collections.singletonMap("nested", Collections.singletonMap("a\0b", "c")),
        };
        WebView webView = onMainGet(() -> new WebView(context, true));
        try {
            onMain(() -> {
                for (Map<String, ?> arguments : refused) {
                    String name = arguments.toString();
                    assertThrows(name, IllegalArgumentException.class,
                                 () -> page.callAsyncJavascriptFunction("window.ran = true", arguments, WORLD, null));
                    assertThrows(name, IllegalArgumentException.class,
                                 () -> webView.callAsyncJavascriptFunction("", arguments, WORLD, null));
                }
            });
        } finally {
            onMain(webView::destroy);
        }
        assertEquals("\"undefined\"", call("return typeof ran"));
    }

    /** The callback gets what the promise of the function settles to, as JSON, or "null". */
    @Test
    public void testResultIsAwaited() throws Exception {
        loadHtml(page, client, "<html><body></body></html>");
        assertEquals("42", call("await new Promise(resolve => setTimeout(resolve, 200)); return 42"));
        assertEquals("{\"a\":[1,\"b\"]}", call("return {a: [1, 'b']}"));
        assertEquals("null", call("return undefined"));
        assertEquals("null", call("throw new Error('thrown')"));
        assertEquals("null", call("return Promise.reject(new Error('rejected'))"));
    }

    /**
     * The script gives the page no user activation, so the page does not ask before it is left. A script that
     * evaluateJavascript runs, as a user gesture, does.
     */
    @Test
    public void testScriptIsNotAUserGesture() throws Exception {
        loadHtml(page, client, ASKING_PAGE);
        assertEquals("false", call("return navigator.userActivation.isActive"));
        assertEquals("false", call("return navigator.userActivation.hasBeenActive"));
        loadHtml(page, client, "<html><body>next</body></html>");
        assertNull("The page asked before it was left", beforeUnloads.poll());

        loadHtml(page, client, ASKING_PAGE);
        evaluate(page, "document.body.textContent");
        assertEquals("true", call("return navigator.userActivation.hasBeenActive"));
        loadHtml(page, client, "<html><body>next</body></html>");
        assertNotNull("The page did not ask before it was left", beforeUnloads.poll());
    }

    /** A function that awaits gets "null" once the page leaves its document. */
    @Test
    public void testLeftDocumentGivesNull() throws Exception {
        loadHtml(page, client, "<html><body></body></html>");
        BlockingQueue<String> result = new LinkedBlockingQueue<>();
        onMain(() -> page.callAsyncJavascriptFunction("await new Promise(() => {}); return 1", WORLD, result::add));
        loadHtml(page, client, "<html><body>next</body></html>");
        assertEquals("null", result.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }

    /** A destroyed page runs no script, and no callback is called, not even that of a function that still awaited. */
    @Test
    public void testDestroyedPageRunsNoScript() throws Exception {
        loadHtml(page, client, "<html><body></body></html>");
        BlockingQueue<String> awaited = new LinkedBlockingQueue<>();
        onMain(() -> page.callAsyncJavascriptFunction("await new Promise(() => {}); return 1", WORLD, awaited::add));
        Thread.sleep(200);
        BlockingQueue<String> result = new LinkedBlockingQueue<>();
        onMain(() -> {
            page.destroy();
            page.callAsyncJavascriptFunction("return 1", WORLD, result::add);
        });
        assertNull(result.poll(1, TimeUnit.SECONDS));
        assertNull("The callback came after the page was destroyed", awaited.poll(5, TimeUnit.SECONDS));
    }
}
