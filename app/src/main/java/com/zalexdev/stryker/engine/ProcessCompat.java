package com.zalexdev.stryker.engine;

import android.os.Build;

/** Process.isAlive() and destroyForcibly() only exist from API 26; minSdk is 24. */
final class ProcessCompat {

    private ProcessCompat() {}

    static boolean isAlive(Process p) {
        try {
            p.exitValue();
            return false;
        } catch (IllegalThreadStateException e) {
            return true;
        }
    }

    static void destroyForcibly(Process p) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) p.destroyForcibly();
        else p.destroy();
    }
}
