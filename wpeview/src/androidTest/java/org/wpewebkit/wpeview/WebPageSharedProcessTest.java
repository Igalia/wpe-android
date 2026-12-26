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

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wpewebkit.wpe.httpserver.HttpResponse;
import org.wpewebkit.wpe.httpserver.HttpServer;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.wpewebkit.wpeview.WebPageTestHelper.evaluate;
import static org.wpewebkit.wpeview.WebPageTestHelper.loadUrl;
import static org.wpewebkit.wpeview.WebPageTestHelper.newPage;
import static org.wpewebkit.wpeview.WebPageTestHelper.onMain;
import static org.wpewebkit.wpeview.WebPageTestHelper.onMainGet;
import static org.wpewebkit.wpeview.WebPageTestHelper.servePage;
import static org.wpewebkit.wpeview.WebPageTestHelper.waitFor;

/** Which pages share a web process, and so end together once the app ends it. */
@RunWith(AndroidJUnit4.class)
public class WebPageSharedProcessTest {
    // Counts the ends of the web process of its page.
    private static class Client extends WebPageTestHelper.RecordingClient {
        int processEnds;

        @Override
        public void onWebProcessTerminated(@NonNull WebPage page, int reason) {
            processEnds++;
        }
    }

    private WebContext context;
    private HttpServer httpServer;
    private final List<WebPage> pages = new ArrayList<>();

    @Before
    public void setUp() throws Exception {
        httpServer = HttpServer.start();
        Context appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        onMain(() -> context = new WebContext(appContext, false, true));
    }

    @After
    public void tearDown() {
        onMain(() -> {
            for (WebPage page : pages)
                page.destroy();
            context.destroy();
        });
        httpServer.shutdown();
    }

    private WebPage page(@NonNull Client client) {
        WebPage page = newPage(context, client);
        pages.add(page);
        return page;
    }

    private WebPage openWindow(@NonNull WebPage opener) throws InterruptedException {
        assertEquals("true", evaluate(opener, "window.open('about:blank') !== null"));
        return pages.get(pages.size() - 1);
    }

    // The same page on another site, as each loopback address is one of its own.
    private static String onSite(@NonNull String url, int site) {
        return url.replace("://localhost:", "://127.0.0." + site + ":");
    }

    // Both pages must agree, as neither is loading.
    private static boolean share(@NonNull WebPage page, @NonNull WebPage other) {
        return onMainGet(() -> {
            assertEquals(page.sharesWebProcess(other), other.sharesWebProcess(page));
            return page.sharesWebProcess(other);
        });
    }

    @Test
    public void testWindowSharesTheProcessOfItsOpener() throws Exception {
        Client client = new Client();
        Client otherClient = new Client();
        WebPage opener = page(client);
        WebPage other = page(otherClient);
        assertFalse("Pages that loaded nothing share a process", share(opener, other));

        String url = servePage(httpServer, "/page.html", "<p>page</p>");
        loadUrl(opener, client, url);
        loadUrl(other, otherClient, url);
        onMain(() -> opener.setChromeClient(new WebPageChromeClient() {
            @Override
            public void onCreateWindow(@NonNull WebPage source, @NonNull WindowRequest request) {
                pages.add(request.createPage());
            }
        }));
        WebPage window = openWindow(opener);
        assertTrue("The window does not share the process of its opener", share(opener, window));
        assertFalse("Another page shares the process", share(opener, other));

        WebPage destroyed = openWindow(opener);
        assertTrue(share(opener, destroyed));
        onMain(destroyed::destroy);
        assertFalse("A destroyed page shares a process", share(opener, destroyed));

        onMain(window::terminateWebProcess);
        waitFor("The opener did not end with its window", () -> client.processEnds == 1);
        assertFalse("Pages without a process share one", share(opener, window));
    }

    /**
     * WebKit loads a page in the process of another one that left a page of the same site. When that one goes back to
     * its page, both are in the process, though neither opened the other, already while the load waits for the server.
     */
    @Test
    public void testPageThatGoesBackSharesTheProcessOfAnotherPageOfItsSite() throws Exception {
        Client client = new Client();
        Client otherClient = new Client();
        WebPage page = page(client);
        WebPage other = page(otherClient);
        String url = servePage(httpServer, "/page.html", "<p>page</p>");
        String otherSite = onSite(url, 2);
        loadUrl(page, client, url);
        loadUrl(page, client, onSite(url, 1));
        loadUrl(other, otherClient, otherSite);
        assertFalse("Pages of two sites share a process", share(page, other));

        CountDownLatch answer = new CountDownLatch(1);
        HttpResponse held = new HttpResponse();
        held.setStatusCode(200);
        held.setStatusMessage("OK");
        held.addHeader("Content-Type", "text/html");
        held.setBody("<p>page</p>");
        held.holdUntil(answer);
        String heldUrl = httpServer.setResponse("/held.html", held);
        try {
            onMain(() -> other.loadUrl(heldUrl));
            // By then the load has its process.
            waitFor("The load did not start", () -> httpServer.getLastRequest("/held.html") != null);
            onMain(page::goBack);
            waitFor("The load does not share the process of the page", () -> page.sharesWebProcess(other));
            // The process of the other page is still that of the page it shows.
            assertFalse(onMainGet(() -> other.sharesWebProcess(page)));
            assertEquals("The load committed", "\"" + otherSite + "\"", evaluate(other, "location.href"));
        } finally {
            answer.countDown();
        }
        otherClient.waitForFinishedLoad(heldUrl);
        assertTrue("The pages do not share a process", share(page, other));

        onMain(page::terminateWebProcess);
        waitFor("The other page did not end too", () -> client.processEnds == 1 && otherClient.processEnds == 1);
        assertFalse("Pages without a process share one", share(page, other));
    }
}
