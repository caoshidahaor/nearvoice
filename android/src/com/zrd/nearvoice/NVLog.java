package com.zrd.nearvoice;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 同时写 logcat 和 App 外部目录文件，绕过部分厂商的 logcat 过滤 */
public class NVLog {
    private static File file;
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    static void init(Context c) {
        try {
            File dir = c.getExternalFilesDir(null);
            if (dir != null) {
                file = new File(dir, "nv.log");
                if (file.length() > 512 * 1024) {
                    // 简单截断，避免无限增长
                    file.delete();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    static void log(String tag, String msg) {
        Log.i(tag, msg);
        if (file == null) return;
        try {
            FileWriter w = new FileWriter(file, true);
            w.write(FMT.format(new Date()) + " " + tag + " " + msg + "\n");
            w.close();
        } catch (Throwable ignored) {
        }
    }

    static void err(String tag, String msg, Throwable t) {
        Log.e(tag, msg, t);
        if (file == null) return;
        try {
            FileWriter w = new FileWriter(file, true);
            w.write(FMT.format(new Date()) + " " + tag + " ERR " + msg
                    + (t == null ? "" : (" " + t)) + "\n");
            w.close();
        } catch (Throwable ignored) {
        }
    }

    static String path() {
        return file == null ? "null" : file.getAbsolutePath();
    }
}
