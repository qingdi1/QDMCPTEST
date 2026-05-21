package com.qingdi.qdunitymcp.xposed;

import android.content.Context;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import dalvik.system.DexClassLoader;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Map;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Xposed 模块入口（示例工程）。
 *
 * 作为"子应用"被注入到目标进程后，负责把本子应用 APK 通过 {@link DexClassLoader} 加载进目标进程，
 * 并启动 {@code com.qingdi.qdunitymcp.HttpServer}。
 *
 * <h3>加载流程</h3>
 * <pre>
 * handleLoadPackage(目标进程)
 *   └─ hook Application 构造函数（抢在 onCreate 之前拿 Context）
 *       └─ 后台线程 processModule(context)
 *           ├─ GET MODULE_API_URL          ← 主应用提供，返回模块 APK 绝对路径
 *           ├─ 校验 APK 与 .so 存在
 *           ├─ DexClassLoader 加载 APK
 *           └─ 反射调用 HttpServer.start(Context, nativeLibPath)
 * </pre>
 *
 * <h3>与主应用 / 青源助手的关系</h3>
 * <ul>
 *   <li>本子应用是青帝出品的开源 MCP 示例项目，推荐与"青源助手"主应用搭配使用：
 *       主应用负责模块分发、运行配置下发；本仓库专注示范"如何在被注入进程里跑一个 MCP HTTP 服务"。</li>
 *   <li>主应用在 {@code https://localhost:8443} 暴露的两个上游接口供本入口使用：
 *       <ul>
 *         <li>{@code GET /api/xposed/path?packagename=<applicationId>} —— 即 {@link #moduleApiUrl}，返回模块 APK 绝对路径。</li>
 *         <li>{@code GET /api/mcp/getconfig?packagename=<applicationId>} —— 由 {@code HttpServer} 调用，下发监听端口。</li>
 *       </ul>
 *   </li>
 *   <li>applicationId 来自 gradle 变量 {@code QDMCP_APPLICATION_ID}，通过 {@link BuildConfig#QDMCP_APPLICATION_ID} 暴露。</li>
 * </ul>
 */
public class XposedEntry implements IXposedHookLoadPackage {

    /** 子应用 native 库文件名，与 CMake 输出 {@code libqdunitymcp.so} 对齐。 */
    private static final String TARGET_SO_NAME = "libqdunitymcp.so";

    /** 子应用 HttpServer 的全限定类名（源码 package 写死，applicationId 可独立切换）。 */
    private static final String HTTP_SERVER_CLASS = "com.qingdi.qdunitymcp.HttpServer";

    /** 子应用 applicationId，由 gradle 注入到 BuildConfig；用作所有上游接口的 packagename 参数。 */
    private final String applicationId = BuildConfig.QDMCP_APPLICATION_ID;

    /** 主应用提供的"模块 APK 路径查询"接口。 */
    private final String moduleApiUrl;

    /** 进程内"是否已加载"标志，避免 Application 构造函数被多次触发时重复加载。 */
    private volatile boolean moduleLoaded = false;

    public XposedEntry() {
        String encoded;
        try {
            encoded = URLEncoder.encode(applicationId, "UTF-8");
        } catch (Exception e) {
            encoded = applicationId;
        }
        moduleApiUrl = "https://localhost:8443/api/xposed/path?packagename=" + encoded;
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        XposedBridge.log("[XposedEntry] handleLoadPackage: " + lpparam.packageName
                + " (process=" + lpparam.processName + ")");
        disableSslVerification();
        hookApplication(lpparam);
    }

    /**
     * Hook 目标进程 {@code Application} 的构造函数，是首个能拿到 {@code Context} 的时机。
     * 整个加载逻辑只在这里触发一次，避免与 onCreate/onTerminate 等额外回调耦合。
     */
    private void hookApplication(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> applicationClass = Class.forName("android.app.Application", false, lpparam.classLoader);
            XposedBridge.hookAllConstructors(applicationClass, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (moduleLoaded) return;
                    if (!(param.thisObject instanceof Context)) return;
                    Context context = (Context) param.thisObject;
                    Thread thread = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            processModule(context);
                        }
                    }, "qdmcp-bootstrap");
                    thread.start();
                }
            });
            XposedBridge.log("[XposedEntry] Application constructor hook installed");
        } catch (Throwable e) {
            XposedBridge.log("[XposedEntry] hookApplication failed: " + e.getMessage());
        }
    }

    /** 加载流程主线：拿模块路径 → 验证存在 → DexClassLoader → 反射 start。 */
    private void processModule(Context context) {
        String modulePath = fetchModulePath();
        if (modulePath == null) {
            XposedBridge.log("[XposedEntry] processModule: failed to fetch module path");
            return;
        }
        File moduleFile = new File(modulePath);
        if (!moduleFile.exists()) {
            XposedBridge.log("[XposedEntry] processModule: APK not found at " + modulePath);
            return;
        }
        XposedBridge.log("[XposedEntry] processModule: APK ok (" + modulePath + ", " + moduleFile.length() + " bytes)");
        loadModuleApk(context, moduleFile);
    }

    /**
     * 调主应用 {@link #moduleApiUrl} 拿模块 APK 绝对路径。
     *
     * @return 路径字符串；任意异常或字段缺失返回 null。
     */
    private String fetchModulePath() {
        try {
            JsonObject response = httpGet(moduleApiUrl, null);
            if (response == null) {
                XposedBridge.log("[XposedEntry] fetchModulePath: response is null");
                return null;
            }
            JsonElement pathElement = response.get("path");
            if (pathElement == null || pathElement.isJsonNull()) {
                XposedBridge.log("[XposedEntry] fetchModulePath: 'path' missing in response");
                return null;
            }
            String path = pathElement.getAsString();
            XposedBridge.log("[XposedEntry] fetchModulePath: " + path);
            return path;
        } catch (Exception e) {
            XposedBridge.log("[XposedEntry] fetchModulePath exception: " + e.getMessage());
            return null;
        }
    }

    /**
     * 用 {@link DexClassLoader} 加载 APK，定位 {@code libqdunitymcp.so} 路径，反射调 HttpServer.start。
     * native 库路径直接传给 HttpServer 让它用 {@code System.load(absPath)} 注入，
     * 因为子应用 .so 不在系统标准 lib 目录里，{@code System.loadLibrary} 拿不到。
     */
    private void loadModuleApk(Context context, File moduleFile) {
        try {
            File nativeLibDir = new File(moduleFile.getParentFile(), "lib");
            if (!nativeLibDir.exists()) {
                nativeLibDir.mkdirs();
            }

            File targetSo = new File(nativeLibDir, TARGET_SO_NAME);
            String nativeLibPath = targetSo.exists() ? targetSo.getAbsolutePath() : null;

            if (nativeLibPath == null) {
                XposedBridge.log("[XposedEntry] " + TARGET_SO_NAME + " not found under " + nativeLibDir.getAbsolutePath());
            } else {
                XposedBridge.log("[XposedEntry] native lib: " + nativeLibPath + " (" + targetSo.length() + " bytes)");
            }

            DexClassLoader classLoader = new DexClassLoader(
                    moduleFile.getAbsolutePath(),
                    context.getCacheDir().getAbsolutePath(),
                    nativeLibDir.getAbsolutePath(),
                    context.getClassLoader()
            );

            Class<?> serverClass = classLoader.loadClass(HTTP_SERVER_CLASS);
            invokeStart(serverClass, context, nativeLibPath);
            moduleLoaded = true;
            XposedBridge.log("[XposedEntry] module loaded successfully");
        } catch (Throwable e) {
            XposedBridge.log("[XposedEntry] loadModuleApk failed: " + e.getMessage());
        }
    }

    /**
     * 反射调用 {@code HttpServer.start(Context, String)}，未命中重载时回退 {@code start(Context)}。
     * 兼容旧版本子应用而设。
     */
    private void invokeStart(Class<?> serverClass, Context context, String nativeLibPath) {
        try {
            Method method = serverClass.getDeclaredMethod("start", Context.class, String.class);
            method.setAccessible(true);
            method.invoke(null, context, nativeLibPath);
            XposedBridge.log("[XposedEntry] invoked start(Context, String) nativeLibPath=" + nativeLibPath);
        } catch (NoSuchMethodException e) {
            XposedBridge.log("[XposedEntry] start(Context, String) not found, fallback to start(Context)");
            try {
                Method fallback = serverClass.getDeclaredMethod("start", Context.class);
                fallback.setAccessible(true);
                fallback.invoke(null, context);
            } catch (Throwable ex) {
                XposedBridge.log("[XposedEntry] fallback start(Context) failed: " + ex.getMessage());
            }
        } catch (Throwable e) {
            XposedBridge.log("[XposedEntry] invokeStart failed: " + e.getMessage());
        }
    }

    /**
     * 关闭 SSL 证书与 hostname 校验。仅用于本地 {@code https://localhost:8443} 自签名场景。
     */
    private void disableSslVerification() {
        try {
            TrustManager[] trustAll = new TrustManager[]{
                    new X509TrustManager() {
                        @Override
                        public X509Certificate[] getAcceptedIssuers() {
                            return null;
                        }

                        @Override
                        public void checkClientTrusted(X509Certificate[] chain, String authType) {
                        }

                        @Override
                        public void checkServerTrusted(X509Certificate[] chain, String authType) {
                        }
                    }
            };
            SSLContext ctx = SSLContext.getInstance("SSL");
            ctx.init(null, trustAll, new SecureRandom());
            HttpsURLConnection.setDefaultSSLSocketFactory(ctx.getSocketFactory());
            HttpsURLConnection.setDefaultHostnameVerifier((hostname, session) -> true);
        } catch (Exception e) {
            XposedBridge.log("[XposedEntry] disableSslVerification failed: " + e.getMessage());
        }
    }

    /**
     * GET 请求 helper，专为调用主应用上游接口设计。
     * 返回响应解析后的 {@link JsonObject}；任意异常或空响应返回 null。
     */
    private JsonObject httpGet(String url, Map<String, String> params) {
        String fullUrl;
        if (params == null || params.isEmpty()) {
            fullUrl = url;
        } else {
            StringBuilder qs = new StringBuilder();
            for (Map.Entry<String, String> entry : params.entrySet()) {
                if (qs.length() > 0) {
                    qs.append("&");
                }
                try {
                    qs.append(URLEncoder.encode(entry.getKey(), "UTF-8"))
                            .append("=")
                            .append(URLEncoder.encode(entry.getValue(), "UTF-8"));
                } catch (Exception e) {
                    qs.append(entry.getKey()).append("=").append(entry.getValue());
                }
            }
            fullUrl = url + "?" + qs.toString();
        }

        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(fullUrl).openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(10_000);
            connection.setReadTimeout(10_000);

            XposedBridge.log("[XposedEntry] GET " + fullUrl + " → " + connection.getResponseCode());

            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder body = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                body.append(line);
            }
            reader.close();

            String bodyStr = body.toString();
            if (bodyStr.isEmpty()) {
                return null;
            }
            return new Gson().fromJson(bodyStr, JsonObject.class);
        } catch (Exception e) {
            XposedBridge.log("[XposedEntry] httpGet failed: " + e.getMessage());
            return null;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }
}
