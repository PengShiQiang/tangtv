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

    private static String read(String relative) throws Exception {
        Path path = Path.of(relative);
        if (!Files.exists(path) && relative.startsWith("app/")) path = Path.of(relative.substring(4));
        return Files.readString(path, StandardCharsets.UTF_8);
    }
}