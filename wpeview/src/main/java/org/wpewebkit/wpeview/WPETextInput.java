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

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.UiThread;

import org.wpewebkit.wpe.WPEInputMethodContext;

/**
 * Text that the app types in the focused field of the page that a {@link WebView} shows, as an input method does, for
 * example the words that speech recognition hears. Text that is not final shows as composing text, at the caret, and
 * the next composing text replaces it, until the app commits text in its place. {@link WebView#startTextInput} starts
 * an input for the field that has the focus then, and the app ends it with {@link #finish} or {@link #cancel}.
 *
 * <p>The keyboard stays on the field meanwhile. The view ends the input itself when the keyboard types in the field,
 * when the field loses the focus or becomes another kind of field, when the window of the view loses the focus, as
 * when a dialog, the notification shade or another activity shows over it, when the page ends the composition, as a
 * tap in the page does, when the view shows another page or none, when the web process of the page ends, and when the
 * view is destroyed. Its composing text then stays in the field, as typed text, if the field is still there, and the
 * callback hears of it in a later task. An ended input types nothing, and its methods return false. The app can start
 * a new input once {@link WebChromeClient#onInputFieldChanged} tells of the field again, as when the window gets the
 * focus back. WebKit tells nothing when the focus moves between two fields of the same kind without a tap, as when a
 * script of the page moves it, nor after a tap while the input has no composing text, so the input then goes on in
 * the field that has the focus.
 */
@UiThread
public final class WPETextInput {
    /** Hears that the view ended the input, on the main thread. */
    @FunctionalInterface
    public interface Callback {
        /**
         * The view ended the input, which types no more. It comes in a later task, also when the app called finish()
         * or cancel() meanwhile, which then did nothing.
         */
        void onEnded(@NonNull WPETextInput input);
    }

    private static final Handler mainHandler = new Handler(Looper.getMainLooper());

    // The view of the field, until the input ends.
    private @Nullable WebView view;
    private final WPEInputMethodContext imContext;
    private final Callback callback;
    // Whether the field shows composing text of the input.
    private boolean composing;

    WPETextInput(@NonNull WebView view, @NonNull WPEInputMethodContext imContext, @NonNull Callback callback) {
        this.view = view;
        this.imContext = imContext;
        this.callback = callback;
    }

    /** Whether the input has ended, by the app or by the view, so that it types no more. */
    public boolean isEnded() { return view == null; }

    /**
     * Shows text in the field as composing text, in place of the composing text before, with the caret after it.
     * Empty text takes the composing text out. Returns false, and does nothing, once the input has ended.
     */
    public boolean setComposingText(@NonNull String text) {
        if (view == null)
            return false;
        imContext.setPreedit(text, text.length());
        // Empty composing text keeps a composition that has started, which only a commit or the end finishes.
        composing = composing || !text.isEmpty();
        return true;
    }

    /**
     * Types text in the field, in place of the composing text, and the input goes on. Returns false, and does
     * nothing, once the input has ended.
     */
    public boolean commitText(@NonNull String text) {
        if (view == null)
            return false;
        imContext.commitText(text);
        composing = false;
        return true;
    }

    /** Ends the input. Its composing text stays in the field, as typed text. */
    public void finish() {
        WebView oldView = view;
        if (oldView == null)
            return;
        end();
        oldView.onTextInputEnded(this);
    }

    /** Ends the input, and takes its composing text out of the field. */
    public void cancel() {
        // Committing no text replaces the composing text with nothing.
        if (composing)
            commitText("");
        finish();
    }

    // The view ends the input, and the callback hears of it. Package-private: called by the view.
    void endByView() {
        if (view == null)
            return;
        end();
        mainHandler.post(() -> callback.onEnded(this));
    }

    private void end() {
        if (composing)
            imContext.finishPreedit();
        composing = false;
        view = null;
    }
}
