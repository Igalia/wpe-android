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

import android.view.ViewGroup;

import androidx.annotation.NonNull;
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
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * WebSettings.setUseWideViewPort: with it on, a page is laid out at the width that its viewport meta tag asks for, at
 * that of a desktop page without one, and at that of the view when it asks for the width of the device; with it off,
 * the default, every page is laid out at the width of the view.
 */
@RunWith(AndroidJUnit4.class)
public class WebViewViewportTest {
    private static final long TIMEOUT_SECONDS = 30;
    private static final String LAYOUT_WIDTH = "document.documentElement.clientWidth";
    private static final String VIEW_WIDTH = "innerWidth * visualViewport.scale";

    @Rule
    public ActivityScenarioRule<WebViewTestActivity> webViewActivityTestRule =
        new ActivityScenarioRule<>(WebViewTestActivity.class);

    private HttpServer httpServer;
    private WebView webView;
    private final BlockingQueue<String> finishedUrls = new LinkedBlockingQueue<>();

    @Before
    public void setUp() throws Exception {
        httpServer = HttpServer.start();
        webViewActivityTestRule.getScenario().onActivity(activity -> {
            webView = activity.getWebView();
            listen(webView);
        });
    }

    @After
    public void tearDown() {
        onWebView(view -> {
            if (view.getInternalWebKitWebView() != null)
                view.destroy();
        });
        if (httpServer != null)
            httpServer.shutdown();
    }

    private void listen(WebView view) {
        view.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(@NonNull WebView view, @NonNull String url) {
                finishedUrls.add(url);
            }
        });
    }

    private String setPage(String path, String viewport) {
        HttpResponse response = new HttpResponse();
        response.setStatusCode(200);
        response.setStatusMessage("OK");
        response.addHeader("Content-Type", "text/html; charset=utf-8");
        String meta = viewport != null ? "<meta name='viewport' content='" + viewport + "'>" : "";
        response.setBody(meta + "<p>A page</p>");
        return httpServer.setResponse(path, response);
    }

    private void onWebView(Consumer<WebView> action) {
        webViewActivityTestRule.getScenario().onActivity(activity -> action.accept(webView));
    }

    private void loadAndWait(String url) throws InterruptedException {
        onWebView(view -> view.loadUrl(url));
        String finished;
        do {
            finished = finishedUrls.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertNotNull("The page did not finish loading: " + url, finished);
        } while (!finished.equals(url));
    }

    private double evaluate(String script) throws InterruptedException {
        BlockingQueue<String> results = new LinkedBlockingQueue<>();
        onWebView(view -> view.evaluateJavascript(script, results::add));
        String result = results.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertNotNull("No result for " + script, result);
        return Double.parseDouble(result);
    }

    // A change of the setting reaches the web process a moment after the WebView makes it.
    private void waitForLayoutWidth(double expected, String page) throws InterruptedException {
        double width = 0;
        for (int i = 0; i < 100; i++) {
            width = evaluate(LAYOUT_WIDTH);
            if (Math.abs(width - expected) < 1)
                return;
            Thread.sleep(100);
        }
        fail(page + " is laid out at " + width + " pixels, not " + expected);
    }

    @Test
    public void testViewportIsIgnoredByDefault() throws Exception {
        AtomicBoolean useWideViewPort = new AtomicBoolean(true);
        onWebView(view -> useWideViewPort.set(view.getSettings().getUseWideViewPort()));
        assertFalse(useWideViewPort.get());

        loadAndWait(setPage("/fixed.html", "width=850"));
        double viewWidth = evaluate(VIEW_WIDTH);
        waitForLayoutWidth(viewWidth, "A page that asks for 850 pixels");
        loadAndWait(setPage("/none.html", null));
        waitForLayoutWidth(viewWidth, "A page without a viewport meta tag");
    }

    @Test
    public void testWideViewPortHonorsTheViewport() throws Exception {
        loadAndWait(setPage("/device.html", "width=device-width, initial-scale=1"));
        double viewWidth = evaluate(VIEW_WIDTH);

        onWebView(view -> view.getSettings().setUseWideViewPort(true));
        AtomicBoolean useWideViewPort = new AtomicBoolean();
        onWebView(view -> useWideViewPort.set(view.getSettings().getUseWideViewPort()));
        assertTrue(useWideViewPort.get());
        waitForLayoutWidth(viewWidth, "A page that asks for the width of the device");

        loadAndWait(setPage("/fixed.html", "width=850"));
        waitForLayoutWidth(850, "A page that asks for 850 pixels");
        // A page without a tag after one with it gets the width of a desktop page, not that of the last page.
        loadAndWait(setPage("/none.html", null));
        waitForLayoutWidth(980, "A page without a viewport meta tag");

        // Off again, the page that is loaded goes back to the width of the view.
        onWebView(view -> view.getSettings().setUseWideViewPort(false));
        waitForLayoutWidth(viewWidth, "A page without a viewport meta tag, with the setting off again,");
    }

    // As an app sets up a new WebView: the setting is on before the first page, whose web page is made with it.
    @Test
    public void testWideViewPortOfANewWebView() throws Exception {
        webViewActivityTestRule.getScenario().onActivity(activity -> {
            ViewGroup parent = (ViewGroup)webView.getParent();
            WebView newView = new WebView(activity);
            newView.getSettings().setUseWideViewPort(true);
            newView.setLayoutParams(webView.getLayoutParams());
            listen(newView);
            parent.removeView(webView);
            webView.destroy();
            webView = newView;
            parent.addView(newView);
        });

        loadAndWait(setPage("/fixed.html", "width=850"));
        waitForLayoutWidth(850, "The first page of a new WebView, which asks for 850 pixels,");
        loadAndWait(setPage("/device.html", "width=device-width, initial-scale=1"));
        waitForLayoutWidth(evaluate(VIEW_WIDTH), "A page that asks for the width of the device");
    }
}
