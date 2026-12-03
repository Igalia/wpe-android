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

package org.wpewebkit.wpe;

import android.content.Context;
import android.os.Looper;

import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * WebKitWebContext is an owning JNI proxy for a native WebKitWebContext instance.
 */
public final class WebKitWebContext {
    public interface Client {
        @Nullable
        WebKitWebView createWebKitWebViewForAutomation();

        /** Called once the automation session has ended. Its pages stay open. */
        default void onAutomationSessionEnded() {}
    }

    /**
     * Hears when WebKit wants the location of the device for the pages of the context, on the main thread, and gives
     * it with {@link #updateGeolocationPosition} or {@link #geolocationFailed}, later.
     */
    public interface GeolocationListener {
        void onGeolocationStart(boolean highAccuracy);
        void onGeolocationStop();
        void onGeolocationHighAccuracyChanged(boolean highAccuracy);
    }

    /** Answers the requests for the addresses of a scheme that the app registered, on the main thread. */
    public interface UriSchemeHandler {
        void onRequest(@NonNull UriSchemeRequest request);
    }

    /**
     * A request for an address of a scheme that the app answers, which holds WebKit's request until its answer, or
     * until the context is destroyed.
     */
    public static final class UriSchemeRequest {
        private final AtomicLong requestPtr;
        private final String uri;
        private final long webViewPtr;
        // Those of the context that wait for their answer, on the main thread.
        private final Set<UriSchemeRequest> pending;

        UriSchemeRequest(long requestPtr, @NonNull String uri, long webViewPtr,
                         @NonNull Set<UriSchemeRequest> pending) {
            this.requestPtr = new AtomicLong(requestPtr);
            this.uri = uri;
            this.webViewPtr = webViewPtr;
            this.pending = pending;
            pending.add(this);
        }

        public @NonNull String getUri() { return uri; }

        /**
         * The web view that asked, as {@link WebKitWebView#getNativePtr()} gives it when the request arrives, or 0 if
         * WebKit names none, or it was already destroyed.
         */
        public long getWebViewPtr() { return webViewPtr; }

        /** Answers on the main thread, from any thread. The first answer to get there counts. */
        public void respond(@NonNull String mimeType, int statusCode, @NonNull String[] headerNames,
                            @NonNull String[] headerValues, @NonNull byte[] body) {
            MainLooperDispatcher.post(() -> {
                long ptr = take();
                if (ptr != 0)
                    nativeRespondToUriSchemeRequest(ptr, mimeType, statusCode, headerNames, headerValues, body);
            });
        }

        // The load fails, unless the request was answered: as cancelled once the context goes, as a failed load
        // otherwise. On the main thread.
        void fail(boolean cancelled) {
            long ptr = take();
            if (ptr != 0)
                nativeFailUriSchemeRequest(ptr, cancelled);
        }

        private long take() {
            pending.remove(this);
            return requestPtr.getAndSet(0);
        }
    }

    private long mNativePtr = 0;
    public long getNativePtr() { return mNativePtr; }
    private final HashMap<String, UriSchemeHandler> uriSchemeHandlers = new HashMap<>();
    private final Set<UriSchemeRequest> pendingRequests = new HashSet<>();
    private @Nullable Client client;
    private @Nullable GeolocationListener geolocationListener;

    public WebKitWebContext(boolean automationMode) {
        Context applicationContext = WPERuntime.getInstance().getApplicationContext();
        if (applicationContext == null)
            throw new IllegalStateException(
                "WPERuntime.initialize() must be called before creating a WebKitWebContext");
        mNativePtr = nativeInit(automationMode);
        PreferredLanguages.add(applicationContext, this);
    }

    public void destroy() {
        for (UriSchemeRequest request : new ArrayList<>(pendingRequests))
            request.fail(true);
        if (mNativePtr != 0) {
            PreferredLanguages.remove(this);
            nativeDestroy(mNativePtr);
            mNativePtr = 0;
        }
    }

    public boolean isAutomationMode() { return nativeIsAutomationMode(mNativePtr); }
    public void setClient(@Nullable Client client) { this.client = client; }

    @Keep
    private long createWebKitWebViewForAutomation() {
        Client currentClient = client;
        if (currentClient == null)
            return 0;

        if (Looper.myLooper() == Looper.getMainLooper()) {
            WebKitWebView webView = currentClient.createWebKitWebViewForAutomation();
            return webView != null ? webView.getWebKitWebViewPtr() : 0;
        }

        CountDownLatch latch = new CountDownLatch(1);
        AtomicLong webViewPtr = new AtomicLong(0);
        MainLooperDispatcher.post(() -> {
            WebKitWebView webView = currentClient.createWebKitWebViewForAutomation();
            webViewPtr.set(webView != null ? webView.getWebKitWebViewPtr() : 0);
            latch.countDown();
        });

        try {
            latch.await();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return 0;
        }

        return webViewPtr.get();
    }

    @Keep
    private void onAutomationSessionWillClose() {
        // WebKit is still ending the session, which a page closed now would reenter: the client hears of it after.
        // That is before a next session can open a window, so the client may close all of its windows: the inspector
        // takes one automation connection at a time, and WebDriver waits 100 ms before it connects for a session.
        MainLooperDispatcher.postLater(() -> {
            Client currentClient = client;
            if (currentClient != null && mNativePtr != 0)
                currentClient.onAutomationSessionEnded();
        });
    }

    public long getWebKitWebContextPtr() { return nativeGetWebKitWebContextPtr(mNativePtr); }

    /**
     * Sets who gives the pages the location of the device. Without one, WebKit's start fails, as it would look for a
     * location service of desktop systems.
     */
    public void setGeolocationListener(@Nullable GeolocationListener listener) { geolocationListener = listener; }

    // WebKit asks on the main thread, where its main loop runs, and the listener starts the source right away.
    @Keep
    private void onGeolocationStart(boolean highAccuracy) {
        GeolocationListener listener = geolocationListener;
        if (listener != null)
            listener.onGeolocationStart(highAccuracy);
        else
            geolocationFailed("No location source");
    }

    @Keep
    private void onGeolocationStop() {
        GeolocationListener listener = geolocationListener;
        if (listener != null)
            listener.onGeolocationStop();
    }

    @Keep
    private void onGeolocationHighAccuracyChanged(boolean highAccuracy) {
        GeolocationListener listener = geolocationListener;
        if (listener != null)
            listener.onGeolocationHighAccuracyChanged(highAccuracy);
    }

    /**
     * Gives the pages that wait for the location a new position. The values that a position does not have are NaN, and
     * a time of 0, in seconds since the epoch, is the current one.
     */
    public void updateGeolocationPosition(double latitude, double longitude, double accuracy, double altitude,
                                          double altitudeAccuracy, double heading, double speed, long timeSeconds) {
        if (mNativePtr != 0)
            nativeUpdateGeolocationPosition(mNativePtr, latitude, longitude, accuracy, altitude, altitudeAccuracy,
                                            heading, speed, timeSeconds);
    }

    /** Tells the pages that wait for the location that there is none, which they get as POSITION_UNAVAILABLE. */
    public void geolocationFailed(@NonNull String message) {
        if (mNativePtr != 0)
            nativeGeolocationFailed(mNativePtr, message);
    }

    /**
     * Sets the languages pages get, most preferred first, as BCP 47 tags: {@code navigator.languages} and the
     * {@code Accept-Language} header. WebKit keeps them for the whole process, so they apply to every web context,
     * but only the running processes of this one hear of them; {@link PreferredLanguages} calls this on every web
     * context for that reason.
     */
    void setPreferredLanguages(@NonNull String[] languages) {
        if (mNativePtr != 0)
            nativeSetPreferredLanguages(mNativePtr, languages);
    }

    /**
     * Sets the origins whose pages may show notifications, and those that may not, as {@code scheme://host:port}
     * addresses, which each web process that starts from now on takes. The running ones keep what they had.
     */
    public void setNotificationPermissions(@NonNull String[] allowed, @NonNull String[] denied) {
        if (mNativePtr != 0)
            nativeSetNotificationPermissions(mNativePtr, allowed, denied);
    }

    // The schemes that WebKit answers itself, among them the special ones, which it refuses to register.
    private static final Set<String> WEBKIT_SCHEMES = Set.of("about", "blob", "data", "file", "ftp", "http", "https",
                                                             "javascript", "resource", "webkit", "ws", "wss");
    private static final Pattern SCHEME = Pattern.compile("[a-z][a-z0-9+.-]*");

    /**
     * @throws IllegalArgumentException if the scheme is not one in lowercase, or is one that WebKit answers itself.
     */
    public static void checkUriScheme(@NonNull String scheme) {
        if (!SCHEME.matcher(scheme).matches() || WEBKIT_SCHEMES.contains(scheme))
            throw new IllegalArgumentException("Not a scheme that the app may answer: " + scheme);
    }

    /**
     * Has the handler answer the addresses of the scheme, which WebKit registers once per context, as display
     * isolated: only pages of the scheme may open its addresses.
     *
     * @throws IllegalArgumentException as {@link #checkUriScheme} does.
     */
    public void registerUriScheme(@NonNull String scheme, @NonNull UriSchemeHandler handler) {
        checkUriScheme(scheme);
        if (mNativePtr != 0 && uriSchemeHandlers.putIfAbsent(scheme, handler) == null)
            nativeRegisterUriScheme(mNativePtr, scheme);
    }

    // The request is the handler's to answer. One that it leaves unanswered as it throws fails, before the exception
    // goes on.
    @Keep
    private void onUriSchemeRequest(long requestPtr, @NonNull String scheme, @NonNull String uri, long webViewPtr) {
        UriSchemeRequest request = new UriSchemeRequest(requestPtr, uri, webViewPtr, pendingRequests);
        UriSchemeHandler handler = uriSchemeHandlers.get(scheme);
        if (handler == null) {
            request.fail(false);
            return;
        }
        try {
            handler.onRequest(request);
        } catch (RuntimeException | Error throwable) {
            request.fail(false);
            throw throwable;
        }
    }

    private native long nativeInit(boolean automationMode);
    private native void nativeDestroy(long nativePtr);
    private native boolean nativeIsAutomationMode(long nativePtr);
    private native long nativeGetWebKitWebContextPtr(long nativePtr);
    private native void nativeSetPreferredLanguages(long nativePtr, String[] languages);
    private native void nativeUpdateGeolocationPosition(long nativePtr, double latitude, double longitude,
                                                        double accuracy, double altitude, double altitudeAccuracy,
                                                        double heading, double speed, long timeSeconds);
    private native void nativeGeolocationFailed(long nativePtr, String message);
    private native void nativeSetNotificationPermissions(long nativePtr, String[] allowed, String[] denied);
    private native void nativeRegisterUriScheme(long nativePtr, String scheme);
    // Not private, as UriSchemeRequest calls them.
    static native void nativeRespondToUriSchemeRequest(long requestPtr, String mimeType, int statusCode,
                                                       String[] headerNames, String[] headerValues, byte[] body);
    static native void nativeFailUriSchemeRequest(long requestPtr, boolean cancelled);
}
