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

import android.Manifest;
import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.rules.ActivityScenarioRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wpewebkit.wpe.httpserver.HttpServer;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static androidx.test.platform.app.InstrumentationRegistry.getInstrumentation;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeFalse;
import static org.wpewebkit.wpeview.WebPageTestHelper.servePage;
import static org.wpewebkit.wpeview.WebViewActivityScenarioHelper.isHeadset;
import static org.wpewebkit.wpeview.WebViewActivityScenarioHelper.waitForJavaScriptResult;

// Pages capture from WebKit's mock cameras and microphones here, as emulators give WebKit no devices of their own.
@RunWith(AndroidJUnit4.class)
public class WebViewCaptureTest {
    private static final long TIMEOUT_SECONDS = 30;

    @Rule
    public ActivityScenarioRule<WebViewTestActivity> scenarioRule =
        new ActivityScenarioRule<>(WebViewTestActivity.class);

    private HttpServer httpServer;

    static class Client extends WebChromeClient {
        final BlockingQueue<WPEPermissionRequest> requests = new LinkedBlockingQueue<>();
        final BlockingQueue<WPEPermissionStateQuery> queries = new LinkedBlockingQueue<>();
        final BlockingQueue<String> titles = new LinkedBlockingQueue<>();
        // The camera and microphone states that the client was told, as "camera microphone".
        final BlockingQueue<String> captureStates = new LinkedBlockingQueue<>();
        // Whether the client keeps the queries for the test to answer. WebKit asks about the camera and the microphone
        // before each getUserMedia() call, which waits for the answers, so the client answers prompt otherwise.
        boolean keepsQueries;

        @Override
        public void onPermissionRequest(@NonNull WebView view, @NonNull WPEPermissionRequest request) {
            requests.add(request);
        }

        @Override
        public void onCaptureStateChanged(@NonNull WebView view, int camera, int microphone) {
            captureStates.add(camera + " " + microphone);
        }

        @Override
        public boolean onQueryPermissionState(@NonNull WebView view, @NonNull WPEPermissionStateQuery query) {
            if (keepsQueries)
                queries.add(query);
            else
                query.answer(WPEPermissionStateQuery.STATE_PROMPT);
            return true;
        }

        @Override
        public void onReceivedTitle(@NonNull WebView view, @NonNull String title) {
            titles.add(title);
        }
    }

    @Before
    public void setUp() throws Exception {
        httpServer = HttpServer.start();
    }

    @After
    public void tearDown() {
        scenarioRule.getScenario().onActivity(activity -> {
            if (activity.getWebView().getInternalWebKitWebView() != null)
                activity.getWebView().destroy();
        });
        if (httpServer != null)
            httpServer.shutdown();
    }

    private void onMain(@NonNull Runnable task) { scenarioRule.getScenario().onActivity(activity -> task.run()); }

    private WebView getWebView() {
        WebView[] view = new WebView[1];
        scenarioRule.getScenario().onActivity(activity -> view[0] = activity.getWebView());
        return view[0];
    }

    // A client for the view, whose page captures from WebKit's mock devices.
    private Client setClient() {
        Client client = new Client();
        onMain(() -> {
            getWebView().getSettings().setMockCaptureDevicesEnabled(true);
            getWebView().setWebChromeClient(client);
        });
        return client;
    }

    // Asks for what the constraints say when it loads, and shows in its title the kinds of tracks it got, or the error.
    private static String capturePage(String constraints) {
        return "<title>asking</title><script>"
            + "navigator.mediaDevices.getUserMedia(" + constraints + ").then(s => {"
            + "  window.stream = s;"
            + "  document.title = 'tracks ' + s.getTracks().map(t => t.kind).sort().join(' ');"
            + "}, e => { document.title = 'error ' + e.name; });</script>";
    }

    // Captures what the constraints say when it loads, keeps the stream in window.stream, and shows in its title the
    // events of its tracks.
    private static String trackPage(String constraints) {
        return "<title>asking</title><script>"
            + "navigator.mediaDevices.getUserMedia(" + constraints + ").then(s => {"
            + "  window.stream = s;"
            + "  for (const t of s.getTracks()) {"
            + "    t.onmute = () => { document.title = 'muted ' + t.kind; };"
            + "    t.onunmute = () => { document.title = 'unmuted ' + t.kind; };"
            + "    t.onended = () => { document.title = 'ended ' + t.kind; };"
            + "  }"
            + "  document.title = 'tracks ' + s.getTracks().map(t => t.kind).sort().join(' ');"
            + "}, e => { document.title = 'error ' + e.name; });</script>";
    }

    // Shows in its title what navigator.permissions.query() says of the permission.
    private static String queryPage(String name) {
        return "<title>querying</title><script>"
            + "navigator.permissions.query({name: '" + name + "'}).then("
            + "s => { document.title = 'state ' + s.state; }, e => { document.title = 'query failed'; });</script>";
    }

    // Waits until the client is told these states.
    static void waitForStates(Client client, int camera, int microphone) throws InterruptedException {
        String wanted = camera + " " + microphone;
        while (!take(client.captureStates, "capture states " + wanted).equals(wanted)) {
        }
    }

    private String evaluate(String script) throws InterruptedException {
        BlockingQueue<String> results = new LinkedBlockingQueue<>();
        onMain(() -> getWebView().evaluateJavascript(script, results::add));
        return take(results, "result of " + script);
    }

    // Waits until the script, run in the page, answers 1.
    private void waitForScript(String script) throws Exception {
        assertEquals(script, "1", waitForJavaScriptResult(scenarioRule.getScenario(), script, "1"));
    }

    // The launcher comes to the front, so the app has no started activity. Skips the test on a headset, where Home
    // leaves the app in front.
    static void goHome(ActivityScenario<?> scenario) throws InterruptedException {
        assumeFalse("Home leaves the app in front on a headset", isHeadset());
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        getInstrumentation().getContext().startActivity(home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        waitForLifecycle(scenario, Lifecycle.State.CREATED);
    }

    // The test activity comes back to the front.
    static void comeBack(ActivityScenario<?> scenario) throws InterruptedException {
        Intent intent = new Intent(getInstrumentation().getTargetContext(), WebViewTestActivity.class);
        getInstrumentation().getTargetContext().startActivity(
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        waitForLifecycle(scenario, Lifecycle.State.RESUMED);
    }

    // Waits until the activity is stopped, as CREATED, or resumed, as the intents above leave it.
    private static void waitForLifecycle(ActivityScenario<?> scenario, Lifecycle.State state)
        throws InterruptedException {
        long end = SystemClock.uptimeMillis() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS);
        while (scenario.getState() != state) {
            assertTrue("activity " + state, SystemClock.uptimeMillis() < end);
            Thread.sleep(50);
        }
    }

    // Loads the page, grants its request, and waits until it captures.
    private void capture(Client client, String constraints, int camera, int microphone) throws Throwable {
        String url = servePage(httpServer, "/tracks.html", trackPage(constraints));
        onMain(() -> getWebView().loadUrl(url));
        WPEPermissionRequest request = take(client.requests, "permission request");
        onMain(request::grant);
        waitForTitle(client.titles, "tracks");
        waitForStates(client, camera, microphone);
    }

    private static String originOf(String url) {
        Uri uri = Uri.parse(url);
        return uri.getScheme() + "://" + uri.getEncodedAuthority();
    }

    static <T> T take(BlockingQueue<T> queue, String what) throws InterruptedException {
        T item = queue.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertNotNull("No " + what, item);
        return item;
    }

    // Waits for a title that starts with one of the prefixes, past those the page shows while it waits.
    static String waitForTitle(BlockingQueue<String> titles, String... prefixes) throws InterruptedException {
        while (true) {
            String title = take(titles, "title starting with " + String.join(" or ", prefixes));
            for (String prefix : prefixes) {
                if (title.startsWith(prefix))
                    return title;
            }
        }
    }

    @Test
    public void cameraRequestNamesTheResourceAndAndroidsPermission() throws Throwable {
        Client client = setClient();
        String url = servePage(httpServer, "/camera.html", capturePage("{video: true}"));
        onMain(() -> getWebView().loadUrl(url));

        WPEPermissionRequest request = take(client.requests, "permission request");
        assertEquals(originOf(url), request.getOrigin().toString());
        assertArrayEquals(new String[] {WPEPermissionRequest.RESOURCE_VIDEO_CAPTURE}, request.getResources());
        assertArrayEquals(new String[] {Manifest.permission.CAMERA}, request.getAndroidPermissions());

        onMain(request::grant);
        assertEquals("tracks video", waitForTitle(client.titles, "tracks", "error"));
    }

    // getUserMedia() asks for the camera and the microphone in one request, which is granted as a whole.
    @Test
    public void cameraAndMicrophoneComeInOneRequest() throws Throwable {
        Client client = setClient();
        String url = servePage(httpServer, "/both.html", capturePage("{video: true, audio: true}"));
        onMain(() -> getWebView().loadUrl(url));

        WPEPermissionRequest request = take(client.requests, "permission request");
        assertArrayEquals(
            new String[] {WPEPermissionRequest.RESOURCE_VIDEO_CAPTURE, WPEPermissionRequest.RESOURCE_AUDIO_CAPTURE},
            request.getResources());
        assertArrayEquals(new String[] {Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO},
                          request.getAndroidPermissions());

        onMain(() -> request.grant(new String[] {WPEPermissionRequest.RESOURCE_VIDEO_CAPTURE}));
        assertEquals("error NotAllowedError", waitForTitle(client.titles, "tracks", "error"));
    }

    @Test
    public void microphoneRequestIsGranted() throws Throwable {
        Client client = setClient();
        String url = servePage(httpServer, "/microphone.html", capturePage("{audio: true}"));
        onMain(() -> getWebView().loadUrl(url));

        WPEPermissionRequest request = take(client.requests, "permission request");
        assertArrayEquals(new String[] {WPEPermissionRequest.RESOURCE_AUDIO_CAPTURE}, request.getResources());
        assertArrayEquals(new String[] {Manifest.permission.RECORD_AUDIO}, request.getAndroidPermissions());

        new Thread(request::grant).start();
        assertEquals("tracks audio", waitForTitle(client.titles, "tracks", "error"));
    }

    @Test
    public void deniedRequestFails() throws Throwable {
        Client client = setClient();
        String url = servePage(httpServer, "/camera.html", capturePage("{video: true}"));
        onMain(() -> getWebView().loadUrl(url));

        WPEPermissionRequest request = take(client.requests, "permission request");
        onMain(request::deny);
        assertEquals("error NotAllowedError", waitForTitle(client.titles, "tracks", "error"));
    }

    // The test app does not hold Android's camera permission. Pages of the mock devices need none, so the page here
    // asks with them, and the grant is given once the page would capture from the device.
    @Test
    public void grantWithoutAndroidsPermissionIsRefused() throws Throwable {
        Client client = setClient();
        String url = servePage(httpServer, "/camera.html", capturePage("{video: true}"));
        onMain(() -> getWebView().loadUrl(url));

        WPEPermissionRequest request = take(client.requests, "permission request");
        onMain(() -> {
            getWebView().getSettings().setMockCaptureDevicesEnabled(false);
            request.grant();
        });
        assertEquals("error NotAllowedError", waitForTitle(client.titles, "tracks", "error"));
    }

    @Test
    public void queriesNameTheCameraAndTheMicrophone() throws Throwable {
        Client client = setClient();
        client.keepsQueries = true;
        String url = servePage(httpServer, "/camera-query.html", queryPage("camera"));
        onMain(() -> getWebView().loadUrl(url));

        WPEPermissionStateQuery query = take(client.queries, "camera query");
        assertEquals(originOf(url), query.getOrigin().toString());
        assertEquals(WPEPermissionRequest.RESOURCE_VIDEO_CAPTURE, query.getResource());
        onMain(() -> query.answer(WPEPermissionStateQuery.STATE_GRANTED));
        assertEquals("state granted", waitForTitle(client.titles, "state", "query failed"));

        String microphoneUrl = servePage(httpServer, "/microphone-query.html", queryPage("microphone"));
        onMain(() -> getWebView().loadUrl(microphoneUrl));
        WPEPermissionStateQuery microphoneQuery = take(client.queries, "microphone query");
        assertEquals(WPEPermissionRequest.RESOURCE_AUDIO_CAPTURE, microphoneQuery.getResource());
        // WebKit tells the page prompt rather than denied, so that a refused site looks like a new one.
        onMain(() -> microphoneQuery.answer(WPEPermissionStateQuery.STATE_DENIED));
        assertEquals("state prompt", waitForTitle(client.titles, "state", "query failed"));
    }

    // Android has no screen capture for WebKit, so pages find getDisplayMedia() missing.
    @Test
    public void pagesHaveNoScreenCapture() throws Throwable {
        Client client = setClient();
        String url = servePage(httpServer, "/display.html",
                               "<title>checking</title><script>document.title = 'getDisplayMedia ' + "
                                   + "typeof navigator.mediaDevices.getDisplayMedia;</script>");
        onMain(() -> getWebView().loadUrl(url));
        assertEquals("getDisplayMedia undefined", waitForTitle(client.titles, "getDisplayMedia"));
    }

    @Test
    public void captureStatesFollowTheTracks() throws Throwable {
        Client client = setClient();
        capture(client, "{video: true, audio: true}", WebPage.CAPTURE_STATE_ACTIVE, WebPage.CAPTURE_STATE_ACTIVE);
        onMain(() -> {
            assertEquals(WebPage.CAPTURE_STATE_ACTIVE, getWebView().getCameraCaptureState());
            assertEquals(WebPage.CAPTURE_STATE_ACTIVE, getWebView().getMicrophoneCaptureState());
        });

        evaluate("stream.getAudioTracks()[0].stop()");
        waitForStates(client, WebPage.CAPTURE_STATE_ACTIVE, WebPage.CAPTURE_STATE_NONE);
        evaluate("stream.getVideoTracks()[0].stop()");
        waitForStates(client, WebPage.CAPTURE_STATE_NONE, WebPage.CAPTURE_STATE_NONE);
        onMain(() -> assertEquals(WebPage.CAPTURE_STATE_NONE, getWebView().getCameraCaptureState()));
    }

    @Test
    public void pausingTheCameraMutesItsTrack() throws Throwable {
        Client client = setClient();
        capture(client, "{video: true}", WebPage.CAPTURE_STATE_ACTIVE, WebPage.CAPTURE_STATE_NONE);

        onMain(() -> getWebView().setCameraMuted(true));
        waitForStates(client, WebPage.CAPTURE_STATE_MUTED, WebPage.CAPTURE_STATE_NONE);
        assertEquals("muted video", waitForTitle(client.titles, "muted"));

        onMain(() -> getWebView().setCameraMuted(false));
        waitForStates(client, WebPage.CAPTURE_STATE_ACTIVE, WebPage.CAPTURE_STATE_NONE);
        assertEquals("unmuted video", waitForTitle(client.titles, "unmuted"));
    }

    // WebKit resumes the capture of a page that it grants another, and asks the app again while it is paused.
    @Test
    public void pauseHoldsWhenThePageAsksAgain() throws Throwable {
        Client client = setClient();
        capture(client, "{audio: true}", WebPage.CAPTURE_STATE_NONE, WebPage.CAPTURE_STATE_ACTIVE);
        onMain(() -> getWebView().setMicrophoneMuted(true));
        waitForStates(client, WebPage.CAPTURE_STATE_NONE, WebPage.CAPTURE_STATE_MUTED);

        evaluate("navigator.mediaDevices.getUserMedia({audio: true}).then(s => { window.again = s; }); 0");
        WPEPermissionRequest request = take(client.requests, "second permission request");
        onMain(request::grant);
        // The grant resumes the capture of the page, and WPEView pauses it again once WebKit tells.
        waitForStates(client, WebPage.CAPTURE_STATE_NONE, WebPage.CAPTURE_STATE_ACTIVE);
        waitForStates(client, WebPage.CAPTURE_STATE_NONE, WebPage.CAPTURE_STATE_MUTED);
        waitForScript("window.again && again.getAudioTracks()[0].muted ? 1 : 0");
    }

    @Test
    public void stopCaptureEndsTheTracks() throws Throwable {
        Client client = setClient();
        capture(client, "{video: true}", WebPage.CAPTURE_STATE_ACTIVE, WebPage.CAPTURE_STATE_NONE);

        onMain(() -> getWebView().stopCapture());
        assertEquals("ended video", waitForTitle(client.titles, "ended"));
        waitForStates(client, WebPage.CAPTURE_STATE_NONE, WebPage.CAPTURE_STATE_NONE);
    }

    // Android does not let an app use the camera while it has no started activity, so WPEView pauses the camera
    // meanwhile. The microphone keeps capturing, for apps that keep it with a foreground service.
    @Test
    public void cameraIsPausedWhileTheAppIsInTheBackground() throws Throwable {
        Client client = setClient();
        capture(client, "{video: true, audio: true}", WebPage.CAPTURE_STATE_ACTIVE, WebPage.CAPTURE_STATE_ACTIVE);

        goHome(scenarioRule.getScenario());
        waitForStates(client, WebPage.CAPTURE_STATE_MUTED, WebPage.CAPTURE_STATE_ACTIVE);
        // WebKit may tell the pauses of the camera and the microphone apart, so one of the microphone could follow.
        assertNull("more capture states", client.captureStates.poll(2, TimeUnit.SECONDS));
        comeBack(scenarioRule.getScenario());
        waitForStates(client, WebPage.CAPTURE_STATE_ACTIVE, WebPage.CAPTURE_STATE_ACTIVE);
    }

    // A camera that the app grants while it is in the background starts paused, and resumes when the app comes back.
    @Test
    public void cameraGrantedInTheBackgroundIsPaused() throws Throwable {
        Client client = setClient();
        String url = servePage(httpServer, "/tracks.html", trackPage("{video: true}"));
        onMain(() -> getWebView().loadUrl(url));
        WPEPermissionRequest request = take(client.requests, "permission request");

        goHome(scenarioRule.getScenario());
        onMain(request::grant);
        waitForStates(client, WebPage.CAPTURE_STATE_MUTED, WebPage.CAPTURE_STATE_NONE);
        comeBack(scenarioRule.getScenario());
        waitForStates(client, WebPage.CAPTURE_STATE_ACTIVE, WebPage.CAPTURE_STATE_NONE);
    }

    // The app's own pause of the camera holds when the app comes back from the background.
    @Test
    public void appsPauseOutlastsTheBackground() throws Throwable {
        Client client = setClient();
        capture(client, "{video: true, audio: true}", WebPage.CAPTURE_STATE_ACTIVE, WebPage.CAPTURE_STATE_ACTIVE);
        onMain(() -> getWebView().setCameraMuted(true));
        waitForStates(client, WebPage.CAPTURE_STATE_MUTED, WebPage.CAPTURE_STATE_ACTIVE);

        goHome(scenarioRule.getScenario());
        comeBack(scenarioRule.getScenario());
        // A pause of the microphone brings the next states, unless the camera resumed on the return.
        onMain(() -> getWebView().setMicrophoneMuted(true));
        assertEquals(WebPage.CAPTURE_STATE_MUTED + " " + WebPage.CAPTURE_STATE_MUTED,
                     take(client.captureStates, "capture states"));
    }

    @Test
    public void captureEndsWithTheWebProcess() throws Throwable {
        Client client = setClient();
        capture(client, "{video: true, audio: true}", WebPage.CAPTURE_STATE_ACTIVE, WebPage.CAPTURE_STATE_ACTIVE);

        onMain(() -> getWebView().terminateWebProcess());
        waitForStates(client, WebPage.CAPTURE_STATE_NONE, WebPage.CAPTURE_STATE_NONE);
    }

    // WebKit sets the whole muted state of the page when its sound is muted, which resumes its capture until WPEView
    // pauses it again.
    @Test
    public void pauseHoldsWhenTheSoundIsMuted() throws Throwable {
        Client client = setClient();
        capture(client, "{video: true}", WebPage.CAPTURE_STATE_ACTIVE, WebPage.CAPTURE_STATE_NONE);
        onMain(() -> getWebView().setCameraMuted(true));
        waitForStates(client, WebPage.CAPTURE_STATE_MUTED, WebPage.CAPTURE_STATE_NONE);

        onMain(() -> getWebView().setAudioMuted(true));
        waitForStates(client, WebPage.CAPTURE_STATE_ACTIVE, WebPage.CAPTURE_STATE_NONE);
        waitForStates(client, WebPage.CAPTURE_STATE_MUTED, WebPage.CAPTURE_STATE_NONE);
        waitForScript("stream.getVideoTracks()[0].muted ? 1 : 0");
    }
}
