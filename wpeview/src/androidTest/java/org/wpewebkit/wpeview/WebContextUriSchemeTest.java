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
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wpewebkit.wpe.httpserver.HttpResponse;
import org.wpewebkit.wpe.httpserver.HttpServer;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.wpewebkit.wpeview.WebPageTestHelper.TIMEOUT_SECONDS;
import static org.wpewebkit.wpeview.WebPageTestHelper.evaluate;
import static org.wpewebkit.wpeview.WebPageTestHelper.loadHtml;
import static org.wpewebkit.wpeview.WebPageTestHelper.loadUrl;
import static org.wpewebkit.wpeview.WebPageTestHelper.newPage;
import static org.wpewebkit.wpeview.WebPageTestHelper.onMain;
import static org.wpewebkit.wpeview.WebPageTestHelper.servePage;

/** Addresses of a scheme of the app's own, which the app answers, as {@link WebContext#registerUriScheme} tells. */
@RunWith(AndroidJUnit4.class)
public class WebContextUriSchemeTest {
    private static final String SCHEME = "apptest";

    private WebContext context;
    private WebPage page;
    private HttpServer server;
    private final WebPageTestHelper.RecordingClient client = new WebPageTestHelper.RecordingClient();
    private final BlockingQueue<WPEUriSchemeRequest> requests = new LinkedBlockingQueue<>();

    @Before
    public void setUp() throws Exception {
        server = HttpServer.start();
        onMain(() -> {
            context = new WebContext(InstrumentationRegistry.getInstrumentation().getTargetContext(), false, true);
            context.registerUriScheme(SCHEME, requests::add);
        });
        page = newPage(context, client);
    }

    @After
    public void tearDown() {
        onMain(() -> {
            if (!context.isDestroyed())
                context.destroy();
        });
        server.shutdown();
    }

    private static void respond(@NonNull WPEUriSchemeRequest request, @NonNull String html,
                                @NonNull Map<String, String> headers) {
        request.respond(new WPEResourceResponse("text/html; charset=utf-8", 200, headers),
                        html.getBytes(StandardCharsets.UTF_8));
    }

    private WPEUriSchemeRequest waitForRequest() throws InterruptedException {
        WPEUriSchemeRequest request = requests.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertNotNull("The app got no request", request);
        return request;
    }

    /** The page shows the answer, with its headers: here, a content security policy that blocks its script. */
    @Test
    public void testPageShowsTheAnswer() throws Exception {
        String url = SCHEME + "://page/article?id=1";
        onMain(() -> page.loadUrl(url));
        WPEUriSchemeRequest request = waitForRequest();
        assertEquals(url, request.getUrl().toString());
        respond(request,
                "<html><head><title>answered é</title></head>"
                    + "<body><script>document.title = 'script ran'</script></body></html>",
                Collections.singletonMap("Content-Security-Policy", "script-src 'none'"));
        client.waitForFinishedLoad(url);
        assertEquals("\"answered é\"", evaluate(page, "document.title"));
    }

    /** The app may answer later, from another thread, and only its first answer counts. */
    @Test
    public void testAnswerFromAnotherThreadLater() throws Exception {
        String url = SCHEME + "://page/later";
        onMain(() -> page.loadUrl(url));
        WPEUriSchemeRequest request = waitForRequest();
        Thread thread = new Thread(() -> {
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                return;
            }
            respond(request, "<html><head><title>first</title></head></html>", Collections.emptyMap());
            respond(request, "<html><head><title>second</title></head></html>", Collections.emptyMap());
        });
        thread.start();
        client.waitForFinishedLoad(url);
        thread.join();
        assertEquals("\"first\"", evaluate(page, "document.title"));
    }

    /** A web page reaches no address of the scheme, in any of the ways it could ask for one. */
    @Test
    public void testWebPagesCannotReachTheScheme() throws Exception {
        String target = SCHEME + "://page/target";
        HttpResponse redirectResponse = new HttpResponse();
        redirectResponse.setStatusCode(302);
        redirectResponse.setStatusMessage("Found");
        redirectResponse.addHeader("Location", target);
        redirectResponse.setBody("");
        String redirect = server.setResponse("/redirect", redirectResponse);
        String web = servePage(server, "/web",
                               "<html><body><iframe src='" + target + "'></iframe><img src='" + target + "'>"
                                   + "<script>fetch('" + target + "').catch(() => {});</script></body></html>");
        loadUrl(page, client, web);
        onMain(() -> page.evaluateJavascript("location.href = '" + target + "'", null));
        Thread.sleep(1000);
        onMain(() -> page.loadUrl(redirect));
        Thread.sleep(1000);
        assertNull("A web page reached the scheme", requests.poll());
    }

    /**
     * An answer to a request whose load ended, because the page loaded another address, or whose context was destroyed,
     * goes nowhere.
     */
    @Test
    public void testLateAnswers() throws Exception {
        onMain(() -> page.loadUrl(SCHEME + "://page/left"));
        WPEUriSchemeRequest left = waitForRequest();
        // The load that the page left also reports its end, so the test waits for the text of the next page.
        loadHtml(page, client, "<html><body>other</body></html>");
        long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS);
        while (!evaluate(page, "document.body.textContent").equals("\"other\"")) {
            assertTrue("The next page did not load", System.currentTimeMillis() < deadline);
            Thread.sleep(100);
        }
        respond(left, "<html><body>late</body></html>", Collections.emptyMap());
        Thread.sleep(500);
        assertEquals("\"other\"", evaluate(page, "document.body.textContent"));

        onMain(() -> page.loadUrl(SCHEME + "://page/pending"));
        WPEUriSchemeRequest pending = waitForRequest();
        onMain(() -> context.destroy());
        respond(pending, "<html><body>late</body></html>", Collections.emptyMap());
        Thread.sleep(500);
    }

    /** A request that the app could not answer, as its handler threw, fails as a load does. */
    @Test
    public void testHandlerThatThrows() throws Exception {
        onMain(() -> context.registerUriScheme("throwing", request -> {
            throw new IllegalStateException("The handler failed");
        }));
        onMain(() -> page.loadUrl("throwing://page/x"));
        assertNotNull("The page heard of no error", client.errors.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }

    @Test
    public void testSchemesThatMayNotBeRegistered() {
        onMain(() -> {
            for (String scheme :
                 new String[] {"http", "https", "file", "data", "about", "webkit", "Apptest", "1app", ""}) {
                assertThrows(scheme, IllegalArgumentException.class,
                             () -> context.registerUriScheme(scheme, request -> {}));
            }
            assertThrows(IllegalStateException.class, () -> context.registerUriScheme(SCHEME, request -> {}));
        });
    }
}
