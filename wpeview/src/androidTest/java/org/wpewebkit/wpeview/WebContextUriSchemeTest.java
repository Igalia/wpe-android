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
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.wpewebkit.wpeview.WebPageTestHelper.TIMEOUT_SECONDS;
import static org.wpewebkit.wpeview.WebPageTestHelper.evaluate;
import static org.wpewebkit.wpeview.WebPageTestHelper.loadHtml;
import static org.wpewebkit.wpeview.WebPageTestHelper.loadUrl;
import static org.wpewebkit.wpeview.WebPageTestHelper.newPage;
import static org.wpewebkit.wpeview.WebPageTestHelper.onMain;
import static org.wpewebkit.wpeview.WebPageTestHelper.servePage;
import static org.wpewebkit.wpeview.WebPageTestHelper.waitForResult;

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

    /** Each request names the page that asked, for the page and for what it loads, until that page is destroyed. */
    @Test
    public void testRequestsNameTheirPage() throws Exception {
        WebPage other = newPage(context, new WebPageTestHelper.RecordingClient());
        String url = SCHEME + "://page/first";
        onMain(() -> page.loadUrl(url));
        WPEUriSchemeRequest first = waitForRequest();
        respond(first, "<html><body><img src='" + SCHEME + "://page/image'></body></html>", Collections.emptyMap());
        WPEUriSchemeRequest image = waitForRequest();
        assertEquals(SCHEME + "://page/image", image.getUrl().toString());
        onMain(() -> other.loadUrl(SCHEME + "://page/second"));
        WPEUriSchemeRequest second = waitForRequest();
        onMain(() -> {
            assertSame(page, first.getPage());
            assertSame(page, image.getPage());
            assertSame(other, second.getPage());
            other.destroy();
            assertNull(second.getPage());
            assertSame(page, first.getPage());
        });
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
     * A tapped link in a web page reaches no address of the scheme either, in the page or in a new window, while tapped
     * links to web addresses open, so that the test cannot pass because the taps did nothing. The app's scripts run as
     * taps.
     */
    @Test
    public void testTappedLinksCannotReachTheScheme() throws Exception {
        String target = SCHEME + "://page/target";
        String ok = servePage(server, "/ok", "<html><body>ok</body></html>");
        String okWindow = servePage(server, "/ok-window", "<html><body>ok window</body></html>");
        String links = servePage(server, "/links",
                                 "<a id='same' href='" + target + "'>same</a>"
                                     + "<a id='blank' target='_blank' href='" + target + "'>blank</a>"
                                     + "<a id='okWindow' target='_blank' href='" + okWindow + "'>ok window</a>"
                                     + "<a id='ok' href='" + ok + "'>ok</a>");
        WebPageTestHelper.RecordingClient windowClient = new WebPageTestHelper.RecordingClient();
        onMain(() -> page.setChromeClient(new WebPageChromeClient() {
            @Override
            public void onCreateWindow(@NonNull WebPage source, @NonNull WindowRequest request) {
                request.createPage().setClient(windowClient);
            }
        }));
        loadUrl(page, client, links);
        onMain(() -> page.evaluateJavascript("document.getElementById('same').click()", null));
        onMain(() -> page.evaluateJavascript("document.getElementById('blank').click()", null));
        onMain(() -> page.evaluateJavascript("document.getElementById('okWindow').click()", null));
        windowClient.waitForFinishedLoad(okWindow);
        onMain(() -> page.evaluateJavascript("document.getElementById('ok').click()", null));
        client.waitForFinishedLoad(ok);
        // The taps of the controls came after those on the links to the scheme, whose requests would be here by now.
        assertNull("A web page reached the scheme", requests.poll());
    }

    /** A page of the scheme gets the status of an answer, with its usual reason phrase. */
    @Test
    public void testAnswerStatus() throws Exception {
        String url = SCHEME + "://page/fetching";
        onMain(() -> page.loadUrl(url));
        respond(waitForRequest(), "<html><body></body></html>", Collections.emptyMap());
        client.waitForFinishedLoad(url);
        String fetch =
            "fetch('" + SCHEME + "://page/missing')"
            + ".then(r => document.title = r.status + ' ' + r.statusText, e => document.title = 'failed: ' + e)";
        onMain(() -> page.evaluateJavascript(fetch, null));
        waitForRequest().respond(new WPEResourceResponse("text/plain", 404, Collections.emptyMap()), new byte[0]);
        assertEquals("\"404 Not Found\"", waitForResult(page, "document.title", "\"404 Not Found\""));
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
