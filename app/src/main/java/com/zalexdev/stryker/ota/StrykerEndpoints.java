package com.zalexdev.stryker.ota;

public final class StrykerEndpoints {

    public static final String REPO = com.zalexdev.stryker.BuildConfig.REPO;

    public static final String GITHUB_REPO = "https://github.com/" + REPO;

    public static final String MANIFEST_URL =
            "https://raw.githubusercontent.com/" + REPO + "/main/stryker_manifest.json";

    public static final String PREFS = "stryker_ota";

    private StrykerEndpoints() {
    }
}
