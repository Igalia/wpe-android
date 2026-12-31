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
import org.wpewebkit.wpe.httpserver.HttpServer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.IntConsumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.wpewebkit.wpeview.WebPageTestHelper.evaluate;
import static org.wpewebkit.wpeview.WebPageTestHelper.loadUrl;
import static org.wpewebkit.wpeview.WebPageTestHelper.newPage;
import static org.wpewebkit.wpeview.WebPageTestHelper.onMain;
import static org.wpewebkit.wpeview.WebPageTestHelper.onMainGet;
import static org.wpewebkit.wpeview.WebPageTestHelper.servePage;
import static org.wpewebkit.wpeview.WebPageTestHelper.waitFor;
import static org.wpewebkit.wpeview.WebPageTestHelper.waitForResult;

/**
 * How many web processes the app has, which an app with many pages follows to end some before there is none left for
 * the next page.
 */
@RunWith(AndroidJUnit4.class)
public class WebContextWebProcessCountTest {
    // The processes left free, which one that is ending may still hold, and which WebKit may take without a new page.
    private static final int SPARE_PROCESSES = 4;

    private WebContext context;
    private HttpServer httpServer;
    private final List<WebPage> pages = new ArrayList<>();
    private IntConsumer listener;

    @Before
    public void setUp() throws Exception {
        httpServer = HttpServer.start();
        Context appContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        onMain(() -> context = new WebContext(appContext, false, true));
    }

    @After
    public void tearDown() {
        onMain(() -> {
            if (listener != null)
                WebContext.removeWebProcessCountListener(listener);
            for (WebPage page : pages)
                page.destroy();
            context.destroy();
        });
        httpServer.shutdown();
    }

    private void listen(@NonNull IntConsumer newListener) {
        listener = newListener;
        onMain(() -> WebContext.addWebProcessCountListener(newListener));
    }

    private WebPage loadedPage(String url) throws InterruptedException {
        WebPageTestHelper.RecordingClient client = new WebPageTestHelper.RecordingClient();
        WebPage page = newPage(context, client);
        pages.add(page);
        loadUrl(page, client, url);
        return page;
    }

    // Whether the last count that the listener was told is the one the app has now. For waitFor(), which calls it on
    // the main thread, as the listener is.
    private static boolean isUpToDate(@NonNull List<Integer> counts) {
        return !counts.isEmpty() && counts.get(counts.size() - 1) == WebContext.getWebProcessCount();
    }

    @Test
    public void testCountFollowsTheProcessesOfThePages() throws Exception {
        String url = servePage(httpServer, "/page.html", "<p>page</p>");
        List<Integer> counts = new ArrayList<>();
        listen(counts::add);

        WebPage page = loadedPage(url);
        waitFor("The listener was not told of the process", () -> isUpToDate(counts));

        // Processes of earlier tests may end meanwhile, but not within this call.
        int told = onMainGet(() -> {
            int withPage = WebContext.getWebProcessCount();
            page.terminateWebProcess();
            assertEquals("The process counts after the app ended it", withPage - 1, WebContext.getWebProcessCount());
            return counts.size();
        });
        waitFor("The listener was not told that the process ended", () -> counts.size() > told && isUpToDate(counts));
    }

    @Test
    public void testRemovedListenerIsNotCalled() throws Exception {
        String url = servePage(httpServer, "/page.html", "<p>page</p>");
        List<Integer> removedCounts = new ArrayList<>();
        List<Integer> counts = new ArrayList<>();
        IntConsumer removed = removedCounts::add;
        onMain(() -> {
            WebContext.addWebProcessCountListener(removed);
            WebContext.removeWebProcessCountListener(removed);
        });
        listen(counts::add);

        loadedPage(url);
        waitFor("The listener was not called", () -> !counts.isEmpty());
        assertTrue(onMainGet(removedCounts::isEmpty));
    }

    /**
     * An app that ends the process of its oldest page whenever few are left keeps more pages than there are processes:
     * each new page loads, and the first one loads again.
     */
    @Test
    public void testMorePagesThanProcesses() throws Exception {
        String url = servePage(httpServer, "/page.html", "<p>page</p>");
        Deque<WebPage> withProcess = new ArrayDeque<>();
        listen(count -> {
            int limit = WebContext.getMaxWebProcessCount() - SPARE_PROCESSES;
            while (WebContext.getWebProcessCount() > limit && withProcess.size() > 1)
                withProcess.removeFirst().terminateWebProcess();
        });

        for (int i = 0; i < WebContext.getMaxWebProcessCount() + 5; i++) {
            WebPage page = loadedPage(url);
            onMain(() -> withProcess.addLast(page));
            assertEquals("Page " + (i + 1) + " does not run", "\"page\"", evaluate(page, "document.body.textContent"));
        }

        onMain(pages.get(0)::reload);
        assertEquals("\"page\"", waitForResult(pages.get(0), "document.body.textContent", "\"page\""));
    }
}
