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

package org.wpewebkit.wpe;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.StructPollfd;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The limits on the images that WPEClipboard reads from the provider of another app. WebViewClipboardTest has the
 * pastes in pages.
 */
@RunWith(AndroidJUnit4.class)
public class WPEClipboardTest {
    private static final String FORMAT = "image/png";
    private static final Uri IMAGE_URI = Uri.parse("content://org.example.images/image.png");
    private static final byte[] IMAGE = {1, 2, 3};
    private static final long TIMEOUT_SECONDS = 10;

    private File file;

    @Before
    public void setUp() throws IOException {
        file = File.createTempFile("image", ".png",
                                   InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir());
        try (FileOutputStream stream = new FileOutputStream(file)) {
            stream.write(IMAGE);
        }
    }

    @After
    public void tearDown() {
        assertTrue(file.delete());
    }

    private @Nullable byte[] readImage(@NonNull ImageProvider provider) {
        Context context = new ContextWrapper(InstrumentationRegistry.getInstrumentation().getTargetContext()) {
            private final ContentResolver resolver = ContentResolver.wrap(provider);

            @Override
            public Context getApplicationContext() {
                return this;
            }

            @Override
            public ContentResolver getContentResolver() {
                return resolver;
            }
        };
        return new WPEClipboard(context, 0).readImage(IMAGE_URI, FORMAT);
    }

    private @NonNull AssetFileDescriptor openImageFile(long length) throws FileNotFoundException {
        return new AssetFileDescriptor(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), 0, length);
    }

    @Test
    public void testReadsTheImageOfAProvider() {
        assertArrayEquals(IMAGE, readImage(new ImageProvider() {
                              @Override
                              AssetFileDescriptor openImage(@NonNull CancellationSignal signal)
                                  throws FileNotFoundException {
                                  return openImageFile(AssetFileDescriptor.UNKNOWN_LENGTH);
                              }
                          }));
    }

    @Test
    public void testLeavesOutAnImageThatIsTooLarge() {
        assertNull(readImage(new ImageProvider() {
            @Override
            AssetFileDescriptor openImage(@NonNull CancellationSignal signal) throws FileNotFoundException {
                return openImageFile(WPEClipboard.MAX_IMAGE_BYTES + 1L);
            }
        }));
    }

    /** A provider that takes too long is told to stop, and the image that it gives later is not read. */
    @Test
    public void testGivesUpOnAProviderThatTakesTooLong() throws InterruptedException {
        CountDownLatch canceled = new CountDownLatch(1);
        assertNull(readImage(new ImageProvider() {
            @Override
            AssetFileDescriptor openImage(@NonNull CancellationSignal signal) throws FileNotFoundException {
                signal.setOnCancelListener(canceled::countDown);
                try {
                    canceled.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return openImageFile(AssetFileDescriptor.UNKNOWN_LENGTH);
            }
        }));
        assertTrue("The provider was not told to stop", canceled.await(0, TimeUnit.SECONDS));
    }

    /** A provider that opens a pipe and writes nothing learns that its image is not wanted: the pipe has no reader. */
    @Test
    public void testClosesAFileThatTakesTooLong() throws IOException, ErrnoException {
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        try (ParcelFileDescriptor writer = pipe[1]) {
            assertNull(readImage(new ImageProvider() {
                @Override
                AssetFileDescriptor openImage(@NonNull CancellationSignal signal) {
                    return new AssetFileDescriptor(pipe[0], 0, AssetFileDescriptor.UNKNOWN_LENGTH);
                }
            }));
            // Asked for no event, a poll of the pipe ends when its last reader leaves. A write would find that out too,
            // but it would also wake a reader that is still there.
            StructPollfd poll = new StructPollfd();
            poll.fd = writer.getFileDescriptor();
            assertEquals("The pipe still has a reader", 1,
                         Os.poll(new StructPollfd[] {poll}, (int)TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS)));
        }
    }

    /** The provider of another app, with a single image. */
    private abstract static class ImageProvider extends ContentProvider {
        abstract AssetFileDescriptor openImage(@NonNull CancellationSignal signal) throws FileNotFoundException;

        @Override
        public AssetFileDescriptor openTypedAssetFile(@NonNull Uri uri, @NonNull String mimeTypeFilter,
                                                      @Nullable Bundle opts, @Nullable CancellationSignal signal)
            throws FileNotFoundException {
            return openImage(signal);
        }

        @Override
        public boolean onCreate() {
            return true;
        }

        @Override
        public String getType(@NonNull Uri uri) {
            return FORMAT;
        }

        @Override
        public Cursor query(@NonNull Uri uri, @Nullable String[] projection, @Nullable String selection,
                            @Nullable String[] selectionArgs, @Nullable String sortOrder) {
            return null;
        }

        @Override
        public Uri insert(@NonNull Uri uri, @Nullable ContentValues values) {
            return null;
        }

        @Override
        public int delete(@NonNull Uri uri, @Nullable String selection, @Nullable String[] selectionArgs) {
            return 0;
        }

        @Override
        public int update(@NonNull Uri uri, @Nullable ContentValues values, @Nullable String selection,
                          @Nullable String[] selectionArgs) {
            return 0;
        }
    }
}
