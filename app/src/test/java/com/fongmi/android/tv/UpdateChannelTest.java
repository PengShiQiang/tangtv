package com.fongmi.android.tv;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class UpdateChannelTest {

    @Test
    public void updaterShortCircuitsOnStaticChannelManifestBeforeGithubApi() throws Exception {
        String source = read(findMainJavaPath().resolve(Path.of("com", "fongmi", "android", "tv", "Updater.java")));
        String method = between(source, "private Update getUpdate", "private Update getGithubStableUpdate");

        int channelAsset = method.indexOf("Github.getChannelAsset");
        int shortCircuit = method.indexOf("hasManifest()) return", channelAsset);
        int betaApi = method.indexOf("getGithubBetaUpdate", shortCircuit);
        int stableApi = method.indexOf("getGithubStableUpdate", shortCircuit);

        assertTrue("The fixed GitHub channel manifest must be tried first", channelAsset >= 0);
        assertTrue("A valid static manifest must prevent an unnecessary GitHub API request", shortCircuit > channelAsset);
        assertTrue("The beta GitHub Releases API must be fallback-only", betaApi > shortCircuit);
        assertTrue("The stable GitHub Releases API must be fallback-only", stableApi > shortCircuit);
    }

    @Test
    public void updaterUsesOnlyTheChengyingTvGithubRepository() throws Exception {
        String updater = read(findMainJavaPath().resolve(Path.of("com", "fongmi", "android", "tv", "Updater.java")));
        String github = read(findMainJavaPath().resolve(Path.of("com", "fongmi", "android", "tv", "utils", "Github.java")));

        assertFalse("Updater must not fall back to the old CNB manifests", updater.contains("getCnbMirrorAsset"));
        assertFalse("Github helper must not reference the upstream CNB mirror", github.contains("cnb.cool"));
        assertFalse("Github helper must not point at the upstream webhtv repository", github.contains("Silent1566"));
        assertTrue("Github helper must point at the new repository", github.contains("PengShiQiang"));
        assertTrue("Github helper must point at the new repository", github.contains("tangtv"));
    }

    @Test
    public void releaseWorkflowAutoBuildsAndPublishesOnMainPush() throws Exception {
        String workflow = read(findRepoPath().resolve(Path.of(".github", "workflows", "android-release.yml")));

        assertTrue("Pushing to main must trigger the workflow",
                workflow.contains("push:\n    branches:\n      - main"));
        assertTrue("The workflow must build the same mobile arm64 debug-variant APK that is released",
                workflow.contains(":app:assembleMobileArm64_v8aDebug"));
        assertTrue("The APK must embed the release tag rather than the local timestamp",
                workflow.contains("WEBHTV_RELEASE_TAG: ${{ steps.meta.outputs.tag }}"));
        assertTrue("CI must restore the debug keystore to keep APK signature compatible",
                workflow.contains("ANDROID_DEBUG_KEYSTORE_BASE64"));
        assertTrue("The workflow must publish the APK and manifest to a GitHub Release",
                workflow.contains("gh release create \"$TAG\"")
                        && workflow.contains("dist/*.apk dist/*.json"));
    }

    @Test
    public void releaseWorkflowPublishesManifestsToFixedChannelRelease() throws Exception {
        String workflow = read(findRepoPath().resolve(Path.of(".github", "workflows", "android-release.yml")));
        String publishStep = between(workflow, "- name: Publish update channel manifests", "- name: Upload workflow artifacts");

        assertTrue("The workflow should reserve a fixed release tag for channel manifests",
                workflow.contains("UPDATE_CHANNEL_TAG: update-channel"));
        assertTrue("Both update channels must remain visible in mobile release builds",
                workflow.contains("--tests '*UpdateChannelTest'")
                        && workflow.contains("--tests '*GithubTest'")
                        && workflow.contains("--tests '*GithubProxyTest'"));
        assertTrue("The fixed channel release must be a prerelease so it cannot replace the stable latest release",
                publishStep.contains("--prerelease"));
        assertTrue("Every release should replace the stable channel manifest",
                publishStep.contains("gh release upload \"$UPDATE_CHANNEL_TAG\" dist/mobile-arm64_v8a.json --clobber"));
    }

    @Test
    public void releaseWorkflowSerializesUpdatesToTheSharedChannelRelease() throws Exception {
        String workflow = read(findRepoPath().resolve(Path.of(".github", "workflows", "android-release.yml")));

        assertTrue("Releases must not update the shared update-channel release concurrently",
                workflow.contains("concurrency:\n  group: android-release-update-channel\n  cancel-in-progress: false"));
    }

    @Test
    public void releaseWorkflowCanRepairAnExistingReleaseOnRetry() throws Exception {
        String workflow = read(findRepoPath().resolve(Path.of(".github", "workflows", "android-release.yml")));
        String resolveStep = between(workflow, "- name: Resolve release tag", "- name: Run regression tests and build APK");
        String releaseStep = between(workflow, "- name: Create GitHub Release", "- name: Publish update channel manifests");

        assertTrue("The default tag must remain stable when the same commit is retried",
                resolveStep.contains("git show -s --format=%ct \"$GITHUB_SHA\""));
        assertTrue("A different commit with the same timestamp must get a unique tag",
                resolveStep.contains("TAG=\"v${VERSION_NAME}-${TAG_TIME}-${SHORT_SHA}\""));
        assertTrue("A retry must detect an already-created GitHub Release",
                releaseStep.contains("TAG=\"${{ steps.meta.outputs.tag }}\"")
                        && releaseStep.contains("if gh release view \"$TAG\""));
        assertTrue("A retry must repair partially uploaded release assets",
                releaseStep.contains("gh release upload \"$TAG\" dist/*.apk dist/*.json --clobber"));
        assertTrue("A retry must refresh the release title and notes",
                releaseStep.contains("gh release edit \"$TAG\""));
    }

    private static String between(String source, String start, String end) {
        int from = source.indexOf(start);
        int to = source.indexOf(end, from + start.length());
        return source.substring(from, to);
    }

    private static String read(Path path) throws Exception {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8)
                .replace("\r\n", "\n")
                .replace('\r', '\n');
    }

    private static Path findMainJavaPath() {
        Path moduleRelative = Path.of("src", "main", "java");
        if (Files.exists(moduleRelative)) return moduleRelative;
        return Path.of("app", "src", "main", "java");
    }

    private static Path findRepoPath() {
        if (Files.exists(Path.of(".github"))) return Path.of("");
        return Path.of("..");
    }
}