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

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * The text of the focused field as the input method sees it, and the edits the input method makes to it.
 * Positions are in Java chars (UTF-16 code units).
 *
 * WebKit reports the text of the field without the composing text (the preedit), with the cursor where the
 * preedit starts. The input method counts the composing text as part of the field, so it is put back in there.
 *
 * WebKit reports the text with the input method's own edits in it as soon as each edit is made, from inside the call
 * that makes it, before the page applies the edit. So the text here is always WebKit's: edits are only sent, and the
 * report that comes back while they are sent updates the text. When the page then changes the field in a way the
 * edits didn't predict, WebKit reports what the page has.
 *
 * Password and PIN fields don't give out their text: WebKit's report is null. The input method then works blind,
 * as it did before there was any text to go on: edits are sent as asked, and it is told no positions. So it does
 * after a field gets focus, until WebKit reports its text.
 *
 * Plain Java, so that it can be tested without a device.
 */
final class ImeEditor {
    /** Sends edits to WebKit. A call may report the new text back before it returns. */
    interface Target {
        void commitText(@NonNull String text);
        void deleteSurrounding(int offset, int count);
        void setSelection(int start, int end);
        void setPreedit(@NonNull String text, int cursorOffset);
        void finishPreedit();
    }

    /** Tells the input method where the selection and the composing region are. */
    interface SelectionListener {
        void onSelectionChanged(int selectionStart, int selectionEnd, int composingStart, int composingEnd);
    }

    private final Target target;
    private final SelectionListener selectionListener;

    // The field without the preedit, as WebKit reported it last.
    private String text = "";
    private int selectionStart = 0;
    private int selectionEnd = 0;
    // The composing text, or null, and the cursor in it. It is at selectionStart: WebKit replaces the selection with
    // the composition.
    @Nullable
    private String preedit = null;
    private int preeditCursor = 0;
    // The text of the field is not known: it is a password field, or WebKit hasn't reported it yet.
    private boolean hidden = true;
    // What the input method was told last, so that it isn't told the same twice.
    private int[] notifiedSelection = null;
    // How deep the batch edits go: the input method's own, and one for each edit being sent. The input method is told
    // the selection once the outer batch ends: it expects one selection update per edit or batch, and takes any other
    // for the user moving the cursor.
    private int batchDepth = 0;

    ImeEditor(@NonNull Target target, @NonNull SelectionListener selectionListener) {
        this.target = target;
        this.selectionListener = selectionListener;
    }

    /** The text of the field, with the composing text in it. */
    @NonNull
    String getText() {
        return preedit != null ? text.substring(0, selectionStart) + preedit + text.substring(selectionStart) : text;
    }

    int getSelectionStart() { return preedit != null ? selectionStart + preeditCursor : selectionStart; }

    int getSelectionEnd() { return preedit != null ? selectionStart + preeditCursor : selectionEnd; }

    int getComposingStart() { return isComposing() ? selectionStart : -1; }

    int getComposingEnd() { return isComposing() ? selectionStart + preedit.length() : -1; }

    /** Whether the text of the field is known: false for password fields, and until WebKit reports the text. */
    boolean isTextKnown() { return !hidden; }

    @NonNull
    String getTextBeforeCursor(int length) {
        int start = getSelectionStart();
        return getText().substring(Math.max(0, start - length), start);
    }

    @NonNull
    String getTextAfterCursor(int length) {
        String text = getText();
        int end = getSelectionEnd();
        return text.substring(end, end + Math.min(length, text.length() - end));
    }

    @Nullable
    String getSelectedText() {
        return getSelectionStart() != getSelectionEnd() ? getText().substring(getSelectionStart(), getSelectionEnd())
                                                        : null;
    }

    /**
     * WebKit reports the text of the focused field, without the preedit. The cursor and the anchor are indices into
     * it. The text is null for password and PIN fields.
     */
    void onSurroundingChanged(@Nullable String text, int cursor, int anchor) {
        if (text == null) {
            forgetText();
            return;
        }
        // WebKit keeps a space typed at the end of a contenteditable element as a no-break space. LatinIME doesn't
        // take a no-break space for a word separator.
        text = text.replace('\u00A0', ' ');
        hidden = false;
        setText(text, clamp(Math.min(cursor, anchor), 0, text.length()),
                clamp(Math.max(cursor, anchor), 0, text.length()));
        notifySelectionChanged();
    }

    /**
     * The field lost focus, or the page left. Nothing carries over: WebKit reports the next field from scratch, and
     * WPEInputMethodContextAndroid forgets its preedit, since WebKit ignores a preedit while no field is focused.
     */
    void reset() {
        forgetText();
        clearPreedit();
        notifiedSelection = null;
        batchDepth = 0;
    }

    /**
     * A field got focus. WebKit reports the text of the field before it tells the focus, and may not report it again
     * until it changes, so the text is kept. The preedit is not: WPEInputMethodContextAndroid forgets it.
     */
    void onFieldFocused() {
        clearPreedit();
        notifiedSelection = null;
        batchDepth = 0;
    }

    /** The input method starts a batch of edits. Batches nest. */
    void beginBatchEdit() { batchDepth++; }

    /** The input method ends a batch of edits. Returns whether a batch is still open. */
    boolean endBatchEdit() {
        if (batchDepth == 0)
            return false;
        batchDepth--;
        notifySelectionChanged();
        return batchDepth > 0;
    }

    /** WebKit ended the composition itself. Its report says what the field has now. */
    void onPreeditReset() {
        if (preedit == null)
            return;
        clearPreedit();
        notifySelectionChanged();
    }

    boolean commitText(@Nullable CharSequence text, int newCursorPosition) {
        return send(() -> commitTextNow(text, newCursorPosition));
    }

    private boolean commitTextNow(@Nullable CharSequence text, int newCursorPosition) {
        String newText = text != null ? text.toString() : "";
        // WebKit's commit replaces the preedit, or the selection when nothing is being composed. It ignores an empty
        // commit then, so a selection is deleted instead.
        if (preedit == null && newText.isEmpty()) {
            if (!hidden && selectionEnd > selectionStart)
                target.deleteSurrounding(0, selectionEnd - selectionStart);
            return true;
        }
        // The report comes back while the commit is sent, without the preedit.
        clearPreedit();
        // newCursorPosition is not followed: WebKit leaves the cursor after the committed text.
        target.commitText(newText);
        return true;
    }

    boolean setComposingText(@Nullable CharSequence text, int newCursorPosition) {
        return send(() -> setComposingTextNow(text, newCursorPosition));
    }

    private boolean setComposingTextNow(@Nullable CharSequence text, int newCursorPosition) {
        String newText = text != null ? text.toString() : "";
        // An empty preedit is only kept while composing, as WPEInputMethodContextAndroid does.
        if (preedit == null && newText.isEmpty())
            return true;
        int cursor = preeditCursorOffset(newText.length(), newCursorPosition);
        // A new composition replaces the selection: WebKit reports the field without it while the preedit is sent.
        preedit = newText;
        preeditCursor = cursor;
        target.setPreedit(newText, cursor);
        return true;
    }

    /**
     * Composes over text that is already in the field, as input methods do to resume a word. The text is taken out
     * of the field and shown again as the preedit, since WebKit can't turn text into a composition. The positions
     * are in the text the input method sees, with the composing text in it.
     */
    boolean setComposingRegion(int start, int end) {
        return send(() -> setComposingRegionNow(start, end));
    }

    private boolean setComposingRegionNow(int start, int end) {
        int regionStart = Math.min(start, end);
        int regionEnd = Math.max(start, end);
        if (regionStart == regionEnd)
            return finishComposingText();
        if (isComposing())
            return regionStart == getComposingStart() && regionEnd == getComposingEnd();
        // Without the text there is nothing to compose over, and a selection would be replaced by the composition.
        if (hidden || regionStart < 0 || regionEnd > text.length() || selectionStart != selectionEnd)
            return false;

        String word = text.substring(regionStart, regionEnd);
        int cursor = clamp(selectionStart - regionStart, 0, word.length());
        target.deleteSurrounding(regionStart - selectionStart, word.length());
        preedit = word;
        preeditCursor = cursor;
        target.setPreedit(word, cursor);
        return true;
    }

    /**
     * Replaces text in the field, as BaseInputConnection.replaceText() does. The positions are in the text the input
     * method sees. A range is composed over and the replacement committed. Inserting only works at the cursor, since
     * there is no way to commit anywhere else.
     */
    boolean replaceText(int start, int end, @Nullable CharSequence text) {
        return send(() -> replaceTextNow(start, end, text));
    }

    private boolean replaceTextNow(int start, int end, @Nullable CharSequence text) {
        if (start != end)
            return setComposingRegion(start, end) && commitText(text, 1);
        if (hidden || isComposing() || start != selectionStart || selectionStart != selectionEnd)
            return false;
        return commitText(text, 1);
    }

    boolean finishComposingText() {
        return send(() -> finishComposingTextNow());
    }

    private boolean finishComposingTextNow() {
        // WebKit commits the preedit text, and reports it while the preedit is finished.
        clearPreedit();
        target.finishPreedit();
        return true;
    }

    boolean deleteSurroundingText(int beforeLength, int afterLength) {
        return send(() -> deleteSurroundingTextNow(beforeLength, afterLength));
    }

    private boolean deleteSurroundingTextNow(int beforeLength, int afterLength) {
        // Without the text, or while composing, the offsets can't be worked out: WebKit counts them from its caret,
        // which is inside the composition, and the report leaves the composition out. Send them as asked.
        if (hidden || isComposing()) {
            if (beforeLength > 0)
                target.deleteSurrounding(-beforeLength, beforeLength);
            if (afterLength > 0)
                target.deleteSurrounding(0, afterLength);
            return true;
        }

        // Only delete what is there, like BaseInputConnection. WebKit ignores a delete that starts before the
        // beginning of the field.
        int before = clamp(beforeLength, 0, selectionStart);
        int after = clamp(afterLength, 0, text.length() - selectionEnd);
        if (before == 0 && after == 0)
            return true;

        // WebKit counts the offset from the start of the selection, and replaces the selection with the range it
        // deletes. So delete the text after the selection first, while the start of the selection still says where
        // that is. The selection is not kept, unlike what Android asks: the cursor ends up where text was deleted.
        int start = selectionStart;
        int end = selectionEnd;
        int cursor = start;
        if (after > 0) {
            target.deleteSurrounding(end - start, after);
            cursor = end;
        }
        if (before > 0)
            target.deleteSurrounding(start - before - cursor, before);
        return true;
    }

    boolean setSelection(int start, int end) {
        return send(() -> setSelectionNow(start, end));
    }

    private boolean setSelectionNow(int start, int end) {
        if (hidden)
            return true;
        // Like BaseInputConnection, ignore positions outside the text.
        String text = getText();
        if (start < 0 || end < 0 || start > text.length() || end > text.length())
            return true;
        if (Math.min(start, end) == getSelectionStart() && Math.max(start, end) == getSelectionEnd())
            return true;
        // WebKit removes the preedit first, and the input method would have to send it again.
        if (isComposing())
            return false;
        target.setSelection(start - selectionStart, end - selectionStart);
        return true;
    }

    boolean deleteSurroundingTextInCodePoints(int beforeLength, int afterLength) {
        // Without the text, code points can't be told from Java chars.
        if (hidden)
            return deleteSurroundingText(beforeLength, afterLength);
        // Counted in the text the input method sees, which has the composing text in it.
        String text = getText();
        int start = getSelectionStart();
        int end = getSelectionEnd();
        int before = clamp(beforeLength, 0, text.codePointCount(0, start));
        int after = clamp(afterLength, 0, text.codePointCount(end, text.length()));
        return deleteSurroundingText(start - text.offsetByCodePoints(start, -before),
                                     text.offsetByCodePoints(end, after) - end);
    }

    /**
     * Turns InputConnection's newCursorPosition into an offset in the preedit. A positive one is at or after the end
     * of the composing text, any other at or before its start, and WebKit keeps the caret inside the preedit, so the
     * caret ends up at the nearest end.
     */
    private static int preeditCursorOffset(int length, int newCursorPosition) {
        return newCursorPosition > 0 ? length : 0;
    }

    private interface Edit {
        boolean send();
    }

    // Sends an edit, possibly made of others, as a batch: the input method is told where the selection is once it is
    // sent.
    private boolean send(@NonNull Edit edit) {
        beginBatchEdit();
        try {
            return edit.send();
        } finally {
            endBatchEdit();
        }
    }

    private boolean isComposing() { return preedit != null && !preedit.isEmpty(); }

    private void clearPreedit() {
        preedit = null;
        preeditCursor = 0;
    }

    private void forgetText() {
        hidden = true;
        setText("", 0, 0);
    }

    private void setText(@NonNull String text, int selectionStart, int selectionEnd) {
        this.text = text;
        this.selectionStart = selectionStart;
        this.selectionEnd = selectionEnd;
    }

    private void notifySelectionChanged() {
        if (hidden || batchDepth > 0)
            return;
        int[] selection = {getSelectionStart(), getSelectionEnd(), getComposingStart(), getComposingEnd()};
        if (java.util.Arrays.equals(selection, notifiedSelection))
            return;
        notifiedSelection = selection;
        selectionListener.onSelectionChanged(selection[0], selection[1], selection[2], selection[3]);
    }

    private static int clamp(int value, int min, int max) { return Math.max(min, Math.min(value, max)); }
}
