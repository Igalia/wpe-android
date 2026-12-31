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

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Process;
import android.os.SystemClock;
import android.view.MotionEvent;

import androidx.annotation.NonNull;
import androidx.test.platform.app.InstrumentationRegistry;

import org.wpewebkit.wpe.httpserver.HttpResponse;
import org.wpewebkit.wpe.httpserver.HttpServer;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Runs pages on the main thread for the tests of {@link WebPage}, and waits for what they report. */
final class WebPageTestHelper {
    static final long TIMEOUT_SECONDS = 30;

    private WebPageTestHelper() {}

    /** Runs the task on the main thread, and throws here what it throws there. */
    static void onMain(Runnable task) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            try {
                task.run();
            } catch (Throwable throwable) {
                failure.set(throwable);
            }
        });
        if (failure.get() instanceof RuntimeException)
            throw (RuntimeException)failure.get();
        if (failure.get() instanceof Error)
            throw (Error)failure.get();
    }

    static <T> T onMainGet(Supplier<T> task) {
        AtomicReference<T> result = new AtomicReference<>();
        onMain(() -> result.set(task.get()));
        return result.get();
    }

    /** A page client that keeps the addresses of the loads that finished and the errors of those that failed. */
    static class RecordingClient extends WebPageClient {
        final BlockingQueue<String> finishedUrls = new LinkedBlockingQueue<>();
        final BlockingQueue<WPEResourceError> errors = new LinkedBlockingQueue<>();

        @Override
        public void onPageFinished(@NonNull WebPage page, @NonNull String url) {
            finishedUrls.add(url);
        }

        @Override
        public void onReceivedError(@NonNull WebPage page, @NonNull WPEResourceRequest request,
                                    @NonNull WPEResourceError error) {
            errors.add(error);
        }

        String waitForFinishedLoad() throws InterruptedException {
            String url = finishedUrls.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertNotNull("The page did not finish loading", url);
            return url;
        }

        /** Waits until the load of the address finished, past the ends of other loads. */
        void waitForFinishedLoad(@NonNull String url) throws InterruptedException {
            String finished;
            do {
                finished = waitForFinishedLoad();
            } while (!finished.equals(url));
        }

        WPEResourceError waitForError() throws InterruptedException {
            WPEResourceError error = errors.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertNotNull("The load did not fail", error);
            return error;
        }
    }

    /** Makes a page with a recording client. */
    static WebPage newPage(@NonNull WebContext context, @NonNull RecordingClient client) {
        return onMainGet(() -> {
            WebPage page = new WebPage(context);
            page.setClient(client);
            return page;
        });
    }

    static void loadHtml(@NonNull WebPage page, @NonNull RecordingClient client, @NonNull String html)
        throws InterruptedException {
        client.finishedUrls.clear();
        onMain(() -> page.loadHtml(html, null));
        client.waitForFinishedLoad();
    }

    static String evaluate(@NonNull WebPage page, @NonNull String script) throws InterruptedException {
        BlockingQueue<String> result = new LinkedBlockingQueue<>();
        onMain(() -> page.evaluateJavascript(script, result::add));
        String value = result.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertNotNull("The script gave no result: " + script, value);
        return value;
    }

    /**
     * Runs the script until it gives the expected result, for state that WebKit updates later, and returns the last.
     */
    static String waitForResult(@NonNull WebPage page, @NonNull String script, @NonNull String expected)
        throws InterruptedException {
        String result = null;
        for (int i = 0; i < 100; i++) {
            result = evaluate(page, script);
            if (expected.equals(result))
                break;
            Thread.sleep(100);
        }
        return result;
    }

    /** Like {@link WebViewActivityScenarioHelper#assertMediaResult}, for a page with its media timeline. */
    static void assertMediaResult(@NonNull WebPage page, @NonNull String script, @NonNull String expected)
        throws InterruptedException {
        String result = waitForResult(page, script, expected);
        if (!expected.equals(result))
            fail(script + " gave " + result + " instead of " + expected +
                 ", media: " + evaluate(page, WebViewActivityScenarioHelper.MEDIA_TIMELINE_RESULT));
    }

    /** Takes a snapshot with the given call, and returns its bitmap, or null. */
    static Bitmap snapshot(@NonNull Consumer<WebPage.SnapshotCallback> capture) throws InterruptedException {
        BlockingQueue<AtomicReference<Bitmap>> result = new LinkedBlockingQueue<>();
        onMain(() -> capture.accept(bitmap -> result.add(new AtomicReference<>(bitmap))));
        AtomicReference<Bitmap> bitmap = result.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertNotNull("The snapshot did not end", bitmap);
        return bitmap.get();
    }

    static void waitFor(@NonNull String message, @NonNull BooleanSupplier condition) throws InterruptedException {
        long deadline = SystemClock.uptimeMillis() + TIMEOUT_SECONDS * 1000;
        while (!onMainGet(condition::getAsBoolean)) {
            assertTrue(message, SystemClock.uptimeMillis() < deadline);
            Thread.sleep(50);
        }
    }

    /** Taps the middle of the view, which gives the page the user activation that beforeunload needs. */
    static void tap(@NonNull WebView view) {
        int[] location = new int[2];
        int[] size = new int[2];
        onMain(() -> {
            view.getLocationOnScreen(location);
            size[0] = view.getWidth();
            size[1] = view.getHeight();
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

    /** Sends the signal to the web processes of the app, one of which runs the page of the test. */
    static void signalWebProcesses(int signal) {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        int found = 0;
        for (ActivityManager.RunningAppProcessInfo process :
             context.getSystemService(ActivityManager.class).getRunningAppProcesses()) {
            if (process.processName.contains(":WPEWebProcess")) {
                Process.sendSignal(process.pid, signal);
                found++;
            }
        }
        assertNotEquals("No web process", 0, found);
    }

    /** Ends the web processes of the app, as Android ends them to free memory. */
    static void killWebProcesses() { signalWebProcesses(Process.SIGNAL_KILL); }

    /** Serves the HTML at the path, and returns its address. */
    static String servePage(@NonNull HttpServer server, @NonNull String path, @NonNull String html) {
        HttpResponse response = new HttpResponse();
        response.setStatusCode(200);
        response.setStatusMessage("OK");
        response.addHeader("Content-Type", "text/html; charset=utf-8");
        response.setBody(html);
        return server.setResponse(path, response);
    }

    /** Loads the address and waits until it finished loading. WebKit adds Back/Forward items for such loads. */
    static void loadUrl(@NonNull WebPage page, @NonNull RecordingClient client, @NonNull String url)
        throws InterruptedException {
        client.finishedUrls.clear();
        onMain(() -> page.loadUrl(url));
        client.waitForFinishedLoad(url);
    }

    /** A local port where nothing listens, so that connections to it are refused. */
    static int closedPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
