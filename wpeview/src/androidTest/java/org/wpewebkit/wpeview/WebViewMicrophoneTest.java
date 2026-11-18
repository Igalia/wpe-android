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
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.test.ext.junit.rules.ActivityScenarioRule;
import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.wpewebkit.wpe.httpserver.HttpServer;

import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

import static androidx.test.platform.app.InstrumentationRegistry.getInstrumentation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeFalse;
import static org.wpewebkit.wpeview.WebPageTestHelper.servePage;
import static org.wpewebkit.wpeview.WebViewCaptureTest.goHome;
import static org.wpewebkit.wpeview.WebViewCaptureTest.take;
import static org.wpewebkit.wpeview.WebViewCaptureTest.waitForStates;
import static org.wpewebkit.wpeview.WebViewCaptureTest.waitForTitle;

// Pages record from the device's own microphone here, through GStreamer's AAudio source. An emulator's microphone gives
// a faint noise without the host's audio, so a recording that works reads samples that are not zero. The client and
// the waits are those of WebViewCaptureTest.
@RunWith(AndroidJUnit4.class)
public class WebViewMicrophoneTest {
    private static final String LOGTAG = "WebViewMicrophoneTest";

    @Rule
    public ActivityScenarioRule<WebViewTestActivity> scenarioRule =
        new ActivityScenarioRule<>(WebViewTestActivity.class);

    private HttpServer httpServer;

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

    private WebViewCaptureTest.Client setClient() {
        WebViewCaptureTest.Client client = new WebViewCaptureTest.Client();
        onMain(() -> {
            getWebView().getSettings().setMediaPlaybackRequiresUserGesture(false);
            getWebView().setWebChromeClient(client);
        });
        return client;
    }

    // Records from the microphone when it loads, and shows the track in its title. measure() then shows in the title
    // how many of the samples it read in 2 seconds are not zero, and the loudest.
    private static final String RECORD_PAGE =
        "<title>asking</title><script>"
        + "let context, analyser, measures = 0;"
        + "window.measure = () => {"
        + "  const samples = new Float32Array(analyser.fftSize);"
        + "  let nonZero = 0, peak = 0;"
        + "  const end = performance.now() + 2000;"
        + "  const read = () => {"
        + "    analyser.getFloatTimeDomainData(samples);"
        + "    for (const s of samples) { if (s !== 0) nonZero++; peak = Math.max(peak, Math.abs(s)); }"
        + "    if (performance.now() < end) setTimeout(read, 50);"
        + "    else document.title = 'level ' + ++measures + ' ' + nonZero + ' ' + peak + ' ' + context.state;"
        + "  };"
        + "  read();"
        + "};"
        + "navigator.mediaDevices.getUserMedia({audio: true}).then(s => {"
        + "  window.stream = s;"
        + "  const track = s.getAudioTracks()[0];"
        + "  const settings = track.getSettings();"
        + "  context = new AudioContext();"
        + "  analyser = context.createAnalyser();"
        + "  analyser.fftSize = 2048;"
        + "  context.createMediaStreamSource(s).connect(analyser);"
        + "  context.resume();"
        + "  document.title = 'tracks ' + track.label + ' ' + settings.sampleRate;"
        + "}, e => { document.title = 'error ' + e.name + ' ' + e.message; });</script>";

    private static void grantRecordAudio() {
        getInstrumentation().getUiAutomation().grantRuntimePermission(
            getInstrumentation().getTargetContext().getPackageName(), Manifest.permission.RECORD_AUDIO);
    }

    private String evaluate(String script) throws InterruptedException {
        BlockingQueue<String> results = new LinkedBlockingQueue<>();
        onMain(() -> getWebView().evaluateJavascript(script, results::add));
        return take(results, "result of " + script);
    }

    // The samples that are not zero in 2 seconds of the page's recording.
    private int measure(WebViewCaptureTest.Client client) throws InterruptedException {
        evaluate("measure(); 1");
        String title = waitForTitle(client.titles, "level");
        Log.i(LOGTAG, title);
        // A stopped context would leave the analyser with old samples.
        assertTrue(title, title.endsWith(" running"));
        return Integer.parseInt(title.split(" ")[2]);
    }

    // Loads the page that records and grants it the microphone, until it hears sound. A silent recording is made once
    // more, as the audio driver of a busy emulator can give silence for the rest of one. Android also gives silence
    // while the user blocks the microphone in the quick settings, and marks the recording silenced, so the test is
    // skipped then.
    private void startRecording(WebViewCaptureTest.Client client) throws Throwable {
        grantRecordAudio();
        String url = servePage(httpServer, "/record.html", RECORD_PAGE);
        for (int attempt = 0; attempt < 2; attempt++) {
            onMain(() -> getWebView().loadUrl(url));
            WPEPermissionRequest request = take(client.requests, "permission request");
            onMain(request::grant);
            String title = waitForTitle(client.titles, "tracks", "error");
            Log.i(LOGTAG, title);
            assertTrue(title, title.startsWith("tracks "));
            waitForStates(client, WebPage.CAPTURE_STATE_NONE, WebPage.CAPTURE_STATE_ACTIVE);
            if (measure(client) > 0)
                return;
            if (attempt == 0) {
                // The end of the silent recording, so that the next one opens the microphone again.
                onMain(() -> getWebView().stopCapture());
                waitForStates(client, WebPage.CAPTURE_STATE_NONE, WebPage.CAPTURE_STATE_NONE);
            }
        }
        AudioManager audio = getInstrumentation().getTargetContext().getSystemService(AudioManager.class);
        // The recordings of other apps are here too, without their names, so the test's is silenced for sure only if
        // all are.
        List<AudioRecordingConfiguration> recordings = audio.getActiveRecordingConfigurations();
        assumeFalse("Android silences the microphone",
                    !recordings.isEmpty() &&
                        recordings.stream().allMatch(AudioRecordingConfiguration::isClientSilenced));
        fail("silent");
    }

    // A page finds the microphone before it is granted anything, as listing the microphone does not open it.
    @Test
    public void pageFindsTheMicrophoneBeforeAnyGrant() throws Throwable {
        WebViewCaptureTest.Client client = setClient();
        String url = servePage(httpServer, "/devices.html",
                               "<title>listing</title><script>navigator.mediaDevices.enumerateDevices().then(d => {"
                                   + "  document.title = 'inputs ' + d.filter(i => i.kind == 'audioinput').length;"
                                   + "});</script>");
        onMain(() -> getWebView().loadUrl(url));
        assertEquals("inputs 1", waitForTitle(client.titles, "inputs"));
    }

    @Test
    public void pageRecordsFromTheMicrophone() throws Throwable {
        startRecording(setClient());
    }

    // WPEView leaves the microphone on while the app is in the background, for apps that keep it with a foreground
    // service of the microphone type. An app under instrumentation runs with the priority of one, so Android does not
    // silence it.
    @Test
    public void microphoneKeepsRecordingInTheBackground() throws Throwable {
        WebViewCaptureTest.Client client = setClient();
        startRecording(client);

        goHome(scenarioRule.getScenario());
        // Longer than the few seconds that Android waits before it silences an app that left the screen.
        Thread.sleep(8000);
        assertNull("capture states", client.captureStates.poll());
        // The audio driver of the emulator gives silence for the rest of a recording once the screen changes, also
        // while the app stays in front.
        assumeFalse("The emulator loses its microphone", Build.HARDWARE.equals("ranchu"));
        assertTrue("silent in the background", measure(client) > 0);
    }
}
