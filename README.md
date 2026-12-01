# WPE Android

[![LGPLv2.1 License](https://img.shields.io/badge/License-LGPLv2.1-blue.svg?style=flat)](/LICENSE.md)
[![CI build](https://github.com/Igalia/wpe-android/actions/workflows/build.yml/badge.svg)](https://github.com/Igalia/wpe-android/actions/workflows/build.yml)

![logo](/logo.png)

[WPE WebKit](https://wpewebkit.org/) port for Android.

## Android WebView API

`org.wpewebkit.wpeview.WebView` wraps the WPE WebKit browser engine in a reusable
Android library. It serves a similar purpose to Android's built-in WebView and
uses a familiar widget, settings, client, and cookie-management API.

See [Android API Architecture](docs/architecture.md) for the current API
layers, ownership rules, and where to add new code.

Setting up `WebView` in your Android application is fairly simple.

(TODO: package, distribute and document installation)

First, add the `WebView` widget to your
[Activity layout](https://developer.android.com/training/basics/firstapp/building-ui):

```xml
<org.wpewebkit.wpeview.WebView
        android:id="@+id/web_view"
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        tools:context=".MainActivity"/>
```

And next, wire it in your Activity implementation to start using the API, for example, to load an URL:

```kotlin
override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.activity_main)

    val browser = findViewById(R.id.web_view)
    browser?.loadUrl(INITIAL_URL)
}
```

Note that applications that want to subclass `android.app.Application`
*must* use `org.wpewebkit.WPEApplication` as their base class instead.

To see WPE Android in action check the [tools](tools) folder.

## Setting up your environment

A "bootstrap" Python script is available to **fetch** or **build** the dependencies needed by wpe-android.

Besides [python3](https://www.python.org/downloads/), additional dependencies are required:

### Dependencies needed for fetching

 * `readelf` is needed to identify wpe-android direct or indirect dependencies
 * `tar` is needed to unpack downloaded dependencies

### Dependencies needed for building

 * `git` is needed to check out Cerbero
 * `python3-distro` and `python3-venv` are needed by Cerbero
 * `ruby` and `unifdef` are required to  build WPE WebKit. On distros such as Arch Linux, you will need to include `ruby-getoptlong` and `ruby-erb`

## Using the bootstrap script

### Getting the dependencies

WPE Android depends on a considerable amount of libraries,
including [WPEWebKit](https://github.com/WebPlatformForEmbedded/WPEWebKit)
and GStreamer.
To ease the cross-compilation process we use
[Cerbero](https://gitlab.freedesktop.org/gstreamer/cerbero). To set all things up run:

```bash
./tools/scripts/bootstrap.py
```

This command will fetch the required binaries and place them in the expected location.

### Building the dependencies

If you want to build (and/or modify) the dependencies you can pass the `--build` option:

```bash
./tools/scripts/bootstrap.py --build
```

To run on the Android emulator, must use x86_64 build:
```bash
./tools/scripts/bootstrap.py --build --arch=x86_64
```

This command will fetch `Cerbero`, the Android NDK and a bunch of dependencies required
to cross-compile WPE Android dependencies. The process takes a significant amount of time.

You can optionally create a debug build of WPEWebKit passing the `--debug` option to the bootstrap command:

```bash
./tools/scripts/bootstrap.py --build --debug
```

Finally, the bootstrap option accepts the `--arch` option to set the target architecture.
Currently supported architectures are `arm64` and `x86_64`.

For example, device debug build dependencies can be generated using
```bash
./tools/scripts/bootstrap.py --build --debug --arch=arm64
```

The arm64 WPEWebKit is optimized with a profile trained on a device once Cerbero's recipe pins one. To make an app
that trains a profile, pass `--pgo-generate`; see [docs/pgo.md](docs/pgo.md).

## Android tools

### 1. NDK installation and initial setup

Once the bootstrap process is done and all the dependencies are cross-compiled and installed,
you should be able to generate android project from gradle files.

A requirement to use gradle is to have the Android NDK. If you dont have one we have a script that
helps downloading and deploying the version of the NDK that are currently using:

```bash
./tools/scripts/install-android-ndk.sh
```

The script downloads the SDK, validates the licenses and installs some of the packages, then it creates
a default Android emulator to use with WPE.

After installtion and build, you can to run gradle to generate the package:

```bash
export ANDROID_HOME=$HOME/Android/Sdk
./gradlew assembleDebug
```

This will generate APKs in directory `tools/webdriver/build/outputs/apk/debug`

### 2. Installing WPE

To install APK in device or emulator,
```bash
adb install ./tools/minibrowser/build/outputs/apk/debug/minibrowser-x86_64-debug.apk
```

To open a page in MiniBrowser from the command line,
```bash
adb shell am start -n org.wpewebkit.tools.minibrowser/.MainActivity -d igalia.com
```

The URL goes through two shells, the local one and the one on the device.
If it has a `&` or other special characters, quote it twice:
```bash
adb shell am start -n org.wpewebkit.tools.minibrowser/.MainActivity -d "'https://example.com/?a=1&b=2'"
```

### 3. Using the emulator
To run the emulator, do:
```bash
androidemulator @WPE
```
You can run the emulator in the background as usual in a shell with "&".

If you see issues with graphics, you may need to use software gpu emulation:
```bash
androidemulator @WPE -gpu software
```

In case of a crash, you get the bug report with:
```bash
adb bugreport
```

To get logs in real time:
```bash
adb logcat
```



## Web Inspector

To enable Web Inspector access, you need to enable the remote inspector server and developer extras.

#### **1. Forward the Remote Inspector Port**

Before launching the application, ensure that the attached device or emulator is started. In the terminal, issue the following command:

```bash
adb forward tcp:5000 tcp:5000
```

#### **2. Enable Remote Inspector and Developer Extras**

Enable the remote inspector server before creating any `WebContext`, then turn
on developer extras on the view's settings:

```kotlin
WebContext.enableRemoteInspector(5000, true)

val view = WebView(uiContext, webContext).apply {
    settings.developerExtrasEnabled = true
    loadUrl("https://www.wpewebkit.org")
}
```

#### **3. Access the Web Inspector**

After completing the above steps, you can access the Web Inspector by opening the following URL in any browser:

[http://127.0.0.1:5000](http://127.0.0.1:5000)

## WebDriver

Following demostrates how to run a simple webdriver script on emulator

### 1. Create python virtual environment for Selenium

Create directory for Selenium (to any location you want)

```bash
python3 -m venv venv
source venv/bin/activate
pip install selenium
```

### 2. Create python Selenium script

Save the following as `simple_test.py`

```bash
from selenium import webdriver

options = webdriver.WPEWebKitOptions()
# Custom browser
options.binary_location = "/"
# Extra browser arguments
options.add_argument("--automation")
# Remove incompatible capabilities keys
del(options._caps["platform"])
del(options._caps["version"])

driver = webdriver.Remote(command_executor="http://127.0.0.1:8888", options=options)
driver.get('http://www.wpewebkit.org')
driver.quit()
```

### 3. Run webdriver application on emulator

From android studio run webdriver application on x86-64 emulator.
After emulator has started issue following on terminal

```bash
adb forward tcp:8888 tcp:8888
```
### 4. Run WebDriver Selenium tests

From Selenium directory created previously run

```bash
python3 ./simple_test.py
```

## Declaring dependencies

To add a dependency on WPEView, you must add the Maven Central repository to your project. Read [Maven Central repository](https://central.sonatype.org/consume/consume-gradle/) for more information.

Add the dependencies for the artifacts you need in the `build.gradle` file for your app or module:

```groovy
dependencies {
    implementation "org.wpewebkit.wpeview:wpeview:0.3.0"
}
```

For more information about dependencies, see [Add build dependencies](https://developer.android.com/studio/build/dependencies).


## Known issues and limitations
* The universal wpewebkit bootstrap package is not yet supported.
* The scripts and build have only been tested in Linux.
