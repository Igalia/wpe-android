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

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.PersistableBundle;
import android.text.Html;
import android.util.Log;

import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.UiThread;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * WPEClipboard keeps WebKit's clipboard in step with Android's, for every WebView of the process.
 * <p>A copy in a page sets Android's primary clip, with its plain text and its HTML. WebKit keeps its own copy too,
 * with the formats that a clip cannot carry, such as a page's own types, and pastes from it while the clip on Android
 * is the one made from it: these clips carry an id in their description. A copy that a clip cannot carry at all leaves
 * Android's clipboard empty, so that other apps do not paste an older clip, and so does WebKit emptying its own. A
 * copy in another app gives WebKit the formats of its clip, and the content is read when a page pastes it.</p>
 * <p>Android lets only the app whose window has the focus read the clip and hear of its changes. So WPEClipboard looks
 * at the clip only while the window of a WebView has the focus, and again each time a WebView or its window gains it,
 * or a WebView joins a window. It reads the description of the clip then, which Android does not report to the user.
 * It reads the content only on a paste, when Android tells the user that the app pasted from a clip of another app.</p>
 * <p>A copy in a private page, one of an ephemeral session, sets a clip marked as sensitive. Android then hides the
 * content when it shows the clip, and other apps, such as keyboards that remember clips, know not to keep it.</p>
 */
@UiThread
public final class WPEClipboard {
    private static final String LOGTAG = "WPEClipboard";

    // The id of a clip made from WebKit's own copy, in the extras of the clip's description.
    private static final String EXTRA_CLIP_ID = "org.wpewebkit.wpe.CLIP_ID";
    private static final long NO_TIMESTAMP = -1;

    // The formats in which WebKit reads text, and the image formats that it pastes into pages.
    private static final String FORMAT_TEXT = "text/plain";
    private static final String FORMAT_TEXT_UTF8 = "text/plain;charset=utf-8";
    private static final String FORMAT_HTML = "text/html";
    private static final List<String> IMAGE_FORMATS =
        Arrays.asList("image/png", "image/jpeg", "image/gif", "image/bmp");
    // WebKit reads an image on the main thread while the page waits for it, so these bound its size and the time that
    // its provider takes, which may download it first. Android reports an app whose main thread does not answer for
    // five seconds, and a paste can read the image more than once, for the scripts of the page and to insert it.
    @VisibleForTesting
    static final int MAX_IMAGE_BYTES = 32 * 1024 * 1024;
    private static final long IMAGE_TIMEOUT_MILLIS = 2000;

    /** A WebView, which tells the clipboard about its window and its page. */
    public interface Client {
        boolean hasWindowFocus();

        /** Whether the user sees a page of an ephemeral session in it. */
        boolean showsPrivatePage();
    }

    // What WebKit's clipboard holds: nothing, its own copy, or the formats of a clip of another app.
    private enum State { EMPTY, OWN, OTHER }

    private long nativePtr;
    private final Context context;
    private final ClipboardManager clipboardManager;
    private final ClipboardManager.OnPrimaryClipChangedListener clipChangedListener = this::update;
    // The WebViews in a window, whose focus tells whether the app may read the clip, and whose pages tell whether a
    // copy is private. Held weakly, as views that leave their window take themselves out.
    private final Set<Client> attachedClients = Collections.newSetFromMap(new WeakHashMap<>());
    private @Nullable Set<String> ownAuthorities;

    private State state = State.EMPTY;
    // The id of the clip made from WebKit's own copy, or null when Android's clipboard was left empty for it.
    private @Nullable String ownClipId;
    // When the last clip that WebKit heard of was made, so that it hears of each clip once.
    private long seenTimestamp = NO_TIMESTAMP;

    /** Makes the clipboard of the native WPEDisplay follow Android's. */
    public WPEClipboard(@NonNull Context context, long displayPtr) {
        this.context = context.getApplicationContext();
        clipboardManager = this.context.getSystemService(ClipboardManager.class);
        if (displayPtr == 0 || clipboardManager == null)
            return;
        nativePtr = nativeInit(displayPtr);
        if (nativePtr != 0)
            clipboardManager.addPrimaryClipChangedListener(clipChangedListener);
    }

    public void destroy() {
        if (nativePtr == 0)
            return;
        clipboardManager.removePrimaryClipChangedListener(clipChangedListener);
        nativeDestroy(nativePtr);
        nativePtr = 0;
    }

    /**
     * A WebView joined a window. Joining a window that has the focus already brings no change of focus, and another
     * app may have changed the clip while no WebView was in it.
     */
    public void onViewAttached(@NonNull Client client) {
        attachedClients.add(client);
        update();
    }

    /** A WebView left its window. */
    public void onViewDetached(@NonNull Client client) { attachedClients.remove(client); }

    /**
     * A WebView or its window gained the focus. Another app may have changed the clip while the window had none, and
     * Android reports a clip that another view of the app made, such as an address field, only in a later task, which
     * a paste in the page right after could come before.
     */
    public void onFocusGained() { update(); }

    /**
     * The input method is about to paste. One that offers the clips that it remembers sets the clip right before, which
     * Android may report only after the paste.
     */
    public void onPasteRequested() { update(); }

    private boolean hasWindowFocus() {
        for (Client client : attachedClients) {
            if (client.hasWindowFocus())
                return true;
        }
        return false;
    }

    // WebKit does not tell which page copied. A page copies when the user does something in it, so it is one that a
    // view of the focused window shows, or of any window when none has the focus. One private page among these makes
    // the copy private: a needless mark only hides the clip, while a missing one can leave private text in other apps.
    private boolean isCopyPrivate() {
        boolean anyWindow = !hasWindowFocus();
        for (Client client : attachedClients) {
            if ((anyWindow || client.hasWindowFocus()) && client.showsPrivatePage())
                return true;
        }
        return false;
    }

    // Tells WebKit of a clip that it does not know yet. Without the focus, Android gives no description, which would
    // look like an empty clipboard. Visible to the package: the listener calls it (avoids a synthetic accessor).
    void update() {
        if (nativePtr == 0 || !hasWindowFocus())
            return;

        ClipDescription description = clipboardManager.getPrimaryClipDescription();
        if (description == null) {
            if (state == State.OWN && ownClipId == null)
                return;
            seenTimestamp = NO_TIMESTAMP;
            if (state != State.EMPTY) {
                state = State.EMPTY;
                nativeSetFormats(nativePtr, null);
            }
            return;
        }

        if (state == State.OWN && ownClipId != null && ownClipId.equals(clipIdOf(description))) {
            seenTimestamp = description.getTimestamp();
            return;
        }
        if (description.getTimestamp() == seenTimestamp)
            return;
        seenTimestamp = description.getTimestamp();
        state = State.OTHER;
        ownClipId = null;
        nativeSetFormats(nativePtr, formatsOf(description));
    }

    private static @Nullable String clipIdOf(@NonNull ClipDescription description) {
        PersistableBundle extras = description.getExtras();
        return extras != null ? extras.getString(EXTRA_CLIP_ID) : null;
    }

    // The formats that pages can read a clip in. Every text clip can be read as plain text.
    private static @Nullable String[] formatsOf(@NonNull ClipDescription description) {
        List<String> formats = new ArrayList<>();
        if (description.hasMimeType("text/*")) {
            formats.add(FORMAT_TEXT);
            formats.add(FORMAT_TEXT_UTF8);
        }
        if (description.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML))
            formats.add(FORMAT_HTML);
        for (String format : IMAGE_FORMATS) {
            if (description.hasMimeType(format))
                formats.add(format);
        }
        return formats.isEmpty() ? null : formats.toArray(new String[0]);
    }

    // WebKit copied text, HTML or both, or neither when its copy has only formats that a clip cannot carry.
    @Keep
    private void setContent(@Nullable String text, @Nullable String html) {
        state = State.OWN;
        ownClipId = null;
        if (text == null && html == null) {
            clearPrimaryClip();
            return;
        }

        // A clip too large for Android fails to go across to the system. The markup of a long selection is often many
        // times the size of its text, which may still go alone.
        String plainText = text != null ? text : textOfHtml(html);
        if (html != null && setOwnClip(ClipData.newHtmlText(null, plainText, html)))
            return;
        if (!setOwnClip(ClipData.newPlainText(null, plainText)))
            clearPrimaryClip();
    }

    // Sets Android's clip to one made from WebKit's copy, and returns whether Android took it. Android 13 brought the
    // sensitive mark, but keyboards on older versions may know it too.
    @SuppressLint("InlinedApi")
    private boolean setOwnClip(@NonNull ClipData clip) {
        String clipId = UUID.randomUUID().toString();
        PersistableBundle extras = new PersistableBundle();
        extras.putString(EXTRA_CLIP_ID, clipId);
        if (isCopyPrivate())
            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
        clip.getDescription().setExtras(extras);
        try {
            clipboardManager.setPrimaryClip(clip);
        } catch (RuntimeException e) {
            Log.w(LOGTAG, "Cannot set the clip", e);
            return false;
        }
        ownClipId = clipId;
        return true;
    }

    private static @NonNull String textOfHtml(@NonNull String html) {
        return Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT).toString();
    }

    // WebKit emptied its clipboard. Android's clip goes too, whichever app made it, so that a paste gives what WebKit
    // holds, here and in other apps.
    @Keep
    private void clearContent() {
        state = State.EMPTY;
        ownClipId = null;
        clearPrimaryClip();
    }

    private void clearPrimaryClip() {
        try {
            clipboardManager.clearPrimaryClip();
        } catch (RuntimeException e) {
            Log.w(LOGTAG, "Cannot clear the clip", e);
        }
    }

    // A page pastes the clip of another app, in one of the formats that formatsOf() gave. Like other apps, WebKit
    // pastes the first item of the clip. Its text and HTML come from the item alone, never from what its URI names,
    // which the app would read with its own rights, see isOwnProvider().
    @Keep
    private @Nullable byte[] read(@NonNull String format) {
        ClipData clip = clipboardManager.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0)
            return null;
        ClipData.Item item = clip.getItemAt(0);
        switch (format) {
        case FORMAT_TEXT:
        case FORMAT_TEXT_UTF8:
            return bytesOf(textOf(item));
        case FORMAT_HTML:
            return bytesOf(item.getHtmlText());
        default:
            return IMAGE_FORMATS.contains(format) ? readImage(item.getUri(), format) : null;
        }
    }

    // The text of the item, the text of its HTML, or else its URI, as for a link copied in another app.
    private static @Nullable String textOf(@NonNull ClipData.Item item) {
        if (item.getText() != null)
            return item.getText().toString();
        if (item.getHtmlText() != null)
            return textOfHtml(item.getHtmlText());
        return item.getUri() != null ? item.getUri().toString() : null;
    }

    private static @Nullable byte[] bytesOf(@Nullable String text) {
        return text != null ? text.getBytes(StandardCharsets.UTF_8) : null;
    }

    // Another thread reads the image, since a call to its provider cannot be given a time limit. When the time is over,
    // the signal stops it: it tells a provider that is still opening the file, and closes one that is open.
    @VisibleForTesting
    @Nullable
    byte[] readImage(@Nullable Uri uri, @NonNull String format) {
        if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()) || isOwnProvider(uri))
            return null;

        ContentResolver resolver = context.getContentResolver();
        CancellationSignal signal = new CancellationSignal();
        FutureTask<byte[]> image = new FutureTask<>(
            () -> offersFormat(resolver, uri, format) ? readFile(resolver, uri, format, signal) : null);
        new Thread(image, "WPEClipboardImage").start();
        try {
            return image.get(IMAGE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            Log.w(LOGTAG, "Cannot read the image of the clip", e.getCause());
        } catch (TimeoutException e) {
            Log.w(LOGTAG, "The image of the clip takes too long to read");
            signal.cancel();
        } catch (InterruptedException e) {
            signal.cancel();
            Thread.currentThread().interrupt();
        }
        return null;
    }

    // Whether the provider has the file in the format, or converts it to the format. The provider of Android's media
    // opens a file of any type, whatever format it is asked for, so without this question a clip that names a document
    // as an image would hand the document to a page.
    @WorkerThread
    private static boolean offersFormat(@NonNull ContentResolver resolver, @NonNull Uri uri, @NonNull String format) {
        if (format.equals(resolver.getType(uri)))
            return true;
        String[] converted = resolver.getStreamTypes(uri, format);
        return converted != null && Arrays.asList(converted).contains(format);
    }

    @WorkerThread
    private static @Nullable byte[] readFile(@NonNull ContentResolver resolver, @NonNull Uri uri,
                                             @NonNull String format, @NonNull CancellationSignal signal)
        throws IOException {
        try (AssetFileDescriptor file = resolver.openTypedAssetFileDescriptor(uri, format, null, signal)) {
            if (file == null || file.getLength() > MAX_IMAGE_BYTES)
                return null;
            // Closing the file ends a read that waits for a provider that writes it little by little, or not at all.
            signal.setOnCancelListener(() -> {
                try {
                    file.close();
                } catch (IOException e) {
                    Log.w(LOGTAG, "Cannot close the image of the clip", e);
                }
            });
            try (InputStream stream = file.createInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[64 * 1024];
                for (int read; (read = stream.read(buffer)) != -1;) {
                    if (bytes.size() + read > MAX_IMAGE_BYTES)
                        return null;
                    bytes.write(buffer, 0, read);
                }
                return bytes.toByteArray();
            }
        }
    }

    // The app reads a provider of its own with its own rights, so a clip that names one could hand the private files of
    // the app to a page. Android finds the provider by the authority without the user id that may come before it.
    private boolean isOwnProvider(@NonNull Uri uri) {
        String authority = uri.getAuthority();
        return authority == null || getOwnAuthorities().contains(authority.substring(authority.lastIndexOf('@') + 1));
    }

    private @NonNull Set<String> getOwnAuthorities() {
        if (ownAuthorities != null)
            return ownAuthorities;
        ownAuthorities = new HashSet<>();
        PackageManager packageManager = context.getPackageManager();
        try {
            PackageInfo info;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                info = packageManager.getPackageInfo(context.getPackageName(),
                                                     PackageManager.PackageInfoFlags.of(PackageManager.GET_PROVIDERS));
            } else {
                info = packageManager.getPackageInfo(context.getPackageName(), PackageManager.GET_PROVIDERS);
            }
            if (info.providers != null) {
                for (ProviderInfo provider : info.providers) {
                    if (provider.authority != null)
                        ownAuthorities.addAll(Arrays.asList(provider.authority.split(";")));
                }
            }
        } catch (PackageManager.NameNotFoundException e) {
            Log.w(LOGTAG, "Cannot list the providers of the app", e);
        }
        return ownAuthorities;
    }

    private native long nativeInit(long displayPtr);
    private native void nativeDestroy(long nativePtr);
    private native void nativeSetFormats(long nativePtr, @Nullable String[] formats);
}
