package com.fongmi.android.tv.utils;

public class Github {

    public static final String OWNER = "PengShiQiang";
    public static final String REPO_NAME = "tangtv";
    public static final String REPO = OWNER + "/" + REPO_NAME;
    private static final String GITHUB_LATEST = "https://github.com/" + REPO + "/releases/latest/download";
    private static final String GITHUB_RELEASE = "https://github.com/" + REPO + "/releases/download";
    private static final String GITHUB_UPDATE_CHANNEL = GITHUB_RELEASE + "/update-channel";
    private static final String GITHUB_API = "https://api.github.com/repos/" + REPO + "/releases/tags";
    private static final String GITHUB_RELEASES_API = "https://api.github.com/repos/" + REPO + "/releases";
    private static final String GITHUB_RELEASE_ASSETS_API = "https://api.github.com/repos/" + REPO + "/releases/assets";

    public static String getChannelAsset(String name) {
        return GITHUB_UPDATE_CHANNEL + "/" + name;
    }

    public static String getGithubLatestAsset(String name) {
        return GITHUB_LATEST + "/" + name;
    }

    public static String getGithubReleaseAsset(String tag, String name) {
        return GITHUB_RELEASE + "/" + tag + "/" + name;
    }

    public static String getJson(String name) {
        return getGithubLatestAsset(name + ".json");
    }

    public static String getJson(String name, String channel) {
        return getGithubLatestAsset(name + ("beta".equals(channel) ? "-beta.json" : ".json"));
    }

    public static String getApk(String name) {
        return getGithubLatestAsset(name + ".apk");
    }

    public static String getApk(String name, String channel) {
        return getGithubLatestAsset(name + ("beta".equals(channel) ? "-beta.apk" : ".apk"));
    }

    public static String getAsset(String name, String channel) {
        return getGithubLatestAsset(name);
    }

    public static String getReleaseApi(String tag) {
        return GITHUB_API + "/" + tag;
    }

    public static String getReleasesApi() {
        return GITHUB_RELEASES_API + "?per_page=20";
    }

    public static String getLatestReleaseApi() {
        return GITHUB_RELEASES_API + "/latest";
    }

    public static String getReleaseAssetApi(long id) {
        return GITHUB_RELEASE_ASSETS_API + "/" + id;
    }
}