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
import androidx.annotation.Nullable;

import org.wpewebkit.wpe.WebKitWebContext;

import java.util.Map;
import java.util.Objects;

/**
 * A request for an address of a scheme of the app's own, which the {@link WebContext.UriSchemeHandler} of the scheme
 * gets, as {@link WebContext#registerUriScheme} tells.
 *
 * <p>The app answers each request once, with {@link #respond}, at once or later, from any thread: the answer reaches
 * the page on the main thread, and only the first answer to get there counts. Until then, the page loads the address.
 * A request whose load ended first, because the page stopped, loaded another address or was destroyed, takes its
 * answer and drops it. A request that the app never answers keeps its page loading, and stays in memory until the
 * context is destroyed, which ends it.
 */
public final class WPEUriSchemeRequest {
    private final WebKitWebContext.UriSchemeRequest request;
    private final Uri url;
    private final @Nullable WebPage page;

    // Only WPEView makes requests.
    WPEUriSchemeRequest(@NonNull WebKitWebContext.UriSchemeRequest request, @Nullable WebPage page) {
        this.request = request;
        this.url = Uri.parse(request.getUri());
        this.page = page;
    }

    /** The address that the page asked for. */
    @NonNull
    public Uri getUrl() {
        return url;
    }

    /**
     * The page that asked for the address, such as the one of a {@link WebView}, or null once it is destroyed, or if
     * WebKit names none of the pages of the context. Call it on the main thread.
     */
    @Nullable
    public WebPage getPage() {
        return page != null && !page.isDestroyed() ? page : null;
    }

    /**
     * Answers the request with {@code body}, as {@code response} describes it: its MIME type, which may name a
     * charset, as in {@code "text/html; charset=utf-8"}, its status code, and its headers, such as a
     * {@code Content-Security-Policy}. WPEView reads the response and the body here, so changing them later changes
     * nothing. Does nothing once the request has an answer.
     *
     * @throws IllegalArgumentException if the status code is not in the ranges [100, 299] or [400, 599].
     */
    public void respond(@NonNull WPEResourceResponse response, @NonNull byte[] body) {
        int statusCode = response.getStatusCode();
        if (statusCode < 100 || (statusCode >= 300 && statusCode < 400) || statusCode >= 600)
            throw new IllegalArgumentException("Not a status code that an answer may have: " + statusCode);
        Map<String, String> headers = response.getResponseHeaders();
        String[] names = new String[headers.size()];
        String[] values = new String[headers.size()];
        int i = 0;
        for (Map.Entry<String, String> header : headers.entrySet()) {
            names[i] = Objects.requireNonNull(header.getKey(), "header name");
            values[i] = Objects.requireNonNull(header.getValue(), "header value");
            i++;
        }
        request.respond(response.getMimeType(), statusCode, names, values, body.clone());
    }
}
