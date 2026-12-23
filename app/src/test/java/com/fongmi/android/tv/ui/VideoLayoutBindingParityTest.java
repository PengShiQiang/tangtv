package com.fongmi.android.tv.ui;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertTrue;

public class VideoLayoutBindingParityTest {

    private static final String[] LAYOUTS = {
        "app/src/mobile/res/layout/activity_video.xml",
        "app/src/mobile/res/layout-land/activity_video.xml",
        "app/src/mobile/res/layout-sw600dp/activity_video.xml",
        "app/src/mobile/res/layout-sw600dp-land/activity_video.xml"
    };

    @Test
    public void everyVideoLayoutProvidesControlsBoundByVideoActivity() throws Exception {
        for (String layout : LAYOUTS) {
            String xml = read(layout);
            assertTrue(layout + " is missing historyResume", xml.contains("@+id/historyResume"));
            assertTrue(layout + " is missing downloadAction", xml.contains("@+id/downloadAction"));
            assertTrue(layout + " is missing audioListenAction", xml.contains("@+id/audioListenAction"));
        }
    }

    @Test
    public void landscapeLiveLayoutWithoutInfoPanelIsGuarded() throws Exception {
        String live = read("app/src/mobile/java/com/fongmi/android/tv/ui/activity/LiveActivity.java");
        assertTrue(live.contains("if (mBinding.liveLogoFallback != null)"));
        assertTrue(live.contains("if (mBinding.liveLogo != null) mChannel.loadLogo(mBinding.liveLogo);"));
        assertTrue(live.contains("if (mBinding.liveProgram == null || mBinding.liveProgramNext == null) return;"));
    }

    @Test
    public void themeDetailDoesNotCoverThemedPageWithLegacyNativeLoading() throws Exception {
        String xml = read("app/src/main/res/layout/activity_web_theme_detail.xml");
        String activity = read("app/src/main/java/com/fongmi/android/tv/ui/activity/WebThemeDetailActivity.java");
        assertTrue(xml.contains("android:background=\"#070B18\""));
        assertTrue(!xml.contains("@+id/loading"));
        assertTrue(!activity.contains("mBinding.loading"));
    }

    @Test
    public void videoDetailLoadingOverlayOnlyCoversDetailContentOnEveryLayout() throws Exception {
        for (String layout : LAYOUTS) {
            String xml = read(layout);
            int start = xml.indexOf("<com.fongmi.android.tv.ui.custom.ProgressLayout");
            int end = xml.indexOf("</com.fongmi.android.tv.ui.custom.ProgressLayout>");
            assertTrue(layout + " is missing ProgressLayout", start >= 0 && end > start);
            String progress = xml.substring(start, end);
            assertTrue(layout + " progress layout must contain detail scroll content", progress.contains("android:id=\"@+id/scroll\""));
            assertTrue(layout + " progress layout must not wrap player video", !progress.contains("android:id=\"@+id/video\""));
            assertTrue(layout + " progress layout must not wrap title row", !progress.contains("android:id=\"@+id/titleRow\""));
            assertTrue(layout + " progress layout must not wrap status bar", !progress.contains("android:id=\"@+id/statusBar\""));
            assertTrue(layout + " should keep relative positioning for the player", xml.contains("<RelativeLayout"));
        }
    }

    @Test
    public void padLiveDefaultsToEmbeddedStandardModeLikePhone() throws Exception {
        String settings = read("app/src/main/java/com/fongmi/android/tv/setting/PlayerSetting.java");
        assertTrue(settings.contains("Prefers.getInt(\"pad_live_mode\", PAD_LIVE_STANDARD)"));
    }

    private static String read(String relative) throws Exception {
        Path path = Path.of(relative);
        if (!Files.exists(path) && relative.startsWith("app/")) path = Path.of(relative.substring(4));
        return Files.readString(path, StandardCharsets.UTF_8);
    }
}