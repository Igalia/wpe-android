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

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ImeEditorTest {
    /**
     * Does what WebKit does with the editor's calls, and reports the field back from inside each call, without the
     * preedit, as WebKit does. Like WebKit, it doesn't report a field that is the same as the last one it reported.
     */
    private final class FakeWebKit implements ImeEditor.Target {
        // What the editor sent, as "commit:<text>", "delete:<offset>,<count>", "select:<start>,<end>",
        // "preedit:<text>,<cursor>" and "finish".
        final List<String> sent = new ArrayList<>();
        // The page puts back the old value after every edit, as a full <input maxlength> does.
        boolean pageRejectsEdits = false;
        // A password field: the reports have no text.
        boolean hidden = false;

        String text = "";
        int selectionStart = 0;
        int selectionEnd = 0;
        @Nullable
        String preedit = null;
        @Nullable
        String reported = null;

        // The page or the user changes the field.
        void setField(@NonNull String text, int selectionStart, int selectionEnd) {
            this.text = text;
            this.selectionStart = selectionStart;
            this.selectionEnd = selectionEnd;
            report();
        }

        @Override
        public void commitText(@NonNull String text) {
            sent.add("commit:" + text);
            preedit = null;
            replaceSelection(text);
        }

        @Override
        public void deleteSurrounding(int offset, int count) {
            sent.add("delete:" + offset + "," + count);
            // Not modelled: the offset counts from the caret in the preedit.
            if (preedit != null)
                return;
            int start = selectionStart + offset;
            if (start < 0)
                return;
            selectionStart = start;
            selectionEnd = Math.min(start + count, text.length());
            replaceSelection("");
        }

        @Override
        public void setSelection(int start, int end) {
            sent.add("select:" + start + "," + end);
            int base = selectionStart;
            preedit = null;
            selectionStart = clamp(base + Math.min(start, end));
            selectionEnd = clamp(base + Math.max(start, end));
            report();
        }

        @Override
        public void setPreedit(@NonNull String text, int cursorOffset) {
            sent.add("preedit:" + text + "," + cursorOffset);
            if (preedit == null && selectionEnd > selectionStart) {
                this.text = this.text.substring(0, selectionStart) + this.text.substring(selectionEnd);
                selectionEnd = selectionStart;
            }
            preedit = text;
            report();
        }

        @Override
        public void finishPreedit() {
            sent.add("finish");
            String committed = preedit;
            preedit = null;
            if (committed != null)
                replaceSelection(committed);
        }

        private void replaceSelection(@NonNull String inserted) {
            if (pageRejectsEdits) {
                report();
                return;
            }
            text = text.substring(0, selectionStart) + inserted + text.substring(selectionEnd);
            selectionStart += inserted.length();
            selectionEnd = selectionStart;
            report();
        }

        private void report() {
            String report = hidden ? "hidden" : text + "|" + selectionStart + "," + selectionEnd;
            if (report.equals(reported))
                return;
            reported = report;
            if (hidden)
                editor.onSurroundingChanged(null, 0, 0);
            else
                editor.onSurroundingChanged(text, selectionEnd, selectionStart);
        }

        private int clamp(int position) { return Math.max(0, Math.min(position, text.length())); }
    }

    private final FakeWebKit webKit = new FakeWebKit();
    // What the input method was told, as "<selection start>,<end> composing <start>,<end>".
    private final List<String> selectionUpdates = new ArrayList<>();
    private ImeEditor editor;

    @Before
    public void setUp() {
        editor = new ImeEditor(webKit, (selectionStart, selectionEnd, composingStart, composingEnd) -> {
            selectionUpdates.add(selectionStart + "," + selectionEnd + " composing " + composingStart + "," +
                                 composingEnd);
        });
        // A focused empty field.
        webKit.setField("", 0, 0);
        selectionUpdates.clear();
    }

    private void setField(String text, int selectionStart, int selectionEnd) {
        webKit.setField(text, selectionStart, selectionEnd);
        webKit.sent.clear();
        selectionUpdates.clear();
    }

    private void assertSent(String... expected) {
        assertEquals(Arrays.asList(expected), webKit.sent);
        webKit.sent.clear();
    }

    private void assertSelectionUpdates(String... expected) {
        assertEquals(Arrays.asList(expected), selectionUpdates);
        selectionUpdates.clear();
    }

    // The field as the input method sees it, with the composing text in it.
    private void assertState(String text, int selectionStart, int selectionEnd) {
        assertEquals(text, editor.getText());
        assertEquals(selectionStart, editor.getSelectionStart());
        assertEquals(selectionEnd, editor.getSelectionEnd());
    }

    private void assertComposing(int start, int end) {
        assertEquals(start, editor.getComposingStart());
        assertEquals(end, editor.getComposingEnd());
    }

    @Test
    public void testComposingTextIsAPreedit() {
        setField("ab", 2, 2);
        editor.setComposingText("h", 1);
        editor.setComposingText("he", 1);
        assertSent("preedit:h,1", "preedit:he,2");
        assertState("abhe", 4, 4);
        assertComposing(2, 4);
        assertSelectionUpdates("3,3 composing 2,3", "4,4 composing 2,4");
    }

    @Test
    public void testReportLeavesOutThePreedit() {
        // WebKit reports the field without the composition, with the cursor at its start.
        editor.setComposingText("xy", 1);
        webKit.setField("ab", 1, 1);
        assertState("axyb", 3, 3);
        assertComposing(1, 3);
    }

    @Test
    public void testPreeditCursor() {
        editor.setComposingText("abc", 0);
        assertSent("preedit:abc,0");
        assertState("abc", 0, 0);
        editor.setComposingText("abc", -5);
        editor.setComposingText("abc", 5);
        assertSent("preedit:abc,0", "preedit:abc,3");
    }

    @Test
    public void testCommitWhileComposingReplacesThePreedit() {
        setField("ab", 2, 2);
        editor.setComposingText("hel", 1);
        editor.commitText("hello", 1);
        assertSent("preedit:hel,3", "commit:hello");
        assertState("abhello", 7, 7);
        assertComposing(-1, -1);

        editor.setComposingText("x", 1);
        editor.commitText("", 1);
        assertSent("preedit:x,1", "commit:");
        assertState("abhello", 7, 7);
    }

    @Test
    public void testFinishComposingTextKeepsTheText() {
        editor.setComposingText("hi", 0);
        editor.finishComposingText();
        assertSent("preedit:hi,0", "finish");
        // WebKit leaves the cursor after the committed text.
        assertState("hi", 2, 2);
        assertSelectionUpdates("0,0 composing 0,2", "2,2 composing -1,-1");
    }

    @Test
    public void testEmptyComposingText() {
        // Like WPEInputMethodContextAndroid: an empty preedit doesn't start a composition, but it is kept during one.
        editor.setComposingText("", 1);
        assertSent();
        editor.setComposingText("a", 1);
        editor.setComposingText("", 1);
        assertSent("preedit:a,1", "preedit:,0");
        assertComposing(-1, -1);
        editor.finishComposingText();
        assertSent("finish");
        assertState("", 0, 0);
    }

    @Test
    public void testPreeditReplacesTheSelection() {
        setField("hello", 1, 4);
        editor.setComposingText("i", 1);
        assertState("hio", 2, 2);
        assertComposing(1, 2);
    }

    @Test
    public void testCommitReplacesTheSelection() {
        setField("hello", 1, 4);
        editor.commitText("i", 1);
        assertSent("commit:i");
        assertState("hio", 2, 2);

        setField("hio", 0, 3);
        editor.commitText("", 1);
        assertSent("delete:0,3");
        assertState("", 0, 0);
    }

    @Test
    public void testTheTextIsWhatWebKitReports() {
        // WebKit reports each edit from inside the call that makes it: LatinIME commits a word, then a space, and
        // starts the next word, and sees each edit in the text at once.
        editor.setComposingText("hello", 1);
        editor.commitText("hello", 1);
        assertState("hello", 5, 5);
        editor.commitText(" ", 1);
        assertState("hello ", 6, 6);
        editor.setComposingText("w", 1);
        assertState("hello w", 7, 7);
        assertComposing(6, 7);
    }

    @Test
    public void testOneSelectionUpdatePerEdit() {
        // A delete around a selection is two deletes, and WebKit reports each. The input method takes any update it
        // doesn't expect for the user moving the cursor.
        setField("hello", 1, 4);
        editor.deleteSurroundingText(1, 1);
        assertSent("delete:3,1", "delete:-4,1");
        assertState("ell", 0, 0);
        assertSelectionUpdates("0,0 composing -1,-1");
    }

    @Test
    public void testOneSelectionUpdatePerBatchEdit() {
        // Gboard's autocorrection: the corrected word and a space, in one batch.
        editor.setComposingText("hello", 1);
        selectionUpdates.clear();
        editor.beginBatchEdit();
        editor.commitText("Hello", 1);
        editor.beginBatchEdit();
        editor.commitText(" ", 1);
        assertTrue("The outer batch is still open", editor.endBatchEdit());
        assertSelectionUpdates();
        assertState("Hello ", 6, 6);
        assertFalse(editor.endBatchEdit());
        assertSelectionUpdates("6,6 composing -1,-1");
        assertFalse("No batch is open", editor.endBatchEdit());
    }

    @Test
    public void testPageChangeDuringABatchEditIsToldAtItsEnd() {
        editor.beginBatchEdit();
        webKit.setField("abc", 3, 3);
        assertState("abc", 3, 3);
        assertSelectionUpdates();
        editor.endBatchEdit();
        assertSelectionUpdates("3,3 composing -1,-1");
    }

    @Test
    public void testFocusChangeEndsTheBatchEdits() {
        editor.beginBatchEdit();
        editor.reset();
        webKit.reported = null;
        webKit.setField("abc", 3, 3);
        assertSelectionUpdates("3,3 composing -1,-1");
        assertFalse(editor.endBatchEdit());
    }

    @Test
    public void testRejectedEditLeavesTheText() {
        // <input maxlength=3>: the page rejects the "d", and WebKit reports nothing new.
        setField("abc", 3, 3);
        webKit.pageRejectsEdits = true;
        editor.commitText("d", 1);
        assertSent("commit:d");
        assertState("abc", 3, 3);
        assertSelectionUpdates();
    }

    @Test
    public void testPageChangesTheField() {
        setField("abc", 3, 3);
        webKit.setField("[abc]", 5, 5);
        assertState("[abc]", 5, 5);
        assertSelectionUpdates("5,5 composing -1,-1");
    }

    @Test
    public void testNoBreakSpaceIsReportedAsASpace() {
        // A space typed at the end of a contenteditable element.
        webKit.setField("hello ", 6, 6);
        assertState("hello ", 6, 6);
    }

    @Test
    public void testResetForgetsTheField() {
        setField("abc", 3, 3);
        editor.setComposingText("e", 1);
        editor.reset();
        assertState("", 0, 0);
        assertComposing(-1, -1);
        assertFalse(editor.isTextKnown());
    }

    @Test
    public void testFocusKeepsTheTextWebKitReportedBeforeIt() {
        // WebKit reports the newly focused field, then tells the focus. An empty field is known to be empty.
        setField("abc", 3, 3);
        editor.setComposingText("d", 1);
        editor.reset();
        webKit.preedit = null;
        webKit.reported = null;
        webKit.setField("", 0, 0);
        selectionUpdates.clear();
        editor.onFieldFocused();
        assertTrue(editor.isTextKnown());
        assertState("", 0, 0);
        assertComposing(-1, -1);
    }

    @Test
    public void testPreeditResetKeepsTheText() {
        // WebKit ended the composition itself and kept its text: its report says what the field has.
        setField("abc", 3, 3);
        editor.setComposingText("d", 1);
        webKit.preedit = null;
        webKit.setField("abcd", 4, 4);
        editor.onPreeditReset();
        assertComposing(-1, -1);
        assertState("abcd", 4, 4);
        assertEquals("4,4 composing -1,-1", selectionUpdates.get(selectionUpdates.size() - 1));
    }

    @Test
    public void testTextIsUnknownUntilWebKitReportsIt() {
        // After a focus change, WebKit may not report the text until it changes: it drops reports while no field
        // is focused, and doesn't send one that is the same as the last. Until then, edits are sent as they come.
        setField("x", 1, 1);
        editor.reset();
        assertFalse(editor.isTextKnown());

        editor.commitText("a", 1);
        assertSent("commit:a");
        assertState("xa", 2, 2);
        assertTrue(editor.isTextKnown());
    }

    @Test
    public void testHiddenFieldSendsEditsAsTheyCome() {
        // A password field: the reports are all null, and the input method is told nothing.
        webKit.hidden = true;
        webKit.setField("", 0, 0);
        selectionUpdates.clear();
        editor.setComposingText("p", 1);
        editor.commitText("pa", 1);
        editor.setComposingText("s", 1);
        editor.finishComposingText();
        assertSent("preedit:p,1", "commit:pa", "preedit:s,1", "finish");
        assertState("", 0, 0);
        assertFalse(editor.isTextKnown());
        assertSelectionUpdates();
    }

    @Test
    public void testFieldThatStopsHidingItsTextIsTrackedAgain() {
        setField("abc", 3, 3);
        editor.onSurroundingChanged(null, 0, 0);
        assertState("", 0, 0);

        webKit.reported = null;
        webKit.setField("abc", 3, 3);
        editor.commitText("d", 1);
        assertState("abcd", 4, 4);
    }

    @Test
    public void testDeleteAroundTheCursor() {
        setField("abcd", 2, 2);
        editor.deleteSurroundingText(1, 1);
        assertSent("delete:0,1", "delete:-1,1");
        assertState("ad", 1, 1);
    }

    @Test
    public void testDeleteIsClampedToTheText() {
        // WebKit would ignore a delete that starts before the field.
        setField("ab", 1, 1);
        editor.deleteSurroundingText(5, 5);
        assertSent("delete:0,1", "delete:-1,1");
        assertState("", 0, 0);
    }

    @Test
    public void testDeleteWithNothingToDeleteSendsNothing() {
        setField("ab", 0, 0);
        editor.deleteSurroundingText(1, 0);
        assertSent();
    }

    @Test
    public void testDeleteAroundASelection() {
        // The text after the selection goes first, at an offset from the start of the selection. That collapses
        // the selection at its end, so the text before it is then deleted from there.
        setField("abcdef", 2, 4);
        editor.deleteSurroundingText(1, 1);
        assertSent("delete:2,1", "delete:-3,1");
        assertState("acdf", 1, 1);

        setField("acdf", 1, 3);
        editor.deleteSurroundingText(1, 0);
        assertSent("delete:-1,1");
        assertState("cdf", 0, 0);

        setField("cdf", 0, 2);
        editor.deleteSurroundingText(0, 1);
        assertSent("delete:2,1");
        assertState("cd", 2, 2);
    }

    @Test
    public void testDeleteInCodePoints() {
        // "a" followed by U+1F600, two Java chars.
        setField("a😀b", 3, 3);
        editor.deleteSurroundingTextInCodePoints(1, 5);
        assertSent("delete:0,1", "delete:-2,2");
        assertState("a", 1, 1);
    }

    @Test
    public void testDeleteAfterTheComposingTextWasEmptied() {
        // Backspace over the last letter of the word, then over the space before it. WebKit ended the composition
        // when it got an empty one.
        setField("hola ", 5, 5);
        editor.setComposingText("m", 1);
        editor.setComposingText("", 1);
        webKit.preedit = null;
        webKit.sent.clear();
        editor.deleteSurroundingText(1, 0);
        assertSent("delete:-1,1");
        assertState("hola", 4, 4);
    }

    @Test
    public void testDeleteWhileComposingIsSentAsAsked() {
        setField("ab", 2, 2);
        editor.setComposingText("c", 1);
        webKit.sent.clear();
        editor.deleteSurroundingText(5, 1);
        assertSent("delete:-5,5", "delete:0,1");
        // Counted around the cursor in the composing text.
        editor.setComposingText("😀", 1);
        webKit.sent.clear();
        editor.deleteSurroundingTextInCodePoints(2, 0);
        assertSent("delete:-3,3");
    }

    @Test
    public void testHiddenFieldDeletesAsAsked() {
        // Nothing to clamp to: WebKit gets what the input method asked for.
        webKit.hidden = true;
        webKit.setField("", 0, 0);
        editor.deleteSurroundingText(1, 0);
        assertSent("delete:-1,1");
        editor.deleteSurroundingTextInCodePoints(2, 1);
        assertSent("delete:-2,2", "delete:0,1");
    }

    @Test
    public void testTextAroundTheSelection() {
        setField("hello world", 6, 8);
        assertEquals("hello ", editor.getTextBeforeCursor(10));
        assertEquals("lo ", editor.getTextBeforeCursor(3));
        assertEquals("wo", editor.getSelectedText());
        assertEquals("rl", editor.getTextAfterCursor(2));
        assertEquals("rld", editor.getTextAfterCursor(10));

        setField("hello world", 5, 5);
        assertNull(editor.getSelectedText());
        assertEquals("", editor.getTextBeforeCursor(0));
    }

    @Test
    public void testTextAroundTheCursorHasTheComposingText() {
        setField("hello ", 6, 6);
        editor.setComposingText("wor", 1);
        assertEquals("hello wor", editor.getTextBeforeCursor(20));
        editor.setComposingText("wor", 0);
        assertEquals("hello ", editor.getTextBeforeCursor(20));
        assertEquals("wor", editor.getTextAfterCursor(20));
    }

    @Test
    public void testComposingRegionOverAnExistingWord() {
        // The cursor is in "world", and the input method resumes composing it.
        setField("hello world", 8, 8);
        assertTrue(editor.setComposingRegion(6, 11));
        assertSent("delete:-2,5", "preedit:world,2");
        assertState("hello world", 8, 8);
        assertComposing(6, 11);
        assertSelectionUpdates("8,8 composing 6,11");

        editor.setComposingText("worlds", 1);
        editor.finishComposingText();
        assertSent("preedit:worlds,6", "finish");
        assertState("hello worlds", 12, 12);
    }

    @Test
    public void testComposingRegionAfterACommit() {
        // WebKit has reported the commit by the time it returns, so the word can be resumed at once.
        setField("hello ", 6, 6);
        editor.commitText("w", 1);
        assertTrue(editor.setComposingRegion(6, 7));
        assertSent("commit:w", "delete:-1,1", "preedit:w,1");
        assertComposing(6, 7);
    }

    @Test
    public void testComposingRegionAfterTheComposingTextWasEmptied() {
        setField("hola ", 5, 5);
        editor.setComposingText("m", 1);
        editor.setComposingText("", 1);
        webKit.preedit = null;
        webKit.sent.clear();
        assertTrue(editor.setComposingRegion(0, 4));
        assertSent("delete:-5,4", "preedit:hola,4");
        assertState("hola ", 4, 4);
        assertComposing(0, 4);
    }

    @Test
    public void testReplaceText() {
        // A correction of an earlier word: composed over and replaced.
        setField("teh x", 5, 5);
        assertTrue(editor.replaceText(0, 3, "the"));
        assertSent("delete:-5,3", "preedit:teh,3", "commit:the");
        assertState("the x", 3, 3);
        assertComposing(-1, -1);
    }

    @Test
    public void testReplaceTextInsertsOnlyAtTheCursor() {
        setField("ab", 2, 2);
        assertTrue(editor.replaceText(2, 2, "c"));
        assertSent("commit:c");
        assertState("abc", 3, 3);
        assertFalse(editor.replaceText(1, 1, "x"));
        assertSent();
    }

    @Test
    public void testComposingRegionWhileComposing() {
        setField("ab ", 3, 3);
        editor.setComposingText("cd", 1);
        webKit.sent.clear();
        assertTrue("The region it is composing", editor.setComposingRegion(3, 5));
        assertFalse("Any other region", editor.setComposingRegion(0, 2));
        assertSent();
    }

    @Test
    public void testEmptyComposingRegionFinishesComposing() {
        editor.setComposingText("ab", 1);
        editor.setComposingRegion(1, 1);
        assertSent("preedit:ab,2", "finish");
        assertState("ab", 2, 2);
        assertComposing(-1, -1);
    }

    @Test
    public void testComposingRegionThatCannotBeComposed() {
        setField("hello", 5, 5);
        assertFalse("Out of the text", editor.setComposingRegion(2, 9));
        setField("hello", 1, 3);
        assertFalse("Over a selection", editor.setComposingRegion(0, 5));
        webKit.hidden = true;
        webKit.setField("hello", 1, 1);
        assertFalse("Without the text", editor.setComposingRegion(0, 1));
        assertSent();
    }

    @Test
    public void testSetSelectionMovesTheCursor() {
        // The offsets count from the start of the selection.
        setField("hello", 5, 5);
        assertTrue(editor.setSelection(2, 2));
        assertSent("select:-3,-3");
        assertState("hello", 2, 2);
        assertSelectionUpdates("2,2 composing -1,-1");
    }

    @Test
    public void testSetSelectionSelects() {
        setField("hello", 5, 5);
        assertTrue(editor.setSelection(3, 1));
        assertSent("select:-2,-4");
        assertState("hello", 1, 3);
        assertTrue("Already there", editor.setSelection(1, 3));
        assertTrue("Out of range is ignored", editor.setSelection(1, 9));
        assertSent();
    }

    @Test
    public void testBackspaceWithASelection() {
        // What LatinIME does: move the cursor to the end of the selection, then delete the selection's length
        // before it.
        setField("hello", 1, 4);
        editor.setSelection(4, 4);
        editor.deleteSurroundingText(3, 0);
        assertSent("select:3,3", "delete:-3,3");
        assertState("ho", 1, 1);
    }

    @Test
    public void testSetSelectionWhileComposing() {
        // WebKit's set-selection removes the preedit, so it is refused until WebKit commits it instead.
        setField("ab", 2, 2);
        editor.setComposingText("cd", 1);
        webKit.sent.clear();
        assertTrue("Already there", editor.setSelection(4, 4));
        assertFalse(editor.setSelection(3, 3));
        assertFalse(editor.setSelection(0, 0));
        assertSent();
    }

    @Test
    public void testHiddenFieldIgnoresSetSelection() {
        // Nothing to move the cursor relative to.
        webKit.hidden = true;
        webKit.setField("", 0, 0);
        assertTrue(editor.setSelection(0, 0));
        assertSent();
    }
}
