package com.folio.utils;

import com.folio.common.ErrorCode;
import com.folio.exception.BusinessException;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** 只改写已知的视频页。通用直链可能有签名，不能重新编码或重排查询参数。 */
@Component
public class VideoLinkResolver {
    private static final Pattern LINK = Pattern.compile("(?iu)https?://[^\\s<>\"“”【】。，！？；、（）]+");
    private static final Pattern BILI_ID = Pattern.compile("(?i)BV[a-z0-9]{10}|av[0-9]+");
    private static final Set<String> BILI = Set.of("bilibili.com", "www.bilibili.com", "m.bilibili.com");
    private static final Set<String> DOUYIN = Set.of("douyin.com", "www.douyin.com", "www.iesdouyin.com", "iesdouyin.com");
    private static final Set<String> YOUTUBE = Set.of("youtube.com", "www.youtube.com", "m.youtube.com",
            "music.youtube.com", "youtu.be", "www.youtube-nocookie.com");

    public URI resolve(String input) {
        URI uri = parse(input);
        String host = host(uri);
        if (host.equals("b23.tv") || host.equals("v.douyin.com")) {
            if (!uri.getRawPath().matches("/[A-Za-z0-9_-]+/?")) throw invalid();
            // 短链只访问固定站点，禁止自动跟随跳转。只接受同平台的视频目标。
            URI shortLink = URI.create("https://" + host + uri.getRawPath());
            checkPublic(host);
            try {
                uri = parse(shortLink.resolve(location(shortLink)).toString());
            } catch (IOException | IllegalArgumentException e) {
                throw new BusinessException(ErrorCode.UNPROCESSABLE, "短链接无法展开，请粘贴原视频页面地址");
            }
            if (!(host.equals("b23.tv") ? BILI : DOUYIN).contains(host(uri))) throw invalid();
        }
        URI canonical = canonicalize(uri);
        checkPublic(host(canonical));
        return canonical;
    }

    static URI parse(String input) {
        if (input == null || input.isBlank()) throw new IllegalArgumentException("视频链接不能为空");
        if (input.length() > 8192) throw new IllegalArgumentException("视频链接过长");
        String value = input.strip();
        if (BILI_ID.matcher(value).matches()) value = "https://www.bilibili.com/video/" + value;
        var match = LINK.matcher(value);
        if (match.find()) {
            if (!value.equals(match.group())) value = match.group().replaceFirst("[.,;!?)\\]》]+$", "");
            if (match.find()) throw new IllegalArgumentException("一次只能导入一个视频链接");
        } else if (!value.contains("://")) {
            value = "https://" + value;
        }
        URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException e) {
            throw invalid();
        }
        if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getHost().contains("%")
                || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getPort() == 0 || uri.getPort() > 65535
                || !(uri.getHost().contains(".") || uri.getHost().contains(":"))) throw invalid();
        return uri;
    }

    static URI canonicalize(URI uri) {
        String host = host(uri);
        String path = uri.getRawPath().replaceFirst("/$", "");
        if (BILI.contains(host)) {
            if (path.matches("/bangumi/play/ep[0-9]+")) return URI.create("https://www.bilibili.com" + path);
            if (!path.startsWith("/video/")) throw invalid();
            String id = path.substring(7);
            if (!BILI_ID.matcher(id).matches()) throw invalid();
            id = (id.regionMatches(true, 0, "bv", 0, 2) ? "BV" : "av") + id.substring(2);
            String part = parameter(uri, "p");
            if (part != null && !part.matches("[1-9][0-9]{0,8}")) throw new IllegalArgumentException("B 站分 P 编号无效");
            return URI.create("https://www.bilibili.com/video/" + id + (part == null ? "" : "?p=" + part));
        }
        if (YOUTUBE.contains(host)) {
            String id;
            if (host.equals("youtu.be")) id = path.replaceFirst("^/", "");
            else if (path.equals("/watch")) id = parameter(uri, "v");
            else id = path.replaceFirst("^/(shorts|live|embed)/", "");
            if (id == null || !id.matches("[A-Za-z0-9_-]{11}")) throw invalid();
            return URI.create("https://www.youtube.com/watch?v=" + id);
        }
        if (DOUYIN.contains(host)) {
            String id = path.matches("/(share/)?video/[0-9]+") ? path.substring(path.lastIndexOf('/') + 1)
                    : parameter(uri, "modal_id");
            if (id == null || !id.matches("[0-9]{1,24}")) throw invalid();
            return URI.create("https://www.douyin.com/video/" + id);
        }
        return uri;
    }

    private static String parameter(URI uri, String key) {
        String result = null;
        if (uri.getRawQuery() == null) return null;
        for (String field : uri.getRawQuery().split("&")) {
            String[] pair = field.split("=", 2);
            if (!URLDecoder.decode(pair[0], StandardCharsets.UTF_8).equals(key)) continue;
            if (result != null || pair.length != 2) throw invalid();
            result = URLDecoder.decode(pair[1], StandardCharsets.UTF_8);
        }
        return result;
    }

    private static String host(URI uri) {
        return uri.getHost().toLowerCase(Locale.ROOT);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("请提供有效的公网 HTTP/HTTPS 单视频链接");
    }

    String location(URI uri) throws IOException {
        var connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(8000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("User-Agent", "Mozilla/5.0");
        try {
            int code = connection.getResponseCode();
            String location = connection.getHeaderField("Location");
            if (code < 300 || code >= 400 || location == null || location.isBlank()) throw new IOException();
            return location;
        } finally {
            connection.disconnect();
        }
    }

    // 下载器还会独立解析 DNS、访问重定向和 CDN，生产环境需要同时限制进程的网络出口。
    void checkPublic(String host) {
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0) throw invalid();
            for (InetAddress address : addresses) {
                if (!isPublic(address)) throw new IllegalArgumentException("不允许访问本机、内网或保留网段地址");
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("无法解析视频链接的主机地址");
        }
    }

    static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress();
        int a = bytes[0] & 255, b = bytes[1] & 255, c = bytes[2] & 255;
        if (bytes.length == 16) {
            return (a & 0xe0) == 0x20 && !(a == 0x20 && b == 0x01 && c == 0x0d && bytes[3] == (byte) 0xb8);
        }
        return a != 0 && a < 224 && !(a == 100 && b >= 64 && b <= 127)
                && !(a == 192 && b == 0 && (c == 0 || c == 2))
                && !(a == 198 && (b == 18 || b == 19 || (b == 51 && c == 100)))
                && !(a == 203 && b == 0 && c == 113);
    }
}
