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

#include "WPEGestureControllerAndroid.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <deque>
#include <optional>
#include <utility>

namespace {

struct Position {
    double x;
    double y;
};

double distance(Position a, Position b)
{
    return std::hypot(a.x - b.x, a.y - b.y);
}

// Rounded, as WPE's own controller does.
std::optional<Position> positionOf(WPEEvent* event)
{
    double x;
    double y;
    if (!wpe_event_get_position(event, &x, &y))
        return std::nullopt;
    return Position {std::round(x), std::round(y)};
}

// How far a finger can move, in logical pixels, before a touch is no longer a tap: the touch slop.
double touchSlop(WPEEvent* event)
{
    auto* settings = wpe_display_get_settings(wpe_view_get_display(wpe_event_get_view(event)));
    return wpe_settings_get_uint32(settings, WPE_SETTING_DRAG_THRESHOLD, nullptr);
}

// Whether the event time is the same as or after the other one. Event times are milliseconds since the device
// started, cut to 32 bits, so they wrap around after 49 days.
bool isAtOrAfter(uint32_t time, uint32_t other)
{
    return static_cast<int32_t>(time - other) >= 0;
}

// The time of events made here, on the clock of Android's event times: milliseconds of the monotonic clock.
uint32_t now()
{
    return static_cast<uint32_t>(g_get_monotonic_time() / 1000);
}

// A secondary click at a point, from the touchscreen, as WebKit makes of a long press: the page gets a contextmenu
// event.
void sendSecondaryClick(WPEView* view, Position position)
{
    uint32_t time = now();
    g_autoptr(WPEEvent) move = wpe_event_pointer_move_new(WPE_EVENT_POINTER_MOVE, view, WPE_INPUT_SOURCE_TOUCHSCREEN,
        time, WPEModifiers {}, position.x, position.y, 0, 0);
    wpe_view_event(view, move);
    g_autoptr(WPEEvent) down = wpe_event_pointer_button_new(WPE_EVENT_POINTER_DOWN, view, WPE_INPUT_SOURCE_TOUCHSCREEN,
        time, WPE_MODIFIER_POINTER_BUTTON3, 3, position.x, position.y, 1);
    wpe_view_event(view, down);
    g_autoptr(WPEEvent) up = wpe_event_pointer_button_new(
        WPE_EVENT_POINTER_UP, view, WPE_INPUT_SOURCE_TOUCHSCREEN, time, WPEModifiers {}, 3, position.x, position.y, 1);
    wpe_view_event(view, up);
}

// A touch of one finger, as the view sent it.
struct Touch {
    uint32_t sequenceId;
    uint32_t downTime;
    Position down;
    double slop;
    // Whether the finger went farther than the touch slop, also during moves that the page cancelled.
    bool leftSlop {false};
    // When the finger was lifted, or Android cancelled the touch, if it ended.
    std::optional<uint32_t> endTime;
    // Whether Android cancelled the touch.
    bool cancelled {false};
    // Whether another finger was down at some point during the touch.
    bool withOtherFingers {false};
    // Whether the app's context menu took the touch over, so that the rest of it goes nowhere.
    bool takenByMenu {false};
};

// A long press that asked the page for its context menu.
struct LongPress {
    uint32_t sequenceId;
    uint32_t downTime;
    Position position;
};

class Detector {
public:
    Detector() = default;

    ~Detector()
    {
        stopLongPressTimer();
        for (auto* event : m_unanswered)
            wpe_event_unref(event);
    }

    Detector(const Detector&) = delete;
    Detector& operator=(const Detector&) = delete;
    Detector(Detector&&) = delete;
    Detector& operator=(Detector&&) = delete;

    // Returns whether WebKit gets the event: not the rest of a touch that the app's context menu took.
    bool observe(WPEEvent* event)
    {
        auto position = positionOf(event);
        if (!position)
            return true;

        uint32_t sequenceId = wpe_event_touch_get_sequence_id(event);
        switch (wpe_event_get_event_type(event)) {
        case WPE_EVENT_TOUCH_DOWN: {
            Touch touch {sequenceId, wpe_event_get_time(event), *position, touchSlop(event), false, std::nullopt};
            // The fingers already down and this one all touch together.
            for (auto& other : m_touches) {
                if (other.sequenceId != sequenceId && !other.endTime) {
                    other.withOtherFingers = true;
                    touch.withOtherFingers = true;
                }
            }
            forgetEndedLongPress();
            m_touches.push_back(touch);
            if (m_touches.size() > maximumTouches)
                m_touches.pop_front();
            break;
        }
        case WPE_EVENT_TOUCH_MOVE:
        case WPE_EVENT_TOUCH_UP:
        case WPE_EVENT_TOUCH_CANCEL:
            for (auto it = m_touches.rbegin(); it != m_touches.rend(); ++it) {
                if (it->sequenceId != sequenceId)
                    continue;
                if (distance(*position, it->down) > it->slop)
                    it->leftSlop = true;
                if (wpe_event_get_event_type(event) != WPE_EVENT_TOUCH_MOVE) {
                    it->endTime = wpe_event_get_time(event);
                    it->cancelled = wpe_event_get_event_type(event) == WPE_EVENT_TOUCH_CANCEL;
                }
                // WebKit does not get this event, so no answer comes for it.
                if (it->takenByMenu)
                    return false;
                break;
            }
            break;
        default:
            break;
        }
        awaitAnswer(event);
        return true;
    }

    void setLongPressTimeout(uint32_t timeout)
    {
        m_longPressTimeout = timeout;
    }

    // WebKit asks the app for the context menu of the page. Returns where the long press that asked for it sent its
    // click, if one waits for its menu; each long press is taken once.
    std::optional<Position> takeLongPress()
    {
        m_takenLongPress = std::exchange(m_longPress, std::nullopt);
        if (!m_takenLongPress)
            return std::nullopt;
        return m_takenLongPress->position;
    }

    // The app opened its menu for the long press taken last, and the menu takes the touch over: the page gets a touch
    // cancel, and the rest of the touch goes nowhere, unless the finger was lifted already.
    void takeTouchOfLongPress()
    {
        auto longPress = std::exchange(m_takenLongPress, std::nullopt);
        if (!longPress || !m_view)
            return;
        Touch* touch = findTouch(longPress->sequenceId, longPress->downTime);
        if (!touch || touch->endTime)
            return;
        touch->takenByMenu = true;
        g_autoptr(WPEEvent) cancel = wpe_event_touch_new(WPE_EVENT_TOUCH_CANCEL, m_view, WPE_INPUT_SOURCE_TOUCHSCREEN,
            now(), WPEModifiers {}, longPress->sequenceId, longPress->position.x, longPress->position.y);
        awaitAnswer(cancel);
        wpe_view_event(m_view, cancel);
    }

    bool handleEvent(WPEEvent* event)
    {
        forgetAnsweredUpTo(event);
        auto position = positionOf(event);
        uint32_t sequenceId = wpe_event_touch_get_sequence_id(event);
        auto type = wpe_event_get_event_type(event);

        if (type == WPE_EVENT_TOUCH_DOWN) {
            // As WPE's own controller, follow the first finger only, while it is down.
            uint32_t time = wpe_event_get_time(event);
            if (m_sequenceId && *m_sequenceId != sequenceId && !touchEndedBy(*m_sequenceId, m_downTime, time))
                return false;
            reset();
            if (position) {
                m_sequenceId = sequenceId;
                m_downTime = time;
                m_downPosition = *position;
                m_slop = touchSlop(event);
                m_gesture = WPE_GESTURE_TAP;
                m_view = wpe_event_get_view(event);
                startLongPressTimer();
            }
            return true;
        }

        if (!m_sequenceId || *m_sequenceId != sequenceId)
            return false;
        if (!position) {
            reset();
            return false;
        }
        Position point = *position;

        // A finger reuses its sequence id for every touch. When the page cancelled the touch down of a newer one,
        // only its later events come here; they end the touch followed so far, which can't go on.
        const Touch* touch = touchFor(event);
        if (touch && touch->downTime != m_downTime) {
            reset();
            return false;
        }

        switch (type) {
        case WPE_EVENT_TOUCH_MOVE:
            if ((m_gesture == WPE_GESTURE_TAP || m_longPressed) && distance(point, m_downPosition) > m_slop) {
                stopLongPressTimer();
                // A menu that WebKit asks for only after this would open over what the finger moves away from.
                m_longPressed = false;
                m_longPress = std::nullopt;
                // A page that cancelled a move of this touch keeps it from scrolling.
                if (m_pageCancelledEvent)
                    m_gesture = WPE_GESTURE_NONE;
                else {
                    m_gesture = WPE_GESTURE_DRAG;
                    m_dragBegin = true;
                    // The drag goes from where the finger left the touch slop on its way, as Android's scrolling
                    // views take off the slop, so that the page does not jump by the slop when the touch becomes a
                    // drag.
                    m_nextDeltaReferencePosition = slopEdgeToward(point);
                }
            } else if (m_gesture == WPE_GESTURE_DRAG)
                m_dragBegin = false;
            if (m_gesture == WPE_GESTURE_DRAG)
                updateDelta(point);
            break;
        case WPE_EVENT_TOUCH_UP:
            // The view's record of the touch includes the moves that the page cancelled, this touch up, and the other
            // fingers that came down meanwhile. As in Android's GestureDetector, a touch with other fingers is no tap,
            // so that a pinch with a finger that hardly moves does not click.
            if (m_gesture == WPE_GESTURE_TAP
                && (touch ? touch->leftSlop || touch->withOtherFingers : distance(point, m_downPosition) > m_slop))
                m_gesture = WPE_GESTURE_NONE;
            else if (m_gesture == WPE_GESTURE_DRAG)
                updateDelta(point);
            // A finger held for the long press timeout, and lifted before WebKit passed its touch down on, as on a
            // busy page, made a long press too. The timer is due then, and asks the page for its context menu, unless
            // a new touch comes first.
            if (m_gesture == WPE_GESTURE_TAP && m_longPressSource && touch && isHeldForLongPress(*touch)) {
                m_gesture = WPE_GESTURE_NONE;
                break;
            }
            stopLongPressTimer();
            // A new touch can start now. The gesture stays for WebKit to read.
            m_sequenceId = std::nullopt;
            break;
        case WPE_EVENT_TOUCH_CANCEL:
            reset();
            break;
        default:
            return false;
        }
        return true;
    }

    // The page cancelled a touch event. WebKit does not say which one, nor of which finger; while a touch is
    // followed, it is mostly one of its moves, or its touch up, but it can be an event of another finger. A
    // cancelled move keeps the touch from scrolling, and stops a drag that began, but leaves a tap a tap; after a
    // cancelled touch up, the touch up does not come here, so there is no tap either. WPE's own controller drops
    // the whole touch for any of them. Returns the time of the touch down of a touch that is still a tap, when the
    // page cancelled its touch down or its touch up: WebKit makes no click from it.
    std::optional<uint32_t> cancel()
    {
        auto cancelledTap = takeCancelledTap();
        if (!m_sequenceId)
            return cancelledTap;
        m_pageCancelledEvent = true;
        if (m_gesture == WPE_GESTURE_DRAG)
            m_gesture = WPE_GESTURE_NONE;
        return cancelledTap;
    }

    WPEGesture gesture() const
    {
        return m_gesture;
    }

    // Where the touch started, for a tap and for a drag, as in WPE's own controller. A tap has it only once the finger
    // is lifted: WebKit asks for it at the touch down to start a long press timer of its own, which would ask the page
    // for its context menu a second time.
    std::optional<Position> position() const
    {
        if (m_gesture == WPE_GESTURE_NONE || (m_gesture == WPE_GESTURE_TAP && m_sequenceId))
            return std::nullopt;
        return m_downPosition;
    }

    std::optional<Position> delta() const
    {
        return m_delta;
    }

    bool dragBegin() const
    {
        return m_dragBegin;
    }

private:
    // Enough for the touches that WebKit has not passed on yet.
    static constexpr size_t maximumTouches = 16;
    // Enough for the touch events that WebKit has not answered yet.
    static constexpr size_t maximumUnanswered = 256;

    void awaitAnswer(WPEEvent* event)
    {
        m_unanswered.push_back(wpe_event_ref(event));
        if (m_unanswered.size() > maximumUnanswered) {
            wpe_event_unref(m_unanswered.front());
            m_unanswered.pop_front();
        }
    }

    // WebKit answered the event, and those before it, which it answers first.
    void forgetAnsweredUpTo(WPEEvent* event)
    {
        auto it = std::find(m_unanswered.begin(), m_unanswered.end(), event);
        if (it == m_unanswered.end())
            return;
        for (auto answered = m_unanswered.begin(); answered <= it; ++answered)
            wpe_event_unref(*answered);
        m_unanswered.erase(m_unanswered.begin(), it + 1);
    }

    // WebKit answers each touch event in order, and the page cancelled the oldest one it has not answered. WebKit
    // answers a cancelled move that takes a tap out of the touch slop twice, so this can take a later event then, but
    // that touch is no tap.
    std::optional<uint32_t> takeCancelledTap()
    {
        if (m_unanswered.empty())
            return std::nullopt;
        WPEEvent* event = m_unanswered.front();
        m_unanswered.pop_front();
        std::optional<uint32_t> downTime;
        auto type = wpe_event_get_event_type(event);
        if (type == WPE_EVENT_TOUCH_DOWN || type == WPE_EVENT_TOUCH_UP) {
            const Touch* touch = touchFor(event);
            if (touch && !touch->leftSlop && !touch->withOtherFingers)
                downTime = touch->downTime;
        }
        wpe_event_unref(event);
        return downTime;
    }

    const Touch* touchFor(WPEEvent* event) const
    {
        uint32_t sequenceId = wpe_event_touch_get_sequence_id(event);
        uint32_t time = wpe_event_get_time(event);
        for (auto it = m_touches.rbegin(); it != m_touches.rend(); ++it) {
            if (it->sequenceId == sequenceId && isAtOrAfter(time, it->downTime))
                return &*it;
        }
        return nullptr;
    }

    // Whether the finger of a touch was lifted by the given time. WebKit does not pass the touch up on when the page
    // cancelled it. The view's record runs ahead of WebKit, so a finger lifted after that time still counts as down.
    bool touchEndedBy(uint32_t sequenceId, uint32_t downTime, uint32_t time) const
    {
        for (auto it = m_touches.rbegin(); it != m_touches.rend(); ++it) {
            if (it->sequenceId == sequenceId && it->downTime == downTime)
                return it->endTime && isAtOrAfter(time, *it->endTime);
        }
        return false;
    }

    // Where the way from the touch down to a point farther than the touch slop crosses the edge of the slop. Not
    // rounded: the first delta of a drag must not be zero, or WebKit would not latch the scroll of the drag to what
    // the finger is on.
    Position slopEdgeToward(Position point) const
    {
        double scale = m_slop / distance(point, m_downPosition);
        return Position {m_downPosition.x + ((point.x - m_downPosition.x) * scale),
            m_downPosition.y + ((point.y - m_downPosition.y) * scale)};
    }

    Touch* findTouch(uint32_t sequenceId, uint32_t downTime)
    {
        for (auto it = m_touches.rbegin(); it != m_touches.rend(); ++it) {
            if (it->sequenceId == sequenceId && it->downTime == downTime)
                return &*it;
        }
        return nullptr;
    }

    void updateDelta(Position position)
    {
        m_delta = Position {position.x - m_nextDeltaReferencePosition.x, position.y - m_nextDeltaReferencePosition.y};
        m_nextDeltaReferencePosition = position;
    }

    // Counted from the touch down, since WebKit passes a touch on only after the page had it. A touch down time ahead
    // of the clock, as made up events can have, counts as now.
    void startLongPressTimer()
    {
        stopLongPressTimer();
        auto elapsed = std::clamp<int64_t>(static_cast<int32_t>(now() - m_downTime), 0, m_longPressTimeout);
        m_longPressSource = g_timeout_add(
            m_longPressTimeout - static_cast<uint32_t>(elapsed),
            [](gpointer data) -> gboolean {
                auto* detector = static_cast<Detector*>(data);
                detector->m_longPressSource = 0;
                detector->longPressed();
                return G_SOURCE_REMOVE;
            },
            this);
    }

    void stopLongPressTimer()
    {
        if (m_longPressSource)
            g_source_remove(m_longPressSource);
        m_longPressSource = 0;
    }

    // Whether one finger stays in place, or stayed there until it was lifted, for the long press timeout, once the
    // timeout has passed. The view's record runs ahead of WebKit: the finger may have gone away, or another one come,
    // before WebKit passes that on.
    bool isHeldForLongPress(const Touch& touch) const
    {
        return !touch.leftSlop && !touch.withOtherFingers && !touch.cancelled
            && (!touch.endTime || isAtOrAfter(*touch.endTime, touch.downTime + m_longPressTimeout));
    }

    // The long press timeout has passed since the touch down. The touch is no tap any more, and the page is asked for
    // its context menu, mostly while the finger is still down.
    void longPressed()
    {
        if (!m_sequenceId || !m_view)
            return;
        uint32_t sequenceId = *m_sequenceId;
        const Touch* touch = findTouch(sequenceId, m_downTime);
        if (!touch || !isHeldForLongPress(*touch))
            return;
        // The finger was lifted, and a new touch came before the page could be asked: its menu would open under that.
        if (touch->endTime && touch != &m_touches.back())
            return;
        m_gesture = WPE_GESTURE_NONE;
        m_longPressed = true;
        m_longPress = LongPress {sequenceId, m_downTime, m_downPosition};
        sendSecondaryClick(m_view, m_downPosition);
    }

    // A new touch comes: a long press whose finger was lifted no longer waits for its menu, which the page may never
    // ask for, as when it cancels its contextmenu event.
    void forgetEndedLongPress()
    {
        if (!m_longPress)
            return;
        const Touch* touch = findTouch(m_longPress->sequenceId, m_longPress->downTime);
        if (!touch || touch->endTime)
            m_longPress = std::nullopt;
    }

    void reset()
    {
        stopLongPressTimer();
        m_sequenceId = std::nullopt;
        m_downTime = 0;
        m_downPosition = {};
        m_slop = 0;
        m_gesture = WPE_GESTURE_NONE;
        m_longPressed = false;
        m_pageCancelledEvent = false;
        m_nextDeltaReferencePosition = {};
        m_delta = std::nullopt;
        m_dragBegin = false;
    }

    // The touches the view sent, newest last. WebKit passes the events on after the page had them, so the touch it
    // is at can be behind the newest one.
    std::deque<Touch> m_touches;
    // The touch events the view sent that WebKit has not answered yet, oldest first, with a reference each. WebKit
    // answers each one once the page had it: it passes it on to handleEvent(), or calls cancel() if the page cancelled
    // it.
    std::deque<WPEEvent*> m_unanswered;

    // The touch followed, from the touch down that the page did not cancel, and what it is so far.
    std::optional<uint32_t> m_sequenceId;
    uint32_t m_downTime {0};
    Position m_downPosition {};
    double m_slop {0};
    WPEGesture m_gesture {WPE_GESTURE_NONE};
    // Whether the touch made a long press, and the finger stays in place since. It is no tap any more, but it can still
    // become a drag, unless a menu opens: a finger that rested on the page can scroll it.
    bool m_longPressed {false};
    bool m_pageCancelledEvent {false};
    Position m_nextDeltaReferencePosition {};
    std::optional<Position> m_delta;
    bool m_dragBegin {false};

    // The view owns the controller, which owns the detector.
    WPEView* m_view {nullptr};
    // Android's default, until the view gives its own.
    uint32_t m_longPressTimeout {400};
    guint m_longPressSource {0};
    // The long press that waits for WebKit to ask the app for its menu, and the last one that WebKit asked for.
    std::optional<LongPress> m_longPress;
    std::optional<LongPress> m_takenLongPress;
};

} // namespace

struct _WPEGestureControllerAndroid {
    GObject parent;
    Detector* detector;
    WPEGestureControllerAndroidTapCancelledCallback tapCancelledCallback;
    gpointer tapCancelledUserData;
};

static void wpe_gesture_controller_android_interface_init(WPEGestureControllerInterface* interface);

G_DEFINE_FINAL_TYPE_WITH_CODE(WPEGestureControllerAndroid, wpe_gesture_controller_android, G_TYPE_OBJECT,
    G_IMPLEMENT_INTERFACE(WPE_TYPE_GESTURE_CONTROLLER, wpe_gesture_controller_android_interface_init))

static Detector& detectorOf(WPEGestureController* controller)
{
    return *WPE_GESTURE_CONTROLLER_ANDROID(controller)->detector;
}

static gboolean wpeGestureControllerAndroidHandleEvent(WPEGestureController* controller, WPEEvent* event)
{
    return detectorOf(controller).handleEvent(event) ? TRUE : FALSE;
}

static void wpeGestureControllerAndroidCancel(WPEGestureController* controller)
{
    auto* androidController = WPE_GESTURE_CONTROLLER_ANDROID(controller);
    auto tapDownTime = androidController->detector->cancel();
    if (tapDownTime && androidController->tapCancelledCallback)
        androidController->tapCancelledCallback(*tapDownTime, androidController->tapCancelledUserData);
}

static WPEGesture wpeGestureControllerAndroidGetGesture(WPEGestureController* controller)
{
    return detectorOf(controller).gesture();
}

static gboolean wpeGestureControllerAndroidGetGesturePosition(WPEGestureController* controller, double* x, double* y)
{
    auto position = detectorOf(controller).position();
    if (!position)
        return FALSE;
    *x = position->x;
    *y = position->y;
    return TRUE;
}

static gboolean wpeGestureControllerAndroidGetGestureDelta(WPEGestureController* controller, double* x, double* y)
{
    auto delta = detectorOf(controller).delta();
    if (!delta)
        return FALSE;
    *x = delta->x;
    *y = delta->y;
    return TRUE;
}

static gboolean wpeGestureControllerAndroidIsDragBegin(WPEGestureController* controller)
{
    return detectorOf(controller).dragBegin() ? TRUE : FALSE;
}

static void wpe_gesture_controller_android_interface_init(WPEGestureControllerInterface* interface)
{
    interface->handle_event = wpeGestureControllerAndroidHandleEvent;
    interface->cancel = wpeGestureControllerAndroidCancel;
    interface->get_gesture = wpeGestureControllerAndroidGetGesture;
    interface->get_gesture_position = wpeGestureControllerAndroidGetGesturePosition;
    interface->get_gesture_delta = wpeGestureControllerAndroidGetGestureDelta;
    interface->is_drag_begin = wpeGestureControllerAndroidIsDragBegin;
}

static void wpeGestureControllerAndroidFinalize(GObject* object)
{
    delete WPE_GESTURE_CONTROLLER_ANDROID(object)->detector;
    G_OBJECT_CLASS(wpe_gesture_controller_android_parent_class)->finalize(object);
}

static void wpe_gesture_controller_android_class_init(WPEGestureControllerAndroidClass* klass)
{
    G_OBJECT_CLASS(klass)->finalize = wpeGestureControllerAndroidFinalize;
}

static void wpe_gesture_controller_android_init(WPEGestureControllerAndroid* controller)
{
    controller->detector = new Detector;
}

WPEGestureController* wpe_gesture_controller_android_new(void)
{
    return WPE_GESTURE_CONTROLLER(g_object_new(WPE_TYPE_GESTURE_CONTROLLER_ANDROID, nullptr));
}

gboolean wpe_gesture_controller_android_observe_touch(WPEGestureControllerAndroid* controller, WPEEvent* event)
{
    g_return_val_if_fail(WPE_IS_GESTURE_CONTROLLER_ANDROID(controller), TRUE);
    return controller->detector->observe(event) ? TRUE : FALSE;
}

void wpe_gesture_controller_android_set_long_press_timeout(WPEGestureControllerAndroid* controller, guint timeout)
{
    g_return_if_fail(WPE_IS_GESTURE_CONTROLLER_ANDROID(controller));
    controller->detector->setLongPressTimeout(timeout);
}

gboolean wpe_gesture_controller_android_take_long_press(WPEGestureControllerAndroid* controller, double* x, double* y)
{
    g_return_val_if_fail(WPE_IS_GESTURE_CONTROLLER_ANDROID(controller), FALSE);
    auto position = controller->detector->takeLongPress();
    if (!position)
        return FALSE;
    *x = position->x;
    *y = position->y;
    return TRUE;
}

void wpe_gesture_controller_android_take_touch_of_long_press(WPEGestureControllerAndroid* controller)
{
    g_return_if_fail(WPE_IS_GESTURE_CONTROLLER_ANDROID(controller));
    controller->detector->takeTouchOfLongPress();
}

void wpe_gesture_controller_android_set_tap_cancelled_callback(WPEGestureControllerAndroid* controller,
    WPEGestureControllerAndroidTapCancelledCallback callback, gpointer userData)
{
    g_return_if_fail(WPE_IS_GESTURE_CONTROLLER_ANDROID(controller));
    controller->tapCancelledCallback = callback;
    controller->tapCancelledUserData = userData;
}
