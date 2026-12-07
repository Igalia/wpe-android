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

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * A provider of the test app, as the private files of an app would be, not exported but readable by apps that it gives
 * a URI permission to: a PNG image for a path that ends in .png, and a text for any other. WebViewClipboardTest checks
 * that pages cannot paste them.
 */
public class TestPrivateFilesProvider extends ContentProvider {
    public static final String AUTHORITY = "org.wpewebkit.test.privatefiles";
    public static final String TEXT = "private text";

    public static @NonNull Uri uri(@NonNull String path) { return Uri.parse("content://" + AUTHORITY + "/" + path); }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public @Nullable String getType(@NonNull Uri uri) {
        return isImage(uri) ? "image/png" : "text/plain";
    }

    private static boolean isImage(@NonNull Uri uri) { return uri.getPath() != null && uri.getPath().endsWith(".png"); }

    @Override
    public @Nullable ParcelFileDescriptor openFile(@NonNull Uri uri, @NonNull String mode)
        throws FileNotFoundException {
        File file = new File(getContext().getCacheDir(), isImage(uri) ? "private.png" : "private.txt");
        try (FileOutputStream stream = new FileOutputStream(file)) {
            if (isImage(uri)) {
                Bitmap bitmap = Bitmap.createBitmap(4, 3, Bitmap.Config.ARGB_8888);
                bitmap.eraseColor(Color.RED);
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream);
            } else {
                stream.write(TEXT.getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public @Nullable Cursor query(@NonNull Uri uri, @Nullable String[] projection, @Nullable String selection,
                                  @Nullable String[] selectionArgs, @Nullable String sortOrder) {
        return null;
    }

    @Override
    public @Nullable Uri insert(@NonNull Uri uri, @Nullable ContentValues values) {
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
