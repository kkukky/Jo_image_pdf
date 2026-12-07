package com.jo.imagepdf;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;

import java.io.File;
import java.io.IOException;

final class ImageUtil {
    private ImageUtil() {}

    /** 긴 변이 maxEdge 이하가 되도록 줄여서 읽고, EXIF 회전을 반영한다. 실패하면 null. */
    static Bitmap decodeScaled(File f, int maxEdge) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
        if (b == null) return null;

        int big = Math.max(b.getWidth(), b.getHeight());
        if (big > maxEdge) {
            float k = (float) maxEdge / big;
            int nw = Math.max(1, Math.round(b.getWidth() * k));
            int nh = Math.max(1, Math.round(b.getHeight() * k));
            Bitmap scaled = Bitmap.createScaledBitmap(b, nw, nh, true);
            if (scaled != b) {
                b.recycle();
                b = scaled;
            }
        }

        Matrix m = matrixFor(orientation(f));
        if (m != null) {
            Bitmap rotated = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
            if (rotated != b) {
                b.recycle();
                b = rotated;
            }
        }
        return b;
    }

    private static int orientation(File f) {
        try {
            ExifInterface ei = new ExifInterface(f.getAbsolutePath());
            return ei.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (IOException e) {
            return ExifInterface.ORIENTATION_NORMAL;
        }
    }

    private static Matrix matrixFor(int orientation) {
        Matrix m = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_ROTATE_90:
                m.postRotate(90);
                return m;
            case ExifInterface.ORIENTATION_ROTATE_180:
                m.postRotate(180);
                return m;
            case ExifInterface.ORIENTATION_ROTATE_270:
                m.postRotate(270);
                return m;
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                m.postScale(-1, 1);
                return m;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                m.postScale(1, -1);
                return m;
            case ExifInterface.ORIENTATION_TRANSPOSE:
                m.postRotate(90);
                m.postScale(-1, 1);
                return m;
            case ExifInterface.ORIENTATION_TRANSVERSE:
                m.postRotate(270);
                m.postScale(-1, 1);
                return m;
            default:
                return null;
        }
    }
}
