package com.roharui.dccongallery;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.text.Html;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.function.IntConsumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class DcconDownload {
    private static final String SITE = "https://dccon.dcinside.com/";

    private static final Pattern NO_RESULTS = Pattern.compile(
            "(?i)<div\\b[^>]*\\bclass\\s*=\\s*['\"][^'\"]*\\bdccon_search_none\\b");
    private static final Pattern SEARCH_COUNT = Pattern.compile(
            "(?i)<span\\b[^>]*\\bclass\\s*=\\s*['\"][^'\"]*\\bsearch_num\\b");
    private static final Pattern RESULT_LIST = Pattern.compile(
            "(?is)<ul\\b[^>]*\\bclass\\s*=\\s*['\"][^'\"]*\\bdccon_shop_list\\b[^'\"]*['\"][^>]*>(.*?)</ul>");
    private static final Pattern RESULT = Pattern.compile(
            "(?is)<li\\b[^>]*\\bpackage_idx\\s*=\\s*['\"]([1-9][0-9]{0,11})['\"][^>]*>(.*?)</li>");
    private static final Pattern TITLE = Pattern.compile(
            "(?is)<strong\\b[^>]*\\bclass\\s*=\\s*['\"][^'\"]*\\bdcon_name\\b[^'\"]*['\"][^>]*>(.*?)</strong>");
    private static final Pattern SELLER = Pattern.compile(
            "(?is)<span\\b[^>]*\\bclass\\s*=\\s*['\"][^'\"]*\\bdcon_seller\\b[^'\"]*['\"][^>]*>(.*?)</span>");

    private static final Pattern THUMBNAIL = Pattern.compile(
            "(?is)<img\\b[^>]*\\bclass\\s*=\\s*['\"][^'\"]*\\bthumb_img\\b[^'\"]*['\"][^>]*\\bsrc\\s*=\\s*['\"]([^'\"]+)['\"]");

    record Result(String id, String title, String seller, String thumbnail) {}
    record SearchPage(List<Result> results, boolean hasMore) {}

    enum SearchOrder {
        NEWEST("new"), POPULAR("hot");

        private final String path;
        SearchOrder(String path) { this.path = path; }
    }

    enum SearchField {
        TITLE("title"), CREATOR("nick_name");

        private final String path;
        SearchField(String path) { this.path = path; }
    }

    static SearchPage search(String query, int page, SearchOrder order, SearchField field) throws IOException {
        String encoded = URLEncoder.encode(query, "UTF-8").replace("+", "%20");
        String path = order.path + "/" + page + "/" + field.path + "/" + encoded;
        byte[] response = request(SITE + path, null, 1024 * 1024);
        String nextPath = "/" + order.path + "/" + (page + 1) + "/" + field.path + "/";
        return parseSearch(new String(response, StandardCharsets.UTF_8), nextPath);
    }

    private static SearchPage parseSearch(String html, String nextPath) throws IOException {
        // A no-results response also contains an unrelated popular-pack list.
        if (NO_RESULTS.matcher(html).find()) return new SearchPage(Collections.emptyList(), false);

        Matcher list = RESULT_LIST.matcher(html);
        if (!SEARCH_COUNT.matcher(html).find() || !list.find()) throw new IOException("디시콘 검색 목록을 읽을 수 없습니다.");
        Matcher row = RESULT.matcher(list.group(1));
        List<Result> results = new ArrayList<>();
        while (row.find()) {
            String body = row.group(2);
            String title = text(TITLE, body);
            if (!title.isEmpty()) results.add(new Result(row.group(1), title, text(SELLER, body), text(THUMBNAIL, body)));
        }
        if (results.isEmpty()) throw new IOException("디시콘 검색 목록을 읽을 수 없습니다.");
        return new SearchPage(results, html.contains(nextPath));
    }

    private static String text(Pattern pattern, String body) {
        Matcher field = pattern.matcher(body);
        return field.find() ? Html.fromHtml(field.group(1), Html.FROM_HTML_MODE_COMPACT)
                .toString().trim() : "";
    }

    static Bitmap thumbnail(String address) throws IOException {
        URI uri;
        try {
            uri = URI.create(address);
        } catch (IllegalArgumentException error) {
            return null;
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || !"dcimg5.dcinside.com".equalsIgnoreCase(uri.getHost())
                || uri.getUserInfo() != null || uri.getPort() != -1 || !"/dccon.php".equals(uri.getPath())) {
            return null;
        }
        byte[] bytes = request(address, null, 2 * 1024 * 1024);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (options.outWidth <= 0 || options.outHeight <= 0) return null;
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 144) {
            options.inSampleSize *= 2;
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }

    static synchronized boolean remove(PhotoFiles files, String id) throws IOException {
        if (!valid(id)) throw new IOException("디시콘 묶음 번호가 올바르지 않습니다.");
        return files.deletePack(id);
    }

    static String packageId(String value) throws IOException {
        if (valid(value)) return value;
        try {
            URI link = URI.create(value);
            if ("dccon.dcinside.com".equalsIgnoreCase(link.getHost()) && link.getUserInfo() == null
                    && ("https".equalsIgnoreCase(link.getScheme()) || "http".equalsIgnoreCase(link.getScheme()))) {
                if (valid(link.getFragment())) return link.getFragment();
                String query = link.getQuery();
                if (query != null) for (String field : query.split("&")) {
                    if (field.startsWith("package_idx=") && valid(field.substring(12))) return field.substring(12);
                }
            }
        } catch (IllegalArgumentException ignored) {
            // The input must be a public package link or number.
        }
        throw new IOException("디시콘 상세 링크나 패키지 번호를 확인해 주세요.");
    }

    private static boolean valid(String value) {
        return value != null && value.matches("[1-9][0-9]{0,11}");
    }

    static synchronized void save(PhotoFiles photos, String id, IntConsumer progress) throws IOException {
        if (photos.contains(id)) return;
        byte[] response = request(SITE + "index/package_detail", "package_idx=" + id + "&code=", 1024 * 1024);
        JSONArray images;
        String title;
        try {
            JSONObject metadata = new JSONObject(new String(response, StandardCharsets.UTF_8));
            JSONObject info = metadata.getJSONObject("info");
            images = metadata.getJSONArray("detail");
            if (!id.equals(info.optString("package_idx")) || images.length() == 0 || images.length() > 256) {
                throw new JSONException("Invalid package");
            }
            title = info.optString("title", "디시콘 " + id);
        } catch (JSONException error) {
            throw new IOException("디시콘 묶음을 찾을 수 없습니다.", error);
        }

        File folder = photos.packDirectory(id);
        if (!folder.mkdirs() && !folder.isDirectory()) throw new IOException("저장 폴더를 열 수 없습니다.");
        boolean committed = false;
        try {
            List<PhotoFiles.Entry> entries = new ArrayList<>();
            for (int index = 0; index < images.length(); index++) {
                String key = images.getJSONObject(index).getString("path");
                if (key.isEmpty() || key.length() > 1024) throw new IOException("이미지 주소가 잘못되었습니다.");
                byte[] bytes = request("https://dcimg5.dcinside.com/dccon.php?no="
                        + URLEncoder.encode(key, "UTF-8"), null, 12 * 1024 * 1024);
                String extension = extension(bytes);
                String name = String.format(Locale.ROOT, "%03d.%s", index + 1, extension);
                File file = new File(folder, name);
                Files.write(file.toPath(), bytes);
                entries.add(new PhotoFiles.Entry(id + "/" + name, name,
                        "image/" + ("jpg".equals(extension) ? "jpeg" : extension), bytes.length, file.lastModified()));
                progress.accept(index + 1);
            }
            checkInterrupted();
            photos.savePack(id, title, entries);
            committed = true;
        } catch (JSONException error) {
            throw new IOException("디시콘 목록을 읽을 수 없습니다.", error);
        } finally {
            if (!committed) {
                File[] remaining = folder.listFiles();
                if (remaining != null) for (File file : remaining) file.delete();
                folder.delete();
            }
        }
    }

    private static byte[] request(String address, String body, int limit) throws IOException {
        checkInterrupted();
        HttpURLConnection http = (HttpURLConnection) new URL(address).openConnection();
        http.setInstanceFollowRedirects(false);
        http.setConnectTimeout(15000);
        http.setReadTimeout(15000);
        http.setRequestProperty("Referer", SITE);
        try {
            if (body != null) {
                byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                http.setRequestMethod("POST");
                http.setDoOutput(true);
                http.setFixedLengthStreamingMode(payload.length);
                http.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                http.setRequestProperty("X-Requested-With", "XMLHttpRequest");
                try (OutputStream out = http.getOutputStream()) { out.write(payload); }
            }
            int status = http.getResponseCode();
            if (status != 200) throw new IOException("디시콘 사이트 응답 오류 (HTTP " + status + ")");
            if (http.getContentLengthLong() > limit) throw new IOException("디시콘 파일이 너무 큽니다.");
            try (InputStream input = http.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[16384];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    checkInterrupted();
                    if (bytes.size() + count > limit) throw new IOException("디시콘 파일이 너무 큽니다.");
                    bytes.write(buffer, 0, count);
                }
                return bytes.toByteArray();
            }
        } finally {
            http.disconnect();
        }
    }

    private static void checkInterrupted() throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new IOException("다운로드가 중단되었습니다.");
    }

    private static String extension(byte[] b) throws IOException {
        if (b.length >= 8 && (b[0] & 255) == 137 && ascii(b, 1, 7).equals("PNG\r\n\032\n")) return "png";
        if (b.length >= 3 && (b[0] & 255) == 255 && (b[1] & 255) == 216 && (b[2] & 255) == 255) return "jpg";
        if (b.length >= 6 && (ascii(b, 0, 6).equals("GIF87a") || ascii(b, 0, 6).equals("GIF89a"))) return "gif";
        if (b.length >= 12 && ascii(b, 0, 4).equals("RIFF") && ascii(b, 8, 4).equals("WEBP")) return "webp";
        throw new IOException("지원하지 않는 디시콘 이미지입니다.");
    }

    private static String ascii(byte[] bytes, int offset, int length) {
        return new String(bytes, offset, length, StandardCharsets.US_ASCII);
    }
}
