package com.folio.utils;

import com.folio.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class VideoLinkResolverTest {
    private final List<String> checked = new ArrayList<>();
    private String location;
    private final VideoLinkResolver resolver = new VideoLinkResolver() {
        @Override void checkPublic(String host) { checked.add(host); }
        @Override String location(URI uri) throws IOException {
            if (location == null) throw new IOException("unavailable");
            return location;
        }
    };

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            BV1xx411c7mD | https://www.bilibili.com/video/BV1xx411c7mD
            av170001 | https://www.bilibili.com/video/av170001
            【公开课】https://m.bilibili.com/video/BV1xx411c7mD/?t=45&p=2&spm=xx。 | https://www.bilibili.com/video/BV1xx411c7mD?p=2
            bilibili.com/video/AV42/?p=3 | https://www.bilibili.com/video/av42?p=3
            https://youtu.be/dQw4w9WgXcQ?si=xxx | https://www.youtube.com/watch?v=dQw4w9WgXcQ
            https://m.youtube.com/watch?list=PL1&v=dQw4w9WgXcQ&t=42 | https://www.youtube.com/watch?v=dQw4w9WgXcQ
            https://youtube.com/shorts/dQw4w9WgXcQ?si=xx | https://www.youtube.com/watch?v=dQw4w9WgXcQ
            https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ | https://www.youtube.com/watch?v=dQw4w9WgXcQ
            https://www.youtube.com/live/dQw4w9WgXcQ | https://www.youtube.com/watch?v=dQw4w9WgXcQ
            https://www.douyin.com/user/abc?modal_id=12345 | https://www.douyin.com/video/12345
            https://www.iesdouyin.com/share/video/12345/?x=1 | https://www.douyin.com/video/12345
            https://cdn.example/video.mp4?token=abc+%2F%3D&v=1! | https://cdn.example/video.mp4?token=abc+%2F%3D&v=1!
            vimeo.com/12345 | https://vimeo.com/12345
            """)
    void normalizesSingleVideos(String raw, String expected) {
        assertEquals(expected, resolver.resolve(raw).toString());
        assertEquals(List.of(URI.create(expected).getHost()), checked);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not a URL", "ftp://example.com/video", "file:///tmp/sample", "http://localhost/",
            "https://name:secret@example.org/video", "https://www.youtube.com/watch?list=PL123", "youtu.be/bad",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ&v=abcdefghijk", "https://b23.tv/",
            "https://www.bilibili.com/video/av12?p=0", "bilibili.com/video/av12?p=2&p=3", "bilibili.com/video/x",
            "https://www.douyin.com/user/abc", "https://a.com/v https://b.com/v", "https://a.com:99999/v"})
    void rejectsBadInputsBeforeDns(String input) {
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(input));
        assertTrue(checked.isEmpty());
    }

    @Test
    void onlyAllowsShortLinksToTheCorrespondingPlatform() {
        location = "https://m.bilibili.com/video/BV1xx411c7mD?p=2";
        assertEquals("https://www.bilibili.com/video/BV1xx411c7mD?p=2", resolver.resolve("b23.tv/ab12").toString());
        assertEquals(List.of("b23.tv", "www.bilibili.com"), checked);
        location = "https://www.iesdouyin.com/share/video/12345/";
        assertEquals("https://www.douyin.com/video/12345", resolver.resolve("分享 https://v.douyin.com/a-b_/ 看视频").toString());
        location = "https://unrelated.example/video/av123";
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve("b23.tv/ab12"));
        assertFalse(checked.contains("unrelated.example"));
        location = null;
        assertThrows(BusinessException.class, () -> resolver.resolve("b23.tv/ab12"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "192.168.1.2", "10.1.2.3", "100.64.0.1", "169.254.169.254",
            "192.0.2.1", "203.0.113.9", "198.18.0.1", "[::1]", "[fd00::1]", "[2001:db8::2]"})
    void filtersLocalAndReservedNetworks(String host) throws Exception {
        assertFalse(VideoLinkResolver.isPublic(InetAddress.getByName(host)));
        assertThrows(IllegalArgumentException.class, () -> new VideoLinkResolver().resolve("http://" + host + "/test.mp4"));
    }
}
