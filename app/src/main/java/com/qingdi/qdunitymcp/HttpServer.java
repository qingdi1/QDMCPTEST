package com.qingdi.qdunitymcp;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import androidx.annotation.RequiresApi;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.HashMap;
import java.util.Map;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import fi.iki.elonen.NanoHTTPD;

/**
 * 子应用 HTTP 服务（示例工程）。
 *
 * <p>这是一个开源 MCP 示例项目：通过 Xposed 把本子应用注入到目标进程后，
 * 在进程内启动一个 NanoHTTPD 服务，对 MCP 客户端（推荐搭配 <b>青源助手</b>）暴露若干接口。
 *
 * <ul>
 *   <li>{@code GET /api/ping}                    健康检查，纯 Java 直接响应</li>
 *   <li>{@code GET /api/sample?input=...}        调一次 native 拿一段 JSON 字符串</li>
 * </ul>
 *
 * <p>启动入口由 {@link com.qingdi.qdunitymcp.xposed.XposedEntry} 在
 * Application 构造函数 hook 后反射调用 {@link #start(Context, String)}。</p>
 */
public class HttpServer extends NanoHTTPD {
    private static final String TAG = "HttpServer";
    private static final int DEFAULT_PORT = 8080;
    /** NanoHTTPD socket read timeout，避免慢客户端长时间占用。 */
    private static final int SOCKET_READ_TIMEOUT_MS = 300_000;
    private static final String NATIVE_LIB_NAME = "qdunitymcp";

    /** 主应用提供的运行时配置接口（自签名 https，需先关 SSL 校验）。 */
    private static final String CONFIG_API_URL =
            "https://localhost:8443/api/mcp/getconfig?packagename="
                    + BuildConfig.APPLICATION_ID;

    private static volatile HttpServer instance;
    private static volatile Context appContext;
    /** native 库进程级注入状态，幂等保护。 */
    private static volatile boolean nativeLibLoaded = false;

    /** 路由表：URI → handler，构造时一次性填充。 */
    private final Map<String, RouteHandler> routes = new HashMap<>();

    @FunctionalInterface
    private interface RouteHandler {
        Response handle(Map<String, String> params) throws Exception;
    }

    // ==================== 启动 / 关闭 ====================

    /**
     * 启动 HTTP 服务。
     *
     * @param context        宿主 Application Context
     * @param nativeLibPath  {@code libqdunitymcp.so} 的绝对路径；为 null/空时回退到
     *                       {@link System#loadLibrary(String)}
     */
    @RequiresApi(Build.VERSION_CODES.O)
    public static void start(Context context, String nativeLibPath) {
        shutdown();
        appContext = context;
        disableSslVerification();

        new Thread(() -> {
            // native 库可选：示例项目里失败也不阻断 HTTP，只是 /api/sample 会报错
            ensureNativeLoaded(nativeLibPath);
            int port = resolvePort();
            try {
                HttpServer server = new HttpServer(port);
                server.start(SOCKET_READ_TIMEOUT_MS, false);
                instance = server;
                Log.i(TAG, "NanoHTTPD started on port " + port);
            } catch (IOException e) {
                Log.e(TAG, "Failed to start NanoHTTPD on port " + port, e);
            }
        }, "qdmcp-http-starter").start();
    }

    @RequiresApi(Build.VERSION_CODES.O)
    public static void start(Context context) {
        start(context, null);
    }

    public static void shutdown() {
        HttpServer current = instance;
        if (current == null) return;
        try {
            current.stop();
            instance = null;
            Log.d(TAG, "Server stopped");
        } catch (Exception e) {
            Log.e(TAG, "Failed to stop server", e);
        }
    }

    private static int resolvePort() {
        McpConfig config = loadConfig();
        int port = (config != null && config.http != null) ? config.http.port : DEFAULT_PORT;
        Log.d(TAG, "Resolved port=" + port + " (configFetched=" + (config != null) + ")");
        return port;
    }

    // ==================== 路由 ====================

    private HttpServer(int port) {
        super(port);
        registerRoutes();
    }

    private void registerRoutes() {
        // 健康检查
        routes.put("/api/ping",
                p -> jsonResponse("{\"success\":true,\"message\":\"pong\"}",
                        Response.Status.OK));

        // 示例：把请求里的 input 透传给 native，由 native 拼一个 JSON 返回
        routes.put("/api/sample", p -> {
            try {
                String json = NativeBridge.sampleJson(p.get("input"));
                return jsonResponse(json, Response.Status.OK);
            } catch (Throwable t) {
                Log.e(TAG, "sample failed", t);
                return jsonResponse(
                        "{\"success\":false,\"error\":\"" + escapeJson(String.valueOf(t.getMessage())) + "\"}",
                        Response.Status.INTERNAL_ERROR);
            }
        });
    }

    @Override
    public Response serve(IHTTPSession session) {
        try {
            // POST 体的 parseBody 必须先调，否则部分客户端会卡住
            if (Method.POST.equals(session.getMethod())) {
                session.parseBody(new HashMap<>());
            }

            String uri = session.getUri();
            Log.d(TAG, "Serving " + uri);

            RouteHandler handler = routes.get(uri);
            if (handler == null) {
                return jsonResponse("{\"success\":false,\"error\":\"Not found\"}",
                        Response.Status.NOT_FOUND);
            }
            return handler.handle(session.getParms());
        } catch (Exception e) {
            Log.e(TAG, "Error handling request", e);
            return jsonResponse(
                    "{\"success\":false,\"error\":\"" + escapeJson(e.getMessage()) + "\"}",
                    Response.Status.INTERNAL_ERROR);
        }
    }

    // ==================== 通用 helper ====================

    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    private Response jsonResponse(String json, Response.Status status) {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        Response response = newFixedLengthResponse(status, "application/json",
                new ByteArrayInputStream(bytes), bytes.length);
        response.addHeader("Access-Control-Allow-Origin", "*");
        response.addHeader("Access-Control-Allow-Methods", "POST, GET, OPTIONS");
        response.addHeader("Access-Control-Allow-Headers", "Content-Type");
        response.addHeader("Connection", "keep-alive");
        response.addHeader("Cache-Control", "no-cache");
        return response;
    }

    // ==================== Native 库注入 ====================

    /**
     * 确保 native 库已注入到当前进程，幂等且线程安全。
     */
    private static synchronized boolean ensureNativeLoaded(String nativeLibPath) {
        if (nativeLibLoaded) return true;
        if (nativeLibPath != null && !nativeLibPath.isEmpty() && tryLoadByPath(nativeLibPath)) {
            nativeLibLoaded = true;
            return true;
        }
        if (tryLoadByName(NATIVE_LIB_NAME)) {
            nativeLibLoaded = true;
            return true;
        }
        Log.w(TAG, "Native library not loaded: " + NATIVE_LIB_NAME);
        return false;
    }

    private static boolean tryLoadByPath(String absPath) {
        try {
            System.load(absPath);
            Log.d(TAG, "Native library injected by path: " + absPath);
            return true;
        } catch (UnsatisfiedLinkError e) {
            if (isAlreadyLoaded(e)) {
                Log.d(TAG, "Native library already loaded (path): " + absPath);
                return true;
            }
            Log.w(TAG, "System.load failed: " + e.getMessage());
        } catch (Throwable t) {
            Log.w(TAG, "System.load unexpected error: " + t.getMessage());
        }
        return false;
    }

    private static boolean tryLoadByName(String name) {
        try {
            System.loadLibrary(name);
            Log.d(TAG, "Native library injected by name: lib" + name + ".so");
            return true;
        } catch (UnsatisfiedLinkError e) {
            if (isAlreadyLoaded(e)) {
                Log.d(TAG, "Native library already loaded (name): " + name);
                return true;
            }
            Log.w(TAG, "System.loadLibrary failed: " + e.getMessage());
        } catch (Throwable t) {
            Log.w(TAG, "System.loadLibrary unexpected error: " + t.getMessage());
        }
        return false;
    }

    private static boolean isAlreadyLoaded(Throwable t) {
        String msg = t.getMessage();
        return msg != null && msg.contains("already loaded");
    }

    // ==================== SSL & 配置拉取 ====================

    private static void disableSslVerification() {
        try {
            TrustManager[] trustAll = new TrustManager[]{
                    new X509TrustManager() {
                        @Override public X509Certificate[] getAcceptedIssuers() { return null; }
                        @Override public void checkClientTrusted(X509Certificate[] c, String a) {}
                        @Override public void checkServerTrusted(X509Certificate[] c, String a) {}
                    }
            };
            SSLContext ctx = SSLContext.getInstance("SSL");
            ctx.init(null, trustAll, new java.security.SecureRandom());
            HttpsURLConnection.setDefaultSSLSocketFactory(ctx.getSocketFactory());
            HttpsURLConnection.setDefaultHostnameVerifier((h, s) -> true);
        } catch (Exception e) {
            Log.e(TAG, "Failed to disable SSL verification: " + e.getMessage());
        }
    }

    private static McpConfig loadConfig() {
        HttpURLConnection connection = null;
        try {
            Log.d(TAG, "Fetching config from: " + CONFIG_API_URL);
            connection = (HttpURLConnection) new URL(CONFIG_API_URL).openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(10_000);
            connection.setReadTimeout(10_000);

            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "Config API returned HTTP " + code);
                return null;
            }

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder buf = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) buf.append(line);
                return new Gson().fromJson(buf.toString(), McpConfig.class);
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to fetch config, falling back to default port", e);
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    // ==================== 配置数据类 ====================

    public static class McpConfig {
        @SerializedName("http")
        public HttpConfig http;
    }

    public static class HttpConfig {
        @SerializedName("port")
        public int port = DEFAULT_PORT;
        @SerializedName("protocol")
        public String protocol = "http";
    }
}
