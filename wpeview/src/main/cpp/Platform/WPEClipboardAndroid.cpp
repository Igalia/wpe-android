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

#include "WPEClipboardAndroid.h"

#include "Logging.h"

// WebKit's clipboard, kept in step with Android's by the Java WPEClipboard through the callbacks. WebKit keeps the
// content that it copies itself, in every format, and reads it back while it is the latest copy. A copy made by another
// app comes with only its formats: WebKit reads its content through the read callback when a page pastes it.
struct _WPEClipboardAndroid {
    WPEClipboard parent;
    WPEClipboardAndroidContentCallback contentCallback;
    WPEClipboardAndroidReadCallback readCallback;
    gpointer callbackUserData;
};

G_DEFINE_FINAL_TYPE(WPEClipboardAndroid, wpe_clipboard_android, WPE_TYPE_CLIPBOARD)

static GBytes* wpeClipboardAndroidRead(WPEClipboard* clipboard, const char* format)
{
    auto* clipboardAndroid = WPE_CLIPBOARD_ANDROID(clipboard);
    if (!clipboardAndroid->readCallback)
        return nullptr;
    return clipboardAndroid->readCallback(format, clipboardAndroid->callbackUserData);
}

static void wpeClipboardAndroidChanged(
    WPEClipboard* clipboard, GPtrArray* formats, gboolean isLocal, WPEClipboardContent* content)
{
    WPE_CLIPBOARD_CLASS(wpe_clipboard_android_parent_class)->changed(clipboard, formats, isLocal, content);

    auto* clipboardAndroid = WPE_CLIPBOARD_ANDROID(clipboard);
    if (isLocal && clipboardAndroid->contentCallback)
        clipboardAndroid->contentCallback(content, clipboardAndroid->callbackUserData);
}

static void wpe_clipboard_android_class_init(WPEClipboardAndroidClass* klass)
{
    WPEClipboardClass* clipboardClass = WPE_CLIPBOARD_CLASS(klass);
    clipboardClass->read = wpeClipboardAndroidRead;
    clipboardClass->changed = wpeClipboardAndroidChanged;
}

static void wpe_clipboard_android_init(WPEClipboardAndroid* clipboard)
{
    UNUSED_PARAM(clipboard);
}

WPEClipboard* wpe_clipboard_android_new(WPEDisplay* display)
{
    return WPE_CLIPBOARD(g_object_new(WPE_TYPE_CLIPBOARD_ANDROID, "display", display, nullptr));
}

void wpe_clipboard_android_set_callbacks(WPEClipboardAndroid* clipboard, WPEClipboardAndroidContentCallback content,
    WPEClipboardAndroidReadCallback read, gpointer userData)
{
    g_return_if_fail(WPE_IS_CLIPBOARD_ANDROID(clipboard));

    clipboard->contentCallback = content;
    clipboard->readCallback = read;
    clipboard->callbackUserData = userData;
}

void wpe_clipboard_android_set_formats(WPEClipboardAndroid* clipboard, const char* const* formats)
{
    g_return_if_fail(WPE_IS_CLIPBOARD_ANDROID(clipboard));

    // WebKit finds a format by its pointer, so the list holds interned strings, and ends with null as WebKit reads it.
    g_autoptr(GPtrArray) formatArray = nullptr;
    if (formats && *formats) {
        formatArray = g_ptr_array_new_null_terminated(4, nullptr, TRUE);
        for (const char* const* format = formats; *format; ++format) {
            // The array takes gpointer, and nothing changes or frees the interned strings in it.
            // NOLINTNEXTLINE(cppcoreguidelines-pro-type-const-cast)
            g_ptr_array_add(formatArray, const_cast<char*>(g_intern_string(*format)));
        }
    }

    WPE_CLIPBOARD_GET_CLASS(clipboard)->changed(WPE_CLIPBOARD(clipboard), formatArray, FALSE, nullptr);
}
