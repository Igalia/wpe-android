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

import androidx.annotation.ColorInt;
import androidx.annotation.IntDef;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.UiThread;

import org.wpewebkit.wpe.WebKitWebView;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * Receives what a {@link WebPage} asks of the app and its user: new windows and closing its own, its title and
 * progress, its JavaScript dialogs, its file, color, date and time fields, its sound and its permission requests. Set
 * with {@link WebPage#setChromeClient}. The page may have no view, so each method gets the page, not a
 * {@link WebView}. Each one works as the {@link WebChromeClient} method of the same name, which a view gets for the
 * page it made itself.
 *
 * <p>A JavaScript dialog goes to the app first. If the app does not take it, the view that shows the page shows its
 * built-in dialog, while the view is in a window: the dialog of a stopped activity, as under another app or a file
 * picker, waits for the user, who sees it when the activity starts again. A page that is not shown, because no view
 * shows it, or its view is headless or out of any window, as the view of a tab in the background, gets an answer at
 * once, so that it does not wait for a user who cannot see the question, nor make other pages of its web process wait:
 * an {@code alert()} is answered, and the view that shows the page next shows its message; {@code confirm()},
 * {@code prompt()} and a {@code beforeunload} confirmation are cancelled, with a warning in the console of the page. A
 * cancelled {@code beforeunload} confirmation keeps the page where it is, so that nothing the user typed is lost; the
 * navigation can be started again. A built-in dialog that is open when its page stops being shown, as when the view
 * leaves its window or the page leaves its view, is answered the same way.
 *
 * <p>The pages of a {@link WebContext} made for automation go to none of this: WebDriver answers their dialogs.
 */
@UiThread
public class WebPageChromeClient {
    /**
     * Asks the app to open a new window for {@code opener}: for a link to a new window, as with target=_blank, or for
     * window.open(). WebKit lets window.open() open one only from a user gesture, such as a tap, and
     * {@link WindowRequest#isUserGesture()} tells whether one asked for this window.
     *
     * <p>To open the window, call {@link WindowRequest#createPage()} before this returns, and give the new page its
     * clients and settings then, such as a user agent of its own: WebKit loads the page of the window into it right
     * after this returns, so load nothing into it, and a client set later misses its first events. The window opens if
     * the page was made, and the new page has {@code opener} as its window.opener, unless it asked for none, as links
     * with target=_blank do. The new page has no view: show it with {@link WebView#setPage}, now or later. When it
     * closes its window, {@link #onCloseWindow} is called for it. Not calling {@code createPage()}, the default, opens
     * no window: window.open() then returns null, and the link does nothing.
     *
     * <p>The app may also make the window with {@link WebView#WebView(android.content.Context, WebView)}, if
     * {@code opener} is in a view, which makes the page of the window for it.
     */
    public void onCreateWindow(@NonNull WebPage opener, @NonNull WindowRequest request) {}

    /**
     * Asks the app to close the window of {@code page}, for window.close() in it, as
     * {@link WebChromeClient#onCloseWindow}. The app destroys the page, which it can do right away.
     */
    public void onCloseWindow(@NonNull WebPage page) {}

    /** Tells the app how far the page has loaded, from 0 to 100. */
    public void onProgressChanged(@NonNull WebPage page, int newProgress) {}

    /**
     * Reports a new title of the page, as {@link WebPage#getTitle()} returns it: its address while it has none. While a
     * new page loads, the title stays the one of the page loaded before, which can still set a new one, until the new
     * page commits, also when {@link WebPage#getUrl()} already returns the new address.
     */
    public void onReceivedTitle(@NonNull WebPage page, @NonNull String title) {}

    /** Tells the app that the page started or stopped playing sound, as {@link WebPage#isPlayingAudio()} returns it. */
    public void onPlayingAudioChanged(@NonNull WebPage page, boolean isPlayingAudio) {}

    /**
     * Tells the app that the icon of the page changed, as {@link WebPage#getFavicon} returns it: the page loaded its
     * icons, or got those kept for its address, or a new page committed. It comes again when a page loads the same
     * icons again, as on a reload. When a new page commits, the page has no icon before
     * {@link WebPageClient#doUpdateVisitedHistory} reports it, and gets the icon that it showed last at that address
     * right after, so that the app can tell which page each icon belongs to. The icon that the {@link WebContext} keeps
     * for the address comes a moment later, so an app that shows the icon of a site may keep showing the one before for
     * that moment.
     */
    public void onFaviconChanged(@NonNull WebPage page) {}

    /**
     * Tells the app what the page captures from the camera and the microphone, as {@link
     * WebPage#getCameraCaptureState()} and {@link WebPage#getMicrophoneCaptureState()} return it, as {@link
     * WebChromeClient#onCaptureStateChanged}.
     */
    public void onCaptureStateChanged(@NonNull WebPage page, @WebPage.CaptureState int camera,
                                      @WebPage.CaptureState int microphone) {}

    /**
     * Tells the app of a JavaScript {@code alert()}. Return {@code true} to take over the dialog, and call
     * {@link WPEJsResult#confirm()} when done; return {@code false} for the built-in dialog, or the answer for a page
     * that is not shown.
     */
    public boolean onJsAlert(@NonNull WebPage page, @Nullable String url, @Nullable String message,
                             @NonNull WPEJsResult result) {
        return false;
    }

    /**
     * Tells the app of a JavaScript {@code confirm()}. Return {@code true} to take over the dialog, and call
     * {@link WPEJsResult#confirm()} or {@link WPEJsResult#cancel()}; return {@code false} for the built-in dialog, or
     * the answer for a page that is not shown.
     */
    public boolean onJsConfirm(@NonNull WebPage page, @Nullable String url, @Nullable String message,
                               @NonNull WPEJsResult result) {
        return false;
    }

    /**
     * Tells the app of a JavaScript {@code prompt()}. Return {@code true} to take over the dialog, and call
     * {@link WPEJsPromptResult#confirm(String)} or {@link WPEJsResult#cancel()}; return {@code false} for the built-in
     * dialog, or the answer for a page that is not shown.
     */
    public boolean onJsPrompt(@NonNull WebPage page, @Nullable String url, @Nullable String message,
                              @NonNull String defaultValue, @NonNull WPEJsPromptResult result) {
        return false;
    }

    /**
     * Tells the app of a JavaScript {@code beforeunload} confirmation, which asks whether to leave the page, for
     * another one or because the app wants to close it ({@link WebPage#tryClose}). Return {@code true} to take over the
     * dialog, and call {@link WPEJsResult#confirm()} to leave or {@link WPEJsResult#cancel()} to stay, for example to
     * let a navigation that the app started on a hidden page go on; return {@code false} for the built-in dialog, or
     * the answer for a page that is not shown, which stays.
     */
    public boolean onJsBeforeUnload(@NonNull WebPage page, @Nullable String url, @Nullable String message,
                                    @NonNull WPEJsResult result) {
        return false;
    }

    /**
     * Asks the app to choose files for a file field of the page, as {@link WebChromeClient#onShowFileChooser}. Return
     * {@code false}, the default, to cancel the request, which leaves the field as it was.
     */
    public boolean onShowFileChooser(@NonNull WebPage page, @NonNull FileChooserParams fileChooserParams,
                                     @NonNull WPECallback<String[]> filePathCallback) {
        return false;
    }

    /**
     * Asks the app to choose a color for a color field of the page, as {@link WebChromeClient#onShowColorChooser}.
     * Return {@code false}, the default, to cancel the request, which leaves the field as it was.
     */
    public boolean onShowColorChooser(@NonNull WebPage page, @NonNull ColorChooserParams params,
                                      @NonNull ColorChooserCallback callback) {
        return false;
    }

    /**
     * Tells the app that the color request it is showing ended, for example because the field went away, the page was
     * left, the page left the window of its view, as when the activity stops, or the activity of the view went away, as
     * when Android creates it again. The field gets no color from a request that ends so. Its callback does nothing
     * any more. The client that took the request hears of it, also if the app set another one on the page since. Not
     * called for the request of a page that is destroyed.
     */
    public void onHideColorChooser(@NonNull WebPage page) {}

    /**
     * Asks the app to choose a value for a date or time field of the page, as
     * {@link WebChromeClient#onShowDateTimeChooser}. Return {@code false}, the default, to cancel the request, which
     * leaves the field as it was.
     */
    public boolean onShowDateTimeChooser(@NonNull WebPage page, @NonNull DateTimeChooserParams params,
                                         @NonNull DateTimeChooserCallback callback) {
        return false;
    }

    /**
     * Tells the app that the date or time request it is showing ended, for the reasons that end a color request, or
     * because the field lost the focus: see {@link #onHideColorChooser}. The field gets no value from a request that
     * ends so. Its callback does nothing any more.
     */
    public void onHideDateTimeChooser(@NonNull WebPage page) {}

    /**
     * Asks the app whether the page may use something that needs the user's consent, such as the location of the
     * device, as {@link WebChromeClient#onPermissionRequest}: call {@link WPEPermissionRequest#grant()} or
     * {@link WPEPermissionRequest#deny()}, now or later. The default denies it, as does a client that throws.
     *
     * <p>A request that the page asked of a view's client, which the view lets go of with
     * {@link WebView#releasePage()}, waits for the next chrome client that the app sets on the page, which is asked
     * again, since a refusal would last for the rest of the document. So do the requests the page makes until then.
     */
    public void onPermissionRequest(@NonNull WebPage page, @NonNull WPEPermissionRequest request) { request.deny(); }

    /**
     * Tells the app that a request it has not answered ended without an answer, because the page that asked went away,
     * so that it takes down what it shows for it. See {@link WPEPermissionRequest}.
     */
    public void onPermissionRequestCanceled(@NonNull WebPage page, @NonNull WPEPermissionRequest request) {}

    /**
     * Asks the app what a permission request of the page would get, for {@code navigator.permissions.query()}, as
     * {@link WebChromeClient#onQueryPermissionState}. Return true to take the query, and answer it with
     * {@link WPEPermissionStateQuery#answer}, now or later; return false, the default, to let WebKit answer, which
     * says prompt.
     */
    public boolean onQueryPermissionState(@NonNull WebPage page, @NonNull WPEPermissionStateQuery query) {
        return false;
    }

    /**
     * Gives the app a notification that the page shows, to show the user, for example as an Android notification: see
     * {@link WPENotification}. The default closes it, as does a client that throws.
     *
     * <p>The notifications that the page shows while it waits for a chrome client, after its view let go of it with
     * {@link WebView#releasePage()}, wait for the next one that the app sets, as permission requests do; only the
     * newest {@link WPENotification#MAX_WAITING} wait, and the older ones are closed.
     */
    public void onShowNotification(@NonNull WebPage page, @NonNull WPENotification notification) {
        notification.close();
    }

    /**
     * Tells the app that a notification it was given closed, so that it takes it down: the page closed it, went into
     * the back forward cache, or loaded another document. See {@link WPENotification}.
     */
    public void onCloseNotification(@NonNull WebPage page, @NonNull WPENotification notification) {}

    /**
     * Tells the app what a long press in the view of the page was on, for its context menu: a link, an image, a field,
     * text or the page itself, see {@link ContextMenuParams}. The app shows its own menu at the point and returns
     * {@code true}, or shows nothing and returns {@code false}, the default.
     *
     * <p>A finger held for Android's long press timeout makes a long press, and the page gets its contextmenu event
     * then, while the finger is down: nothing comes here when the page cancels it, as maps and editors do to keep the
     * long press for themselves. With a menu, the view vibrates, and the touch of the long press no longer goes to the
     * page, which gets a touchcancel event. Without one, the touch goes on, so that a page can have buttons to hold,
     * and a finger that rested on the page can scroll it. Lifting the finger does not click either way.
     *
     * <p>Only a long press asks the app for a menu. Nothing comes here for a right click of a mouse, which only the
     * page hears of, nor for the menu key of a keyboard.
     */
    public boolean onShowContextMenu(@NonNull WebPage page, @NonNull ContextMenuParams params) { return false; }

    /**
     * A request of a page for a new window, given to {@link #onCreateWindow}. It is answered once the call returns:
     * the window opens if {@link #createPage()} made its page.
     */
    public static final class WindowRequest {
        private final WebPage opener;
        private final boolean userGesture;
        // Whether onCreateWindow still runs, and the page made then, if any.
        private boolean open = true;
        private @Nullable WebPage page;
        // Whether the window does not open after all, as when a view's client returned another WebView.
        private boolean declined;

        WindowRequest(@NonNull WebPage opener, boolean userGesture) {
            this.opener = opener;
            this.userGesture = userGesture;
        }

        /** Whether the user asked for the window, with a tap or a key, or whether the page did by itself. */
        public boolean isUserGesture() { return userGesture; }

        /**
         * Makes the page of the new window, which shares the {@link WebContext} of the opener and has settings of its
         * own, starting from the defaults of that context, except whether the input method may learn and what
         * Android's Autofill may do, which it takes from the opener, as
         * {@link WebSettings#setPersonalizedLearningEnabled} and {@link WebSettings#setAutofillMode} say. The app owns
         * it, as any page it makes.
         *
         * @throws IllegalStateException if {@link #onCreateWindow} has returned, or the page was already made, or the
         *     opener is destroyed.
         */
        public @NonNull WebPage createPage() {
            if (!open || page != null || opener.isDestroyed())
                throw new IllegalStateException(
                    "The page of a new window can only be made once, in WebPageChromeClient.onCreateWindow");
            page = new WebPage(opener);
            return page;
        }

        // Whether the page of the window can still be made, for WebView(Context, WebView).
        boolean canCreatePage() { return open && page == null && !opener.isDestroyed(); }

        void decline() { declined = true; }

        @Nullable
        WebPage getPage() {
            return page;
        }

        // Ends the request, and returns the page of the window that opens, if any.
        @Nullable
        WebPage close() {
            open = false;
            return declined || page == null || page.isDestroyed() ? null : page;
        }
    }

    /** What a file field of the page asks for, given to {@link #onShowFileChooser}. */
    public static final class FileChooserParams {
        /** One file. */
        public static final int MODE_OPEN = 0;
        /** One file or more, for a field with the multiple attribute. */
        public static final int MODE_OPEN_MULTIPLE = 1;

        // Also the WebChromeClient.FileChooserParams constants of the same names and values, so that lint takes either
        // one. It must list the same constants as WebChromeClient.FileChooserParams.Mode, so that a mode passes from
        // one class to the other.
        @Retention(RetentionPolicy.SOURCE)
        @IntDef({MODE_OPEN, MODE_OPEN_MULTIPLE, WebChromeClient.FileChooserParams.MODE_OPEN,
                 WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE})
        public @interface Mode {}

        private final @Mode int mode;
        private final @NonNull String[] acceptTypes;

        FileChooserParams(@Mode int mode, @NonNull String[] acceptTypes) {
            this.mode = mode;
            this.acceptTypes = acceptTypes;
        }

        public @Mode int getMode() { return mode; }

        /**
         * The MIME types in the accept attribute of the field, such as {@code image/*} or {@code application/pdf},
         * or none if the field takes any file. The file name extensions in that attribute are not given.
         */
        public @NonNull String[] getAcceptTypes() { return acceptTypes.clone(); }
    }

    /** Answers the request of a color field, given to {@link #onShowColorChooser}, once. */
    public interface ColorChooserCallback {
        /** Ends with the color, which the page gets with an input and a change event if it is a new one. */
        void confirm(@ColorInt int color);

        /** Ends with the color the field had, as if it had not asked. */
        void cancel();
    }

    /**
     * What a long press was on, given to {@link #onShowContextMenu}. A link and an image can come together, for an
     * image inside a link. The addresses are absolute, as the page has them, of any scheme.
     */
    public static final class ContextMenuParams {
        private final @Nullable String linkUrl;
        private final @Nullable String linkText;
        private final @Nullable String linkTitle;
        private final @Nullable String imageUrl;
        private final @Nullable String mediaUrl;
        private final boolean editable;
        private final boolean selection;
        private final float x;
        private final float y;

        ContextMenuParams(@Nullable String linkUrl, @Nullable String linkText, @Nullable String linkTitle,
                          @Nullable String imageUrl, @Nullable String mediaUrl, boolean editable, boolean selection,
                          float x, float y) {
            this.linkUrl = linkUrl;
            this.linkText = linkText;
            this.linkTitle = linkTitle;
            this.imageUrl = imageUrl;
            this.mediaUrl = mediaUrl;
            this.editable = editable;
            this.selection = selection;
            this.x = x;
            this.y = y;
        }

        // The same, with the point multiplied by the scale.
        @NonNull
        ContextMenuParams scaledBy(float scale) {
            return new ContextMenuParams(linkUrl, linkText, linkTitle, imageUrl, mediaUrl, editable, selection,
                                         x * scale, y * scale);
        }

        /** The address of the link, or null if the long press was not on a link. */
        public @Nullable String getLinkUrl() { return linkUrl; }

        /** The text of the link, or null. */
        public @Nullable String getLinkText() { return linkText; }

        /** The title attribute of the link, or null. */
        public @Nullable String getLinkTitle() { return linkTitle; }

        /** The address of the image, or null if the long press was not on an image. */
        public @Nullable String getImageUrl() { return imageUrl; }

        /** The address of the video or the sound, or null if the long press was not on one. */
        public @Nullable String getMediaUrl() { return mediaUrl; }

        /** Whether the long press was on a field or on editable content, which it gave the focus. */
        public boolean isEditable() { return editable; }

        /** Whether the long press was on selected text. */
        public boolean isSelection() { return selection; }

        /**
         * Where the finger came down for the long press, in the pixels of the view that shows the page, from its left
         * edge, as a {@link android.view.MotionEvent} has it.
         */
        public float getX() { return x; }

        /** Where the finger came down for the long press, from the top edge of the view. */
        public float getY() { return y; }
    }

    /** What a color field of the page asks for, given to {@link #onShowColorChooser}. */
    public static final class ColorChooserParams {
        private final @ColorInt int color;
        private final boolean supportsAlpha;

        ColorChooserParams(@ColorInt int color, boolean supportsAlpha) {
            this.color = color;
            this.supportsAlpha = supportsAlpha;
        }

        /** The color of the field when it asked. */
        public @ColorInt int getColor() { return color; }

        /** Whether the field takes a color with an alpha, for its alpha attribute. If not, its colors are opaque. */
        public boolean supportsAlpha() { return supportsAlpha; }
    }

    /**
     * Answers the request of a date or time field, given to {@link #onShowDateTimeChooser} or
     * {@link WebChromeClient#onShowDateTimeChooser}, once, from any thread.
     */
    public interface DateTimeChooserCallback {
        /**
         * Ends with a value in the format of {@link DateTimeChooserParams#getType()}, or an empty string to clear the
         * field. The page gets it with an input and a change event if it is a new one. A value in another format leaves
         * the field as it was. The limits and the step of the field are not checked: as when the user types the value,
         * the page can tell that it is not allowed.
         */
        void confirm(@NonNull String value);

        /** Ends with the value the field had, as if it had not asked. */
        void cancel();
    }

    /**
     * What a date or time field of the page asks for, given to {@link #onShowDateTimeChooser} or
     * {@link WebChromeClient#onShowDateTimeChooser}. Its values are strings in the format that the field has in HTML,
     * which depends on its type.
     */
    public static final class DateTimeChooserParams {
        /** A date, such as {@code 2026-12-22}. */
        public static final int TYPE_DATE = WebKitWebView.DATE_TIME_INPUT_TYPE_DATE;
        /** A date and time without a time zone, such as {@code 2026-12-22T14:30}. */
        public static final int TYPE_DATETIME_LOCAL = WebKitWebView.DATE_TIME_INPUT_TYPE_DATETIME_LOCAL;
        /** A month of a year, such as {@code 2026-12}. */
        public static final int TYPE_MONTH = WebKitWebView.DATE_TIME_INPUT_TYPE_MONTH;
        /** A time of the day, such as {@code 14:30}. */
        public static final int TYPE_TIME = WebKitWebView.DATE_TIME_INPUT_TYPE_TIME;

        @Retention(RetentionPolicy.SOURCE)
        @IntDef({TYPE_DATE, TYPE_DATETIME_LOCAL, TYPE_MONTH, TYPE_TIME})
        public @interface Type {}

        /** The field shows hours and minutes. */
        public static final int PRECISION_MINUTE = WebKitWebView.DATE_TIME_PRECISION_MINUTE;
        /** The field shows seconds too. */
        public static final int PRECISION_SECOND = WebKitWebView.DATE_TIME_PRECISION_SECOND;
        /** The field shows seconds and milliseconds too. */
        public static final int PRECISION_MILLISECOND = WebKitWebView.DATE_TIME_PRECISION_MILLISECOND;

        @Retention(RetentionPolicy.SOURCE)
        @IntDef({PRECISION_MINUTE, PRECISION_SECOND, PRECISION_MILLISECOND})
        public @interface Precision {}

        private final @Type int type;
        private final @NonNull String value;
        private final @Nullable String minimum;
        private final @Nullable String maximum;
        private final double step;
        private final @NonNull String stepBase;
        private final @Precision int precision;
        private final boolean required;

        DateTimeChooserParams(@Type int type, @NonNull String value, @Nullable String minimum, @Nullable String maximum,
                              double step, @NonNull String stepBase, @Precision int precision, boolean required) {
            this.type = type;
            this.value = value;
            this.minimum = minimum;
            this.maximum = maximum;
            this.step = step;
            this.stepBase = stepBase;
            this.precision = precision;
            this.required = required;
        }

        /** What the field takes, which tells the format of the values. */
        public @Type int getType() { return type; }

        /** The value of the field when it asked, or an empty string if it had none. */
        public @NonNull String getValue() { return value; }

        /**
         * The first value that the field allows, or null if it has no such limit. The minimum of a time can be later
         * than its maximum: the field then allows the times from the minimum, over midnight, to the maximum.
         */
        public @Nullable String getMinimum() { return minimum; }

        /** The last value that the field allows, or null if it has no such limit. See {@link #getMinimum()}. */
        public @Nullable String getMaximum() { return maximum; }

        /**
         * The distance between the values that the field allows, counted from {@link #getStepBase()}: in days for a
         * date, months for a month, and seconds for a time or a date and time. A field that allows any value has the
         * smallest step of its type.
         */
        public double getStep() { return step; }

        /** The value from which the steps are counted. */
        public @NonNull String getStepBase() { return stepBase; }

        /** The parts of the time that the field shows. Always minutes for a field without a time. */
        public @Precision int getPrecision() { return precision; }

        /** Whether the form of the field needs a value, so that there is no use in offering to clear it. */
        public boolean isRequired() { return required; }
    }
}
