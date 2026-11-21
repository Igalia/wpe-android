/**
 * Copyright (C) 2025 Igalia S.L. <info@igalia.com>
 *   Author: Adrian Perez de Castro <aperez@igalia.com>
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

package org.wpewebkit;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Environment;
import android.os.Process;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import androidx.annotation.NonNull;

import java.io.File;

public class WPEApplication extends Application {
    static final String LOGTAG = "WPEApplication";

    public enum ProcessKind {
        MAIN {
            @Override
            public String[] getLibraryNames() {
                return new String[] {"WPEAndroidRuntime"};
            }
        },
        NETWORK {
            @Override
            public String[] getLibraryNames() {
                return new String[] {"WPEAndroidService"};
            }
        },
        WEBCONTENT {
            @Override
            public String[] getLibraryNames() {
                return new String[] {"gstreamer-1.0", "WPEAndroidService"};
            }
        },
        WEBDRIVER {
            @Override
            public String[] getLibraryNames() {
                return new String[] {"WPEWebDriver", "WPEAndroidService"};
            }
        };

        @NonNull
        abstract public String[] getLibraryNames();
    }

    private static final ProcessKind getProcessKind() {
        String name = getProcessName();
        int colonPosition = name.indexOf(':');
        if (colonPosition < 0)
            return ProcessKind.MAIN;

        name = name.substring(colonPosition + 1).replaceAll("[0-9]", "");
        switch (name) {
        case "WPEWebProcess":
            return ProcessKind.WEBCONTENT;
        case "WPENetworkProcess":
            return ProcessKind.NETWORK;
        case "WPEWebDriverProcess":
            return ProcessKind.WEBDRIVER;
        default:
            throw new IllegalStateException("Cannot derive process kind from '" + getProcessName() + "'");
        }
    }

    public static final ProcessKind processKind = getProcessKind();

    // The instrumented libWPEWebKit of PGO training (docs/pgo.md) writes its profile where LLVM_PROFILE_FILE says,
    // which the profile runtime reads when the library is loaded; its default path does not exist on Android.
    // Training runs opt in by creating files/pgo in the app's data directory:
    // adb shell run-as <package> mkdir -p files/pgo
    private static void setProfileFileForTraining() {
        // There is no Context to ask for getFilesDir() yet: build the app's data directory for its user, whose
        // number is the app's uid / 100000 (each user has a range of 100000 uids).
        String packageName = getProcessName().split(":")[0];
        String userDirectory = "user/" + Process.myUid() / 100000;
        File directory = new File(Environment.getDataDirectory(), userDirectory + "/" + packageName + "/files/pgo");
        if (!directory.isDirectory())
            return;
        try {
            // One file per process (%p) and instrumented library (%m: the web and network processes also load
            // libWPEWebDriver, whose profile runtime would otherwise rewrite the same file under libWPEWebKit's
            // mapping), written continuously (%c): Android ends app processes with SIGKILL, or with _exit() on
            // System.exit(), so the profile runtime's atexit writer never runs. The instrumented packages are built
            // for continuous mode.
            String path = directory.getPath() + "/wk-%p-%m%c.profraw";
            Os.setenv("LLVM_PROFILE_FILE", path, true);
            // The profile runtime reports its errors on stderr, which Android discards: this line is the only
            // sign in logcat that a process will write a profile.
            Log.i(LOGTAG, "LLVM_PROFILE_FILE=" + path);
        } catch (ErrnoException e) {
            Log.e(LOGTAG, "Cannot set LLVM_PROFILE_FILE", e);
        }
    }

    static {
        setProfileFileForTraining();
        final String libraries[] = processKind.getLibraryNames();
        Log.d(LOGTAG, "Process: " + processKind.toString() + " - Libraries: " + String.join(", ", libraries));
        for (String libraryName : libraries)
            System.loadLibrary(libraryName);
    }

    public WPEApplication() {
        super();
        if (processKind == ProcessKind.MAIN)
            registerActivityLifecycleCallbacks(new org.wpewebkit.wpe.WPEActivityObserver());
    }
}
