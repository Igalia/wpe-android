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

#include <wpe/webkit.h>

DECLARE_JNI_CLASS_SIGNATURE(JNIWebKitSettings, "org/wpewebkit/wpe/WebKitSettings");

namespace WebKit {

class JNIWebKitSettingsCache final : public JNI::TypedClass<JNIWebKitSettings> {
public:
    JNIWebKitSettingsCache()
        : JNI::TypedClass<JNIWebKitSettings>(true)
    {
        registerNativeMethods(JNI::NativeMethod<jlong()>("nativeInit", nativeInit),
            JNI::NativeMethod<void(jlong)>("nativeDestroy", nativeDestroy),
            JNI::NativeMethod<jstring(jlong)>("nativeGetUserAgentString", nativeGetUserAgentString),
            JNI::NativeMethod<void(jlong, jstring)>("nativeSetUserAgentString", nativeSetUserAgentString),
            JNI::NativeMethod<jboolean(jlong)>(
                "nativeGetMediaPlaybackRequiresUserGesture", nativeGetMediaPlaybackRequiresUserGesture),
            JNI::NativeMethod<void(jlong, jboolean)>(
                "nativeSetMediaPlaybackRequiresUserGesture", nativeSetMediaPlaybackRequiresUserGesture),
            JNI::NativeMethod<jboolean(jlong)>(
                "nativeGetAllowUniversalAccessFromFileURLs", nativeGetAllowUniversalAccessFromFileURLs),
            JNI::NativeMethod<void(jlong, jboolean)>(
                "nativeSetAllowUniversalAccessFromFileURLs", nativeSetAllowUniversalAccessFromFileURLs),
            JNI::NativeMethod<jboolean(jlong)>(
                "nativeGetAllowFileAccessFromFileURLs", nativeGetAllowFileAccessFromFileURLs),
            JNI::NativeMethod<void(jlong, jboolean)>(
                "nativeSetAllowFileAccessFromFileURLs", nativeSetAllowFileAccessFromFileURLs),
            JNI::NativeMethod<jboolean(jlong)>("nativeGetDeveloperExtrasEnabled", nativeGetDeveloperExtrasEnabled),
            JNI::NativeMethod<void(jlong, jboolean)>(
                "nativeSetDeveloperExtrasEnabled", nativeSetDeveloperExtrasEnabled),
            JNI::NativeMethod<jboolean(jlong)>("nativeGetLoginFormAutofillEnabled", nativeGetLoginFormAutofillEnabled),
            JNI::NativeMethod<void(jlong, jboolean)>(
                "nativeSetLoginFormAutofillEnabled", nativeSetLoginFormAutofillEnabled),
            JNI::NativeMethod<jboolean(jlong)>("nativeGetMetaViewportEnabled", nativeGetMetaViewportEnabled),
            JNI::NativeMethod<void(jlong, jboolean)>("nativeSetMetaViewportEnabled", nativeSetMetaViewportEnabled),
            JNI::NativeMethod<jboolean(jlong)>("nativeGetDisableWebSecurity", nativeGetDisableWebSecurity),
            JNI::NativeMethod<void(jlong, jboolean)>("nativeSetDisableWebSecurity", nativeSetDisableWebSecurity),
            JNI::NativeMethod<jboolean(jlong)>(
                "nativeGetAudiblePlaybackRequiresPageVisibility", nativeGetAudiblePlaybackRequiresPageVisibility),
            JNI::NativeMethod<void(jlong, jboolean)>(
                "nativeSetAudiblePlaybackRequiresPageVisibility", nativeSetAudiblePlaybackRequiresPageVisibility),
            JNI::NativeMethod<jboolean(jlong)>("nativeGetZoomTextOnly", nativeGetZoomTextOnly),
            JNI::NativeMethod<void(jlong, jboolean)>("nativeSetZoomTextOnly", nativeSetZoomTextOnly),
            JNI::NativeMethod<jboolean(jlong)>(
                "nativeGetMockCaptureDevicesEnabled", nativeGetMockCaptureDevicesEnabled),
            JNI::NativeMethod<void(jlong, jboolean)>(
                "nativeSetMockCaptureDevicesEnabled", nativeSetMockCaptureDevicesEnabled));
    }

private:
    static jlong nativeInit(JNIEnv*, jobject)
    {
        auto* settings = webkit_settings_new();

        // WPEView does not show the notifications of service workers yet: WebKit would send them to a notification
        // service of desktop systems, which Android does not have, and resolve the page's promise as if they showed.
        // Without the feature, pages find registration.showNotification() missing, as it is, and those that check
        // for it can show their notifications with new Notification() instead.
        static WebKitFeature* const notificationEvent = findFeature("NotificationEvent");
        if (notificationEvent)
            webkit_settings_set_feature_enabled(settings, notificationEvent, FALSE);

        // WebKit captures the screen through a desktop portal, which Android does not have: pages find
        // getDisplayMedia() missing, as it is, rather than one that can only refuse.
        static WebKitFeature* const screenCapture = findFeature("ScreenCapture");
        if (screenCapture)
            webkit_settings_set_feature_enabled(settings, screenCapture, FALSE);

        return reinterpret_cast<jlong>(settings);
    }

    // A WebKit preference, kept for the life of the process, or null if WebKit has none of that name.
    static WebKitFeature* findFeature(const char* name)
    {
        g_autoptr(WebKitFeatureList) features = webkit_settings_get_all_features();
        WebKitFeature* found = webkit_feature_list_find(features, name);
        if (!found) {
            Logging::logError("WebKitSettings: WebKit has no %s feature", name);
            return nullptr;
        }
        return webkit_feature_ref(found);
    }

    static void nativeDestroy(JNIEnv*, jobject, jlong settingsPtr)
    {
        g_object_unref(JNI::from_jlong<WebKitSettings>(settingsPtr));
    }

    static jstring nativeGetUserAgentString(JNIEnv* env, jobject, jlong settingsPtr)
    {
        // Not a JNI::String: it deletes its reference when it goes away, before Java gets the result.
        const char* userAgent = webkit_settings_get_user_agent(JNI::from_jlong<WebKitSettings>(settingsPtr));
        return userAgent ? env->NewStringUTF(userAgent) : nullptr;
    }

    static void nativeSetUserAgentString(JNIEnv*, jobject, jlong settingsPtr, jstring userAgent)
    {
        webkit_settings_set_user_agent(
            JNI::from_jlong<WebKitSettings>(settingsPtr), JNI::String(userAgent).getContent().get());
    }

// NOLINTBEGIN(cppcoreguidelines-macro-usage)
#define DEFINE_BOOL_SETTER_GETTER(NativeName, WebKitName)                                                              \
    static jboolean nativeGet##NativeName(JNIEnv*, jobject, jlong settingsPtr)                                         \
    {                                                                                                                  \
        return static_cast<jboolean>(webkit_settings_get_##WebKitName(JNI::from_jlong<WebKitSettings>(settingsPtr)));  \
    }                                                                                                                  \
    static void nativeSet##NativeName(JNIEnv*, jobject, jlong settingsPtr, jboolean flag)                              \
    {                                                                                                                  \
        webkit_settings_set_##WebKitName(JNI::from_jlong<WebKitSettings>(settingsPtr), static_cast<gboolean>(flag));   \
    }

    DEFINE_BOOL_SETTER_GETTER(MediaPlaybackRequiresUserGesture, media_playback_requires_user_gesture)
    DEFINE_BOOL_SETTER_GETTER(AllowUniversalAccessFromFileURLs, allow_universal_access_from_file_urls)
    DEFINE_BOOL_SETTER_GETTER(AllowFileAccessFromFileURLs, allow_file_access_from_file_urls)
    DEFINE_BOOL_SETTER_GETTER(DeveloperExtrasEnabled, enable_developer_extras)
    DEFINE_BOOL_SETTER_GETTER(DisableWebSecurity, disable_web_security)
    DEFINE_BOOL_SETTER_GETTER(ZoomTextOnly, zoom_text_only)
    DEFINE_BOOL_SETTER_GETTER(LoginFormAutofillEnabled, enable_login_form_autofill)
    DEFINE_BOOL_SETTER_GETTER(MetaViewportEnabled, enable_meta_viewport)
    // WebKit's own cameras and microphones, which draw a test picture and sound, for tests on devices without any.
    DEFINE_BOOL_SETTER_GETTER(MockCaptureDevicesEnabled, enable_mock_capture_devices)

#undef DEFINE_BOOL_SETTER_GETTER
    // NOLINTEND(cppcoreguidelines-macro-usage)

    // A WebKit preference for embedders, without a webkit_settings function of its own: WebKit pauses the
    // audible media of a hidden page, resumes it when the page is shown, and does not let a hidden page start it.
    static WebKitFeature* requiresPageVisibilityToPlayAudio()
    {
        static WebKitFeature* const feature = findFeature("RequiresPageVisibilityToPlayAudio");
        return feature;
    }

    static jboolean nativeGetAudiblePlaybackRequiresPageVisibility(JNIEnv*, jobject, jlong settingsPtr)
    {
        WebKitFeature* feature = requiresPageVisibilityToPlayAudio();
        return static_cast<jboolean>(
            feature && webkit_settings_get_feature_enabled(JNI::from_jlong<WebKitSettings>(settingsPtr), feature));
    }

    static void nativeSetAudiblePlaybackRequiresPageVisibility(JNIEnv*, jobject, jlong settingsPtr, jboolean flag)
    {
        if (WebKitFeature* feature = requiresPageVisibilityToPlayAudio()) {
            webkit_settings_set_feature_enabled(
                JNI::from_jlong<WebKitSettings>(settingsPtr), feature, static_cast<gboolean>(flag));
        }
    }
};

static const JNIWebKitSettingsCache& getJNIWebKitSettingsCache()
{
    static const JNIWebKitSettingsCache s_singleton;
    return s_singleton;
}

void configureWebKitSettingsJNIMappings()
{
    getJNIWebKitSettingsCache();
}
} // namespace WebKit
