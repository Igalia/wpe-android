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

#pragma once

#include <glib-object.h>
#include <wpe/wpe-platform.h>

G_BEGIN_DECLS

#define WPE_TYPE_CLIPBOARD_ANDROID (wpe_clipboard_android_get_type())
G_DECLARE_FINAL_TYPE(WPEClipboardAndroid, wpe_clipboard_android, WPE, CLIPBOARD_ANDROID, WPEClipboard)

// WebKit copied content of its own, or cleared its clipboard when content is null.
using WPEClipboardAndroidContentCallback = void (*)(WPEClipboardContent* content, gpointer userData);
// A paste reads Android's clip in one of the formats that wpe_clipboard_android_set_formats() gave.
using WPEClipboardAndroidReadCallback = GBytes* (*)(const char* format, gpointer userData);

WPEClipboard* wpe_clipboard_android_new(WPEDisplay* display);

void wpe_clipboard_android_set_callbacks(WPEClipboardAndroid* clipboard, WPEClipboardAndroidContentCallback content,
    WPEClipboardAndroidReadCallback read, gpointer userData);

// Android's clip changed outside WebKit. formats is the null terminated list of formats it can be read in, or null
// when the clipboard is empty or holds nothing that pages can read.
void wpe_clipboard_android_set_formats(WPEClipboardAndroid* clipboard, const char* const* formats);

G_END_DECLS
