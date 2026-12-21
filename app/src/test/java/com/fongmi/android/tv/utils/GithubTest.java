package com.fongmi.android.tv.utils;

import org.junit.Test;

import java.net.URI;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class GithubTest {

    private static final String REPO = "https://github.com/PengShiQiang/tangtv";

    @Test
    public void updateChannelAssetsShareProxyableGithubReleaseDomain() {
        String stable = Github.getChannelAsset("mobile-arm64_v8a.json");
        String beta = Github.getChannelAsset("mobile-arm64_v8a-beta.json");

        assertEquals("github.com", URI.create(stable).getHost());
        assertEquals(URI.create(stable).getHost(), URI.create(beta).getHost());
        assertTrue(stable.contains("/releases/download/update-channel/"));
        assertTrue(beta.contains("/releases/download/update-channel/"));
        assertEquals(REPO + "/releases/download/update-channel/mobile-arm64_v8a.json", stable);
        assertEquals(REPO + "/releases/download/update-channel/mobile-arm64_v8a-beta.json", beta);
    }

    @Test
    public void releaseAndApiUrlsPointAtChengyingTvRepository() {
        assertEquals("PengShiQiang/tangtv", Github.REPO);
        assertEquals(REPO + "/releases/latest/download/mobile-arm64_v8a.apk", Github.getApk("mobile-arm64_v8a"));
        assertEquals(REPO + "/releases/download/v5.6.0-202612211530/ChengyingTV-arm64-v8a.apk",
                Github.getGithubReleaseAsset("v5.6.0-202612211530", "ChengyingTV-arm64-v8a.apk"));
        assertEquals("https://api.github.com/repos/PengShiQiang/tangtv/releases/latest", Github.getLatestReleaseApi());
        assertEquals("https://api.github.com/repos/PengShiQiang/tangtv/releases/tags/v5.6.0-202612211530",
                Github.getReleaseApi("v5.6.0-202612211530"));
        assertEquals("https://api.github.com/repos/PengShiQiang/tangtv/releases/assets/123", Github.getReleaseAssetApi(123));
    }
}