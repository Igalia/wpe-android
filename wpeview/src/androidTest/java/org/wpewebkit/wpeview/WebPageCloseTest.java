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

import android.os.SystemClock;
import android.system.OsConstants;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.rules.ActivityScenarioRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wpewebkit.wpe.httpserver.HttpResponse;
import org.wpewebkit.wpe.httpserver.HttpServer;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.wpewebkit.wpeview.WebPageTestHelper.evaluate;
import static org.wpewebkit.wpeview.WebPageTestHelper.killWebProcesses;
import static org.wpewebkit.wpeview.WebPageTestHelper.loadHtml;
import static org.wpewebkit.wpeview.WebPageTestHelper.newPage;
import static org.wpewebkit.wpeview.WebPageTestHelper.onMain;
import static org.wpewebkit.wpeview.WebPageTestHelper.onMainGet;
import static org.wpewebkit.wpeview.WebPageTestHelper.signalWebProcesses;
import static org.wpewebkit.wpeview.WebPageTestHelper.tap;
import static org.wpewebkit.wpeview.WebPageTestHelper.waitForResult;

/**
 * A page that the app asks to close ({@link WebPage#tryClose}): one with a beforeunload handler that the user
 * interacted with asks first, and the app hears whether it can close. A page that cannot answer can close.
 */
@RunWith(AndroidJUnit4.class)
public class WebPageCloseTest {
    private static final String PAGE = "<!doctype html><title>Close Test</title><body><p>Testcase.</p><script>"
                                       + "window.asked = 0; window.onbeforeunload = event => {"
                                       + " window.asked++; event.preventDefault(); event.returnValue = ''; };"
                                       + "</script>";
    // More than WebKit waits for a page, so that a late end of the wait shows.
    private static final long SETTLE_MS = 1000;

    @Rule
    public ActivityScenarioRule<WebViewTestActivity> activityRule =
        new ActivityScenarioRule<>(WebViewTestActivity.class);

    private WebContext context;
    private WebView view;
    private WebPage page;
    private final WebPageTestHelper.RecordingClient client = new WebPageTestHelper.RecordingClient();
    // The questions of the page, the answers it gave to the app, and the times it asked to close by itself.
    private final BlockingQueue<WPEJsResult> questions = new LinkedBlockingQueue<>();
    private final BlockingQueue<Boolean> answers = new LinkedBlockingQueue<>();
    private final BlockingQueue<WebPage> closes = new LinkedBlockingQueue<>();

    private final WebPageChromeClient chromeClient = new WebPageChromeClient() {
        @Override
        public boolean onJsBeforeUnload(@NonNull WebPage source, @Nullable String url, @Nullable String message,
                                        @NonNull WPEJsResult result) {
            questions.add(result);
            return true;
        }

        @Override
        public void onCloseWindow(@NonNull WebPage source) {
            closes.add(source);
        }
    };

    @Before
    public void setUp() throws Exception {
        activityRule.getScenario().onActivity(activity -> {
            context = new WebContext(activity, false, true);
            view = new WebView(activity, context);
            activity.addContentView(view, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                                                                     ViewGroup.LayoutParams.MATCH_PARENT));
        });
        page = newPage(context, client);
        onMain(() -> page.setChromeClient(chromeClient));
        loadHtml(page, client, PAGE);
    }

    @After
    public void tearDown() {
        onMain(() -> {
            ((ViewGroup)view.getParent()).removeView(view);
            view.destroy();
            page.destroy();
            context.destroy();
        });
    }

    // Shows the page, and taps it, as WebKit lets only a page that the user interacted with ask.
    private void showAndTap() throws InterruptedException {
        onMain(() -> view.setPage(page));
        assertEquals("\"visible\"", waitForResult(page, "document.visibilityState", "\"visible\""));
        tap(view);
        assertEquals("true", waitForResult(page, "navigator.userActivation.hasBeenActive", "true"));
    }

    private void tryClose() { onMain(() -> page.tryClose(answers::add)); }

    private WPEJsResult waitForQuestion() throws InterruptedException {
        WPEJsResult question = questions.poll(WebPageTestHelper.TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertNotNull("The page did not ask", question);
        return question;
    }

    private void waitForAnswer(boolean canClose) throws InterruptedException {
        assertEquals(canClose, answers.poll(WebPageTestHelper.TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }

    // Nothing more comes: neither another answer, nor a request to close that the app did not make.
    private void assertNothingElse() throws InterruptedException {
        assertNull("The page answered", answers.poll(SETTLE_MS, TimeUnit.MILLISECONDS));
        assertNull("The page asked to close by itself", closes.poll());
        assertNull("The page asked again", questions.poll());
    }

    /** A page with no handler can close, and closes nothing by itself. */
    @Test
    public void testPageWithoutHandler() throws Exception {
        loadHtml(page, client, "<!doctype html><title>No handler</title>");
        tryClose();
        waitForAnswer(true);
        assertNothingElse();
        assertEquals("\"No handler\"", evaluate(page, "document.title"));
    }

    /** The handler of a page that the user did not interact with runs, but does not ask. */
    @Test
    public void testPageThatTheUserDidNotUse() throws Exception {
        tryClose();
        waitForAnswer(true);
        assertNothingElse();
        assertEquals("1", evaluate(page, "window.asked"));
    }

    /** Staying keeps the page as it was, and it asks again the next time. Then leaving lets the app destroy it. */
    @Test
    public void testPageThatAsks() throws Exception {
        showAndTap();
        evaluate(page, "window.typed = 'kept'");
        tryClose();
        WPEJsResult stay = waitForQuestion();
        assertNull("The page answered before the user", answers.poll(SETTLE_MS, TimeUnit.MILLISECONDS));
        onMain(stay::cancel);
        waitForAnswer(false);
        assertNothingElse();
        assertEquals("\"kept\"", evaluate(page, "window.typed"));

        onMain(() -> page.tryClose(canClose -> {
            page.destroy();
            answers.add(canClose);
        }));
        onMain(waitForQuestion()::confirm);
        waitForAnswer(true);
        assertNothingElse();
    }

    /** WebKit waits a short time for the page after the answer too, which must not close a page that stays. */
    @Test
    public void testPageThatIsSlowAfterStaying() throws Exception {
        showAndTap();
        tryClose();
        WPEJsResult stay = waitForQuestion();
        signalWebProcesses(OsConstants.SIGSTOP);
        try {
            onMain(stay::cancel);
            waitForAnswer(false);
            assertNothingElse();
        } finally {
            signalWebProcesses(OsConstants.SIGCONT);
        }
        assertNothingElse();
        // window.close() reaches the app again once the page answers.
        evaluate(page, "window.onbeforeunload = null; setTimeout(() => window.close()); 0");
        assertNotNull(closes.poll(WebPageTestHelper.TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }

    /** A page that is not shown stays, as the user cannot see its question, unless the app takes it. */
    @Test
    public void testPageNotShown() throws Exception {
        showAndTap();
        onMain(() -> {
            view.setPage(null);
            page.setChromeClient(new WebPageChromeClient());
        });
        tryClose();
        waitForAnswer(false);
        assertNothingElse();

        onMain(() -> page.setChromeClient(chromeClient));
        tryClose();
        onMain(waitForQuestion()::confirm);
        waitForAnswer(true);
    }

    /** Each caller gets the answer, and the page asks once, for as long as the user takes. */
    @Test
    public void testAskedAgainMeanwhile() throws Exception {
        showAndTap();
        tryClose();
        WPEJsResult question = waitForQuestion();
        tryClose();
        assertNothingElse();
        onMain(question::cancel);
        waitForAnswer(false);
        waitForAnswer(false);
        assertNothingElse();
    }

    /**
     * The app asks again as soon as it hears that the page stays. WebKit then has two requests, and the end of the
     * first must not count for the second.
     */
    @Test
    public void testAskedAgainAsThePageStays() throws Exception {
        showAndTap();
        onMain(() -> page.tryClose(canClose -> {
            answers.add(canClose);
            page.tryClose(answers::add);
        }));
        WPEJsResult stay = waitForQuestion();
        onMain(stay::cancel);
        waitForAnswer(false);
        WPEJsResult leave = waitForQuestion();
        assertNull("The page answered before the user", answers.poll(SETTLE_MS, TimeUnit.MILLISECONDS));
        onMain(leave::confirm);
        waitForAnswer(true);
        assertNothingElse();
    }

    /**
     * The question of a page that is not shown is cancelled while WebKit still tells of it. The app that hears that the
     * page stays then takes the question itself, and asks again.
     */
    @Test
    public void testAskedAgainAfterAQuestionNotShown() throws Exception {
        showAndTap();
        onMain(() -> {
            view.setPage(null);
            page.setChromeClient(new WebPageChromeClient());
            page.tryClose(canClose -> {
                answers.add(canClose);
                page.setChromeClient(chromeClient);
                page.tryClose(answers::add);
            });
        });
        waitForAnswer(false);
        onMain(waitForQuestion()::confirm);
        waitForAnswer(true);
        assertNothingElse();
    }

    /**
     * The app is busy for longer than WebKit waits for the page, which asked in time. Its question then waits for the
     * app together with the end of the wait, and must come first, or the page closes and what the user typed is lost.
     */
    @Test
    public void testAppThatIsBusyWhileThePageAsks() throws Exception {
        showAndTap();
        onMain(() -> {
            page.tryClose(answers::add);
            SystemClock.sleep(SETTLE_MS);
        });
        onMain(waitForQuestion()::cancel);
        waitForAnswer(false);
        assertNothingElse();
    }

    /** A page whose scripts never end cannot be asked. */
    @Test
    public void testPageThatHangs() throws Exception {
        showAndTap();
        onMain(() -> page.evaluateJavascript("for (;;) {}", null));
        tryClose();
        waitForAnswer(true);
        assertNull("The page asked", questions.poll());
    }

    // Shows a page that asks, and starts the load of another one, which the server holds. That one has another host
    // name, so that WebKit runs it in another web process, and does not ask the first one before it is left.
    private void startAnotherPage(HttpServer server, CountDownLatch released) throws Exception {
        HttpResponse response = new HttpResponse();
        response.setStatusCode(200);
        response.setStatusMessage("OK");
        response.addHeader("Content-Type", "text/html; charset=utf-8");
        response.setBody("<!doctype html><title>Next</title>");
        response.holdUntil(released);
        String next = server.setResponse("/next", response).replace("localhost", "127.0.0.1");
        WebPageTestHelper.loadUrl(page, client, WebPageTestHelper.servePage(server, "/asks", PAGE));
        showAndTap();
        onMain(() -> page.loadUrl(next));
        // The script waits until WebKit has started the load.
        assertEquals("\"visible\"", evaluate(page, "document.visibilityState"));
    }

    /**
     * Another page takes the place of the one that asks, as when the server answers a load that started before. The
     * page that asked runs in another web process, which waits for the user, and WebKit drops its answer.
     */
    @Test
    public void testAnotherPageComesWhileThePageAsks() throws Exception {
        CountDownLatch released = new CountDownLatch(1);
        HttpServer server = HttpServer.start();
        try {
            startAnotherPage(server, released);
            tryClose();
            waitForQuestion();
            released.countDown();
            waitForAnswer(true);
            assertEquals("\"Next\"", waitForResult(page, "document.title", "\"Next\""));

            // The page that came can be asked in turn.
            loadHtml(page, client, PAGE);
            showAndTap();
            tryClose();
            onMain(waitForQuestion()::cancel);
            waitForAnswer(false);
        } finally {
            released.countDown();
            server.shutdown();
        }
    }

    /** The same for a page that hangs: the end of WebKit's wait for it must not close the page that came. */
    @Test
    public void testAnotherPageComesWhileThePageHangs() throws Exception {
        CountDownLatch released = new CountDownLatch(1);
        HttpServer server = HttpServer.start();
        try {
            startAnotherPage(server, released);
            onMain(() -> page.evaluateJavascript("for (;;) {}", null));
            tryClose();
            released.countDown();
            waitForAnswer(true);
            assertEquals("\"Next\"", waitForResult(page, "document.title", "\"Next\""));
            assertNothingElse();
        } finally {
            released.countDown();
            server.shutdown();
        }
    }

    /** The question goes with the web process, and nothing is left to lose. */
    @Test
    public void testWebProcessEndsWhileThePageAsks() throws Exception {
        showAndTap();
        tryClose();
        WPEJsResult question = waitForQuestion();
        killWebProcesses();
        waitForAnswer(true);
        onMain(question::cancel);
        assertNothingElse();
        // Nor does a page with no web process ask.
        tryClose();
        waitForAnswer(true);
    }

    /** A view asks the page it shows. One that shows no page has nothing to lose. */
    @Test
    public void testView() throws Exception {
        onMain(() -> {
            view.setPage(null);
            view.tryClose(answers::add);
        });
        waitForAnswer(true);

        showAndTap();
        onMain(() -> view.tryClose(answers::add));
        onMain(waitForQuestion()::cancel);
        waitForAnswer(false);
        assertNothingElse();
    }

    /** A destroyed page answers nothing: its question is cancelled, but the user did not stay. */
    @Test
    public void testDestroyWhileThePageAsks() throws Exception {
        showAndTap();
        tryClose();
        waitForQuestion();
        onMain(page::destroy);
        assertNothingElse();
        tryClose();
        assertNull("The page answered", answers.poll());
        assertTrue(onMainGet(page::isDestroyed));
    }

    /** The same for a page that the view made, which goes with it, and whose question the view shows itself. */
    @Test
    public void testDestroyTheViewWhileItsPageAsks() throws Exception {
        onMain(() -> {
            page.destroy();
            page = view.getPage();
            page.setClient(client);
        });
        loadHtml(page, client, PAGE);
        showAndTap();
        tryClose();
        WebPageTestHelper.waitFor("The view shows no question", () -> !view.hasWindowFocus());
        onMain(view::destroy);
        assertNothingElse();
    }
}
