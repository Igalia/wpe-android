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

import android.net.Uri;

import androidx.annotation.NonNull;

/**
 * A page's request for something that needs the user's consent, such as the location of the device, given to
 * {@link WebPageChromeClient#onPermissionRequest} or {@link WebChromeClient#onPermissionRequest}. As with
 * android.webkit.PermissionRequest, the app grants or denies it once, now or later, from any thread: the answer
 * reaches the page on the main thread, and only the first one counts. Until then the page waits, as a call to
 * {@code navigator.geolocation.getCurrentPosition()} does.
 *
 * <p>WPEView remembers no answer: the app keeps those it wants to keep, for example per origin, and answers the next
 * requests from them. WebKit keeps the answer for the rest of the document that asked, so a refused page asks again
 * only once it loads again.
 *
 * <p>A call to {@code navigator.mediaDevices.getUserMedia()} asks for its camera and its microphone in one request,
 * which lists both, and which WebKit grants or denies as a whole. WebKit asks only when the device has what the call
 * wants: a page that wants a camera on a device without one fails before any request. Screen capture, with
 * {@code getDisplayMedia()}, is not offered to pages, as Android has none for WebKit.
 *
 * <p>The request is for the origin of the page the user sees, its main document. A frame of another site can only ask
 * when the page lets it, with an {@code allow} attribute such as {@code allow="geolocation"}. A page whose address is
 * not http or https, such as about:blank or a data: address, is refused without asking the app.
 *
 * <p>A request ends without an answer when the document that asked goes away: when the page loads another document,
 * or when its web process ends. The page is refused, and {@link WebPageChromeClient#onPermissionRequestCanceled} tells
 * the app to take its question down. Destroying the page refuses its requests too: the chrome client of a
 * {@link WebView} that made the page, and goes on, hears that they are gone, as when the view lets go of the page
 * otherwise, and other clients hear nothing. Answers to a request that ended do nothing. A request of a frame that
 * loads another document, or is removed, stays until it is answered, and its answer goes nowhere, as WebKit does not
 * tell of it.
 */
public abstract class WPEPermissionRequest {
    /**
     * The location of the device, for {@code navigator.geolocation}. The positions come from the
     * {@link WPELocationSource} of the {@link WebContext}, which by default needs the app to hold Android's
     * {@code ACCESS_COARSE_LOCATION} or {@code ACCESS_FINE_LOCATION} permission.
     */
    public static final String RESOURCE_LOCATION = "org.wpewebkit.resource.LOCATION";

    /**
     * Showing notifications, for {@code Notification.requestPermission()}, which a page may call only with a user
     * gesture, from its main document or a frame of the same origin. WebKit asks the app every time, also for a site it
     * answered before, so the app answers from what it keeps. A page that keeps no data, such as one of a
     * {@link WebContext} made with {@code ephemeralSession}, is refused before the app hears of it.
     *
     * <p>Unlike the other kinds, the answer lasts for the web process of the page rather than for its document, until
     * the process ends: also the refusal that a request gets when it ends without an answer. The answers that a web
     * process starts with, which {@code Notification.permission} reads before a page asks, come from
     * {@link WebContext#setNotificationPermissions}. The notifications themselves come to
     * {@link WebPageChromeClient#onShowNotification}.
     */
    public static final String RESOURCE_NOTIFICATIONS = "org.wpewebkit.resource.NOTIFICATIONS";

    /**
     * A camera, for {@code navigator.mediaDevices.getUserMedia()}. The app grants it only once it holds Android's
     * {@code CAMERA} permission, as {@link #getAndroidPermissions()} says: WPEView refuses the grant otherwise.
     */
    public static final String RESOURCE_VIDEO_CAPTURE = "org.wpewebkit.resource.VIDEO_CAPTURE";

    /**
     * A microphone, for {@code navigator.mediaDevices.getUserMedia()}. The app grants it only once it holds Android's
     * {@code RECORD_AUDIO} permission, as {@link #getAndroidPermissions()} says: WPEView refuses the grant otherwise.
     */
    public static final String RESOURCE_AUDIO_CAPTURE = "org.wpewebkit.resource.AUDIO_CAPTURE";

    // Only WPEView makes requests.
    WPEPermissionRequest() {}

    /** The origin of the page that asks, its scheme, host and port, such as {@code https://example.com}. */
    public abstract @NonNull Uri getOrigin();

    /** What the page asks for, as {@code RESOURCE_*} constants, all of which the request grants or denies together. */
    public abstract @NonNull String[] getResources();

    /**
     * The Android permissions that the app must hold to grant the request, such as {@code android.permission.CAMERA}
     * for {@link #RESOURCE_VIDEO_CAPTURE}, so that it can ask for them first. WPEView refuses a grant while the app
     * lacks one of them, as the camera or the microphone would not open, and the page then gets NotAllowedError. The
     * location needs none here: the location source of the {@link WebContext} tells the page itself when it cannot
     * give a position. Nor do notifications, which the app shows itself.
     */
    public abstract @NonNull String[] getAndroidPermissions();

    /**
     * Grants everything the request asks for. While the app lacks one of {@link #getAndroidPermissions()}, WPEView
     * refuses instead, and WebKit keeps that refusal for the rest of the document.
     */
    public abstract void grant();

    /**
     * Grants the request if {@code resources} has everything it asks for, as android.webkit.PermissionRequest does, and
     * denies it otherwise: WebKit grants or denies a request as a whole.
     */
    public abstract void grant(@NonNull String[] resources);

    /** Denies the request. */
    public abstract void deny();
}
