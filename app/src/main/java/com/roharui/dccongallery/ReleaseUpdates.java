package com.roharui.dccongallery;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class ReleaseUpdates {
    private static final String REPOSITORY = "Roharui/DcconGallery";
    private static final String RELEASES = "https://github.com/" + REPOSITORY + "/releases";
    private static final int MAX_RESPONSE_BYTES = 512 * 1024;
    private static final Pattern VERSION = Pattern.compile(
            "v?([0-9]{1,9})\\.([0-9]{1,9})(?:\\.([0-9]{1,9}))?");
    private static final List<String> ABIS = Arrays.asList("armeabi-v7a", "arm64-v8a", "x86", "x86_64");

    record Release(String tag, String downloadUrl, String pageUrl) {
        boolean isNewerThan(String versionName) throws IOException {
            return parseVersion(tag).compareTo(parseVersion(versionName)) > 0;
        }
    }

    private record Version(int major, int minor, int patch) implements Comparable<Version> {
        @Override public int compareTo(Version other) {
            int result = Integer.compare(major, other.major);
            if (result != 0) return result;
            result = Integer.compare(minor, other.minor);
            return result != 0 ? result : Integer.compare(patch, other.patch);
        }
    }

    static Release latest(String[] supportedAbis) throws IOException {
        URL endpoint = new URL("https://api.github.com/repos/" + REPOSITORY + "/releases/latest");
        HttpURLConnection connection = (HttpURLConnection) endpoint.openConnection();
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(10_000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            int status = connection.getResponseCode();
            if (status == HttpURLConnection.HTTP_NOT_FOUND) return null;
            if (status != HttpURLConnection.HTTP_OK) throw new IOException("GitHub HTTP " + status);

            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("Update check interrupted");
                    if (data.size() + count > MAX_RESPONSE_BYTES) throw new IOException("Release response too large");
                    data.write(buffer, 0, count);
                }
                return readRelease(data.toString("UTF-8"), supportedAbis);
            }
        } finally {
            connection.disconnect();
        }
    }

    static Release readRelease(String body, String[] supportedAbis) throws IOException {
        try {
            JSONObject release = new JSONObject(body);
            if (release.optBoolean("draft") || release.optBoolean("prerelease")) return null;
            String tag = release.getString("tag_name");
            parseVersion(tag);
            Set<String> assets = new HashSet<>();
            JSONArray listed = release.getJSONArray("assets");
            for (int i = 0; i < listed.length(); i++) {
                JSONObject asset = listed.getJSONObject(i);
                if ("uploaded".equals(asset.optString("state"))) assets.add(asset.getString("name"));
            }
            String downloadBase = RELEASES + "/download/" + tag + "/";
            String pageUrl = RELEASES + "/tag/" + tag;
            for (String abi : supportedAbis) {
                String apk = "DcconGallery-" + abi + ".apk";
                if (ABIS.contains(abi) && assets.contains(apk)) return new Release(tag, downloadBase + apk, pageUrl);
            }
            String apk = "DcconGallery.apk";
            return new Release(tag, assets.contains(apk) ? downloadBase + apk : null, pageUrl);
        } catch (JSONException error) {
            throw new IOException("Invalid GitHub release", error);
        }
    }

    private static Version parseVersion(String name) throws IOException {
        Matcher matcher = VERSION.matcher(name);
        if (!matcher.matches()) throw new IOException("Unrecognized version: " + name);
        String patch = matcher.group(3);
        return new Version(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)),
                patch == null ? 0 : Integer.parseInt(patch));
    }
}
