package com.fongmi.android.tv.ui;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertTrue;

public class TypeAdapterHomeTabTest {

    @Test
    public void addAllReplacesPreviousTabsAndCollapsesDuplicateRecommendationTabs() throws Exception {
        String source = read("app/src/mobile/java/com/fongmi/android/tv/ui/adapter/TypeAdapter.java");
        int start = source.indexOf("public void addAll(Result result)");
        int end = source.indexOf("private static String normalize", start);
        assertTrue(start >= 0 && end > start);
        String addAll = source.substring(start, end);
        assertTrue(addAll.contains("mItems.clear();"));
        assertTrue(!addAll.contains("mItems.addAll(result.getTypes())"));
        assertTrue(addAll.contains("new HashSet<>()"));
        assertTrue(addAll.contains("ids.add(\"home\")"));
        assertTrue(addAll.contains("names.add(normalize(home.getTypeName()))"));
        assertTrue(addAll.contains("if (!id.isEmpty() && !ids.add(id)) continue;"));
        assertTrue(addAll.contains("if (!name.isEmpty() && !names.add(name)) continue;"));
    }

    private static String read(String relative) throws Exception {
        Path path = Path.of(relative);
        if (!Files.exists(path) && relative.startsWith("app/")) path = Path.of(relative.substring(4));
        return Files.readString(path, StandardCharsets.UTF_8);
    }
}