package com.robotmz.floatingbutton;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads a web app manifest for a locally imported site. */
final class PwaManifest {
    private static final String HOST = "pwa.invalid";
    private static final String ORIGIN = "https://" + HOST;
    private static final URI ORIGIN_URL = URI.create(ORIGIN + "/");
    private static final URI DOCUMENT_URL = URI.create(ORIGIN + "/index.html");
    private static final int MAX_INDEX_BYTES = 2 * 1024 * 1024;
    private static final Pattern DOT_ESCAPE = Pattern.compile("(?i)%2e");
    private static final String TAG_ATTRIBUTES = "((?:\"[^\"]*\"|'[^']*'|[^\"'>]++)*+)";
    private static final Pattern HTML_TOKEN = Pattern.compile("(?is)<!--.*?(?:-->|\\z)"
            + "|<(script|style|textarea|title|template)(?=[\\s/>])" + TAG_ATTRIBUTES
            + ">(.*?)(?:</\\1\\s*>|\\z)"
            + "|<(link|base)(?=[\\s/>])" + TAG_ATTRIBUTES + ">");
    private static final Pattern ATTRIBUTE = Pattern.compile("([^\\s\"'<>/=]+)"
            + "(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'=<>`]+)))?");

    final String name;
    final String launchPath;
    final String identity;
    final File icon;
    final boolean cleartextWebSocket;

    private PwaManifest(String name, String launchPath, String identity, File icon,
            boolean cleartextWebSocket) {
        this.name = name;
        this.launchPath = launchPath;
        this.identity = identity;
        this.icon = icon;
        this.cleartextWebSocket = cleartextWebSocket;
    }

    String stableKey() {
        String id = identity == null ? "" : identity.trim();
        boolean generic = id.isEmpty()
                || "/".equals(id)
                || "/index.html".equals(id)
                || "/index.htm".equals(id);
        if (!generic) return "id:" + id;
        String label = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        return "name:" + label + "\nstart:" + id;
    }

    static File find(File directory) throws IOException {
        IndexPage page = readIndex(directory);
        URI base = page.base.isEmpty() ? DOCUMENT_URL : resolve(DOCUMENT_URL, page.base);
        if (base != null) {
            for (String href : page.manifests) {
                URI linked = resolve(base, href);
                File file = linked == null ? null : localFile(directory, linked.getPath());
                if (file != null && file.isFile()) return file;
            }
        }

        File common = localFile(directory, "/manifest.webmanifest");
        if (common != null && common.isFile()) return common;
        File[] manifests = directory.listFiles(file -> file.isFile()
                && file.getName().endsWith(".webmanifest"));
        if (manifests != null && manifests.length == 1) {
            File unique = localFile(directory, "/" + manifests[0].getName());
            if (unique != null) return unique;
        }
        File json = localFile(directory, "/manifest.json");
        return json != null && json.isFile() ? json : null;
    }

    static PwaManifest read(File directory, File manifestFile, JSONObject manifest) throws IOException {
        File root = directory.getCanonicalFile();
        URI manifestUrl = DOCUMENT_URL;
        if (manifestFile != null) {
            File file = manifestFile.getCanonicalFile();
            if (!file.toPath().startsWith(root.toPath()) || file.equals(root)) {
                throw new IOException("Web 应用清单路径越界");
            }
            String relative = root.toPath().relativize(file.toPath()).toString()
                    .replace(File.separatorChar, '/');
            try {
                manifestUrl = new URI("https", HOST, "/" + relative, null);
            } catch (URISyntaxException error) {
                throw new IOException("Web 应用清单路径无效", error);
            }
        }

        URI start = resolve(manifestUrl, string(manifest, "start_url"));
        if (start == null) start = DOCUMENT_URL;
        if (resolveLaunchDocument(root, start.getPath()) == null) {
            throw new IOException("入口文件不存在: " + start.getRawPath());
        }

        URI id = resolve(ORIGIN_URL, string(manifest, "id"));
        if (id == null) id = start;
        IndexPage page = readIndex(root);
        String name = string(manifest, "name");
        if (name.isEmpty()) name = string(manifest, "short_name");
        if (name.isEmpty()) name = page.title;
        if (name.isEmpty()) name = "Web 应用";
        return new PwaManifest(name, pathAndQuery(start) + fragment(start), pathAndQuery(id),
                findIcon(root, manifestUrl, manifest, page),
                Boolean.TRUE.equals(manifest.opt("floating_button_cleartext_websocket")));
    }

    static File resolveLaunchDocument(File directory, String decodedPath) throws IOException {
        File file = resolveDocument(directory, decodedPath);
        if (file == null && isPageRoute(decodedPath)) {
            return resolveDocument(directory, DOCUMENT_URL.getPath());
        }
        return file;
    }

    static boolean isPageRoute(String decodedPath) {
        if (!isLocalPath(decodedPath) || decodedPath.startsWith("//")) return false;
        String[] segments = decodedPath.split("/");
        for (String segment : segments) {
            if (segment.equals(".") || segment.equals("..")) return false;
        }
        return segments.length == 0 || segments[segments.length - 1].indexOf('.') < 0;
    }

    static File resolveDocument(File directory, String decodedPath) throws IOException {
        if (decodedPath == null) return null;
        String path = decodedPath.endsWith("/") ? decodedPath + "index.html" : decodedPath;
        File file = localFile(directory, path);
        return file != null && file.isFile() ? file : null;
    }

    private static File localFile(File directory, String path) throws IOException {
        if (!isLocalPath(path)) return null;
        File root = directory.getCanonicalFile();
        File file = new File(root, path.substring(1)).getCanonicalFile();
        return file.toPath().startsWith(root.toPath()) && !file.equals(root) ? file : null;
    }

    private static boolean isLocalPath(String path) {
        return path != null && path.startsWith("/")
                && path.indexOf('\\') < 0 && path.indexOf('\0') < 0;
    }

    private static File findIcon(
            File directory, URI manifestUrl, JSONObject manifest, IndexPage page) throws IOException {
        List<File> candidates = new ArrayList<>();
        addIcon(candidates, resolveIconSrc(directory, manifestUrl, string(manifest, "icon")));
        JSONArray icons = manifest.optJSONArray("icons");
        if (icons != null) {
            for (int i = 0; i < icons.length(); i++) {
                JSONObject icon = icons.optJSONObject(i);
                if (icon != null) {
                    addIcon(candidates, resolveIconSrc(directory, manifestUrl, string(icon, "src")));
                    continue;
                }
                Object raw = icons.opt(i);
                if (raw instanceof String) {
                    addIcon(candidates, resolveIconSrc(directory, manifestUrl, ((String) raw).trim()));
                }
            }
        }
        for (String href : page.icons) {
            addIcon(candidates, resolveIconSrc(directory, DOCUMENT_URL, href));
        }
        if (candidates.isEmpty()) {
            String[] common = {
                    "icon.png", "icon.svg", "icon.webp", "icon.jpg", "icon.jpeg",
                    "favicon.png", "favicon.svg", "favicon.ico",
                    "apple-touch-icon.png", "logo.png", "logo.svg"
            };
            for (String name : common) {
                addIcon(candidates, localFile(directory, "/" + name));
            }
        }
        return pickBestIcon(candidates);
    }

    private static void addIcon(List<File> candidates, File file) throws IOException {
        if (file == null || !file.isFile() || file.length() == 0) return;
        File canonical = file.getCanonicalFile();
        for (File existing : candidates) {
            if (existing.equals(canonical)) return;
        }
        candidates.add(canonical);
    }

    private static File resolveIconSrc(File directory, URI manifestUrl, String src) throws IOException {
        if (src.isEmpty()) return null;
        URI uri = resolve(manifestUrl, src);
        File file = uri == null ? null : localFile(directory, uri.getPath());
        if (file != null && file.isFile() && file.length() > 0) return file;
        String name = src.replace('\\', '/');
        int query = name.indexOf('?');
        if (query >= 0) name = name.substring(0, query);
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        if (name.isEmpty() || name.contains("..") || name.indexOf('\0') >= 0) return null;
        return localFile(directory, "/" + name);
    }

    private static File pickBestIcon(List<File> files) {
        File best = null;
        int bestScore = -1;
        for (File file : files) {
            int score = iconScore(file);
            if (score > bestScore) {
                best = file;
                bestScore = score;
            }
        }
        return best;
    }

    private static int iconScore(File file) {
        String name = file.getName().toLowerCase(Locale.US);
        int score = 10;
        if (name.endsWith(".png")) score = 100;
        else if (name.endsWith(".webp")) score = 90;
        else if (name.endsWith(".jpg") || name.endsWith(".jpeg")) score = 80;
        else if (name.endsWith(".gif")) score = 70;
        else if (name.endsWith(".svg")) score = 55;
        else if (name.endsWith(".bmp")) score = 35;
        else if (name.endsWith(".ico")) score = 25;
        long size = file.length();
        if (size >= 256 && size <= 512 * 1024) score += 8;
        return score;
    }

    private static String string(JSONObject object, String key) {
        Object value = object.opt(key);
        return value instanceof String ? ((String) value).trim() : "";
    }

    private static URI resolve(URI base, String value) {
        if (value.isEmpty()) return null;
        try {
            URI reference = new URI(value.replace("\t", "").replace("\r", "").replace("\n", "")
                    .replace(" ", "%20"));
            String path = reference.getRawPath();
            String query = reference.getRawQuery();
            if (reference.isAbsolute() || reference.getRawAuthority() != null) {
                String scheme = reference.getScheme();
                if (scheme != null && !"https".equalsIgnoreCase(scheme)) return null;
                if (!HOST.equalsIgnoreCase(reference.getHost())
                        || (reference.getPort() != -1 && reference.getPort() != 443)) return null;
            } else if (path.isEmpty()) {
                path = base.getRawPath();
                if (query == null) query = base.getRawQuery();
            } else if (!path.startsWith("/")) {
                String parent = base.getRawPath();
                path = parent.substring(0, parent.lastIndexOf('/') + 1) + path;
            }
            String url = ORIGIN + normalizePath(path) + query(query) + fragment(reference);
            return URI.create(new URI(url).toASCIIString());
        } catch (URISyntaxException | IllegalArgumentException error) {
            return null;
        }
    }

    private static String normalizePath(String path) {
        if (path.isEmpty()) return "/";
        String[] segments = path.substring(1).split("/", -1);
        List<String> normalized = new ArrayList<>();
        for (int i = 0; i < segments.length; i++) {
            String segment = segments[i];
            String dots = DOT_ESCAPE.matcher(segment).replaceAll(".");
            if (!dots.equals(".") && !dots.equals("..")) {
                normalized.add(segment);
                continue;
            }
            if (dots.equals("..") && !normalized.isEmpty()) normalized.remove(normalized.size() - 1);
            if (i == segments.length - 1) normalized.add("");
        }
        return "/" + String.join("/", normalized);
    }

    private static String pathAndQuery(URI url) {
        return url.getRawPath() + query(url.getRawQuery());
    }

    private static String query(String rawQuery) {
        return rawQuery == null ? "" : "?" + rawQuery;
    }

    private static String fragment(URI url) {
        return url.getRawFragment() == null ? "" : "#" + url.getRawFragment();
    }

    private static IndexPage readIndex(File directory) throws IOException {
        IndexPage page = new IndexPage();
        File index = resolveDocument(directory, "/index.html");
        if (index == null || index.length() > MAX_INDEX_BYTES) return page;
        String html = new String(Files.readAllBytes(index.toPath()), StandardCharsets.UTF_8);
        Matcher tokens = HTML_TOKEN.matcher(html);
        while (tokens.find()) {
            if ("title".equalsIgnoreCase(tokens.group(1)) && page.title.isEmpty()) {
                page.title = entities(tokens.group(3)).trim();
            }
            if ("base".equalsIgnoreCase(tokens.group(4)) && page.base.isEmpty()) {
                page.base = attribute(tokens.group(5), "href");
            }
            if ("link".equalsIgnoreCase(tokens.group(4))) {
                String rel = attribute(tokens.group(5), "rel");
                String href = attribute(tokens.group(5), "href");
                if (href.isEmpty()) continue;
                if (word(rel, "manifest")) page.manifests.add(href);
                if (word(rel, "icon")
                        || word(rel, "apple-touch-icon")
                        || word(rel, "apple-touch-icon-precomposed")) {
                    page.icons.add(href);
                }
            }
        }
        return page;
    }

    private static boolean word(String tokens, String value) {
        for (String token : tokens.split("\\s+")) {
            if (value.equalsIgnoreCase(token)) return true;
        }
        return false;
    }

    private static String attribute(String attributes, String name) {
        Matcher matcher = ATTRIBUTE.matcher(attributes);
        while (matcher.find()) {
            if (!name.equalsIgnoreCase(matcher.group(1))) continue;
            for (int group = 2; group <= 4; group++) {
                if (matcher.group(group) != null) return entities(matcher.group(group)).trim();
            }
            return "";
        }
        return "";
    }

    private static String entities(String value) {
        return value.replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&amp;", "&");
    }

    private static final class IndexPage {
        final List<String> manifests = new ArrayList<>();
        final List<String> icons = new ArrayList<>();
        String base = "";
        String title = "";
    }
}
