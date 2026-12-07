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

#include "JNI/JNI.h"
#include "JNIMappings.h"
#include "Logging.h"
#include "WPEClipboardAndroid.h"

#include <string>
#include <vector>
#include <wpe/wpe-platform.h>

DECLARE_JNI_CLASS_SIGNATURE(JNIWPEClipboard, "org/wpewebkit/wpe/WPEClipboard");

namespace WebKit {

namespace {

    // Ties the clipboard of the display to its Java WPEClipboard, until the Java object is destroyed.
    struct ClipboardBridge {
        WPEClipboardAndroid* clipboard;
        JNI::GlobalRef<JNIWPEClipboard> javaRef;
    };

} // namespace

class JNIWPEClipboardCache;
static const JNIWPEClipboardCache& getJNIWPEClipboardCache();

class JNIWPEClipboardCache final : public JNI::TypedClass<JNIWPEClipboard> {
public:
    JNIWPEClipboardCache()
        : JNI::TypedClass<JNIWPEClipboard>(true)
        , m_setContent(getMethod<void(jstring, jstring)>("setContent"))
        , m_clearContent(getMethod<void()>("clearContent"))
        , m_read(getMethod<jbyteArray(jstring)>("read"))
    {
        registerNativeMethods(JNI::NativeMethod<jlong(jlong)>("nativeInit", nativeInit),
            JNI::NativeMethod<void(jlong)>("nativeDestroy", nativeDestroy),
            JNI::NativeMethod<void(jlong, jstringArray)>("nativeSetFormats", nativeSetFormats));
    }

private:
    static jlong nativeInit(JNIEnv* env, jobject obj, jlong displayPtr)
    {
        auto* clipboard = wpe_display_get_clipboard(JNI::from_jlong<WPEDisplay>(displayPtr));
        if (!WPE_IS_CLIPBOARD_ANDROID(clipboard)) {
            Logging::logError("WPEClipboard: the display has no Android clipboard");
            return 0;
        }

        auto* bridge = new ClipboardBridge {
            WPE_CLIPBOARD_ANDROID(g_object_ref(clipboard)), JNI::GlobalRef<JNIWPEClipboard>(env, obj)};
        wpe_clipboard_android_set_callbacks(bridge->clipboard, onContentChanged, onRead, bridge);
        return reinterpret_cast<jlong>(bridge);
    }

    static void nativeDestroy(JNIEnv*, jobject, jlong bridgePtr)
    {
        auto* bridge = JNI::from_jlong<ClipboardBridge>(bridgePtr);
        wpe_clipboard_android_set_callbacks(bridge->clipboard, nullptr, nullptr, nullptr);
        g_object_unref(bridge->clipboard);
        delete bridge;
    }

    static void nativeSetFormats(JNIEnv* env, jobject, jlong bridgePtr, jstringArray formatArray)
    {
        std::vector<std::string> formats;
        if (formatArray) {
            for (auto format : JNI::ObjectArray<jstring>(formatArray).getReadOnlyContent())
                formats.push_back(JNI::toUTF8(env, format.get()));
        }

        std::vector<const char*> formatPointers;
        formatPointers.reserve(formats.size() + 1);
        for (const auto& format : formats)
            formatPointers.push_back(format.c_str());
        formatPointers.push_back(nullptr);

        wpe_clipboard_android_set_formats(
            JNI::from_jlong<ClipboardBridge>(bridgePtr)->clipboard, formatPointers.data());
    }

    // Android's clip holds plain text and HTML. The other formats of WebKit's content, such as a page's own types,
    // stay in WebKit's own copy.
    static void onContentChanged(WPEClipboardContent* content, gpointer userData)
    {
        auto* bridge = static_cast<ClipboardBridge*>(userData);
        const auto& cache = getJNIWPEClipboardCache();
        if (!content) {
            if (!cache.m_clearContent.invoke(bridge->javaRef.get()))
                Logging::logError("WPEClipboard: cannot clear Android's clip");
            return;
        }

        auto* env = JNI::getCurrentThreadJNIEnv();
        const char* text = wpe_clipboard_content_get_text(content);
        JNI::String jText(text ? JNI::newStringFromUTF8(env, text) : static_cast<jstring>(nullptr));
        std::string html;
        if (auto* bytes = wpe_clipboard_content_get_bytes(content, "text/html")) {
            gsize size = 0;
            const auto* data = static_cast<const char*>(g_bytes_get_data(bytes, &size));
            html.assign(data, size);
        }
        JNI::String jHtml(!html.empty() ? JNI::newStringFromUTF8(env, html.c_str()) : static_cast<jstring>(nullptr));
        if (!cache.m_setContent.invoke(bridge->javaRef.get(), static_cast<jstring>(jText), static_cast<jstring>(jHtml)))
            Logging::logError("WPEClipboard: cannot set Android's clip");
    }

    static GBytes* onRead(const char* format, gpointer userData)
    {
        auto* bridge = static_cast<ClipboardBridge*>(userData);
        auto* env = JNI::getCurrentThreadJNIEnv();
        JNI::String jFormat(format);
        auto data = getJNIWPEClipboardCache().m_read.invoke(bridge->javaRef.get(), static_cast<jstring>(jFormat));
        if (!data)
            return nullptr;

        const jsize size = env->GetArrayLength(data.get());
        auto* copy = static_cast<jbyte*>(g_malloc(size));
        env->GetByteArrayRegion(data.get(), 0, size, copy);
        return g_bytes_new_take(copy, size);
    }

    // NOLINTBEGIN(cppcoreguidelines-avoid-const-or-ref-data-members)
    const JNI::Method<void(jstring, jstring)> m_setContent;
    const JNI::Method<void()> m_clearContent;
    const JNI::Method<jbyteArray(jstring)> m_read;
    // NOLINTEND(cppcoreguidelines-avoid-const-or-ref-data-members)
};

static const JNIWPEClipboardCache& getJNIWPEClipboardCache()
{
    static const JNIWPEClipboardCache s_singleton;
    return s_singleton;
}

void configureWPEClipboardJNIMappings()
{
    getJNIWPEClipboardCache();
}

} // namespace WebKit
