# 青帝 MCP 示例 · 接口手册

> 出品方：青帝 / QYZS Team · 推荐搭配 **青源助手** 使用。

子应用被注入到目标进程后，通过内置 NanoHTTPD 暴露 HTTP 接口。本仓库为开源示例工程，


- 监听端口：由主应用（青源助手）的 `getconfig` 接口下发，示例值 `8445`
- 响应类型：`application/json; charset=utf-8`
- 跨域：默认开启 `Access-Control-Allow-Origin: *`

---

## 1. 主应用上游接口（子应用启动期依赖）

下列接口由 **青源助手主应用** 在 `https://localhost:8443` 暴露。子应用在被注入后会主动调用，
完成自加载与运行配置初始化。主应用使用自签名证书且只在本地回环监听，子应用调用前会关闭 SSL 校验。

### 1.1 `GET /api/xposed/path` —— 模块 APK 路径查询

| 参数 | 类型 | 必填 | 描述 |
|------|------|------|------|
| `packagename` | string | 是 | 模块包名（即子应用 applicationId） |

响应：

```json
{ "path": "/data/data/<主应用包名>/files/modules/<applicationId>/qdunitymcp.apk" }
```

调用方：`xposed/.../XposedEntry.java`，用于通过 `DexClassLoader` 加载子应用 APK。

### 1.2 `GET /api/mcp/getconfig` —— 模块运行配置查询

| 参数 | 类型 | 必填 | 描述 |
|------|------|------|------|
| `packagename` | string | 是 | 模块包名 |

响应：

```json
{
  "http": {
    "host": "localhost",
    "port": 8445,
    "protocol": "http"
  }
}
```

调用方：`app/.../HttpServer.java`，用于决定 NanoHTTPD 实际监听端口（拉不到时回退默认 `8080`）。

---

## 2. 子应用对外接口（示例）

### 2.1 `GET /api/ping` —— 健康检查

不接受参数，纯 Java 直接响应。

```json
{ "success": true, "message": "pong" }
```

### 2.2 `GET /api/sample` —— Native 示例

把 `input` 透传给 native 层，由 native 用 nlohmann/json 拼一段 JSON 返回，
用来演示 Java ↔ Native 的字符串往返链路。

| 参数 | 类型 | 必填 | 描述 |
|------|------|------|------|
| `input` | string | 否 | 任意字符串，会原样回填到响应 `echo` 字段 |

响应：

```json
{ "success": true, "message": "hello from native", "echo": "hi" }
```

调用示例：

```bash
adb forward tcp:8445 tcp:8445
curl "http://localhost:8445/api/ping"
curl "http://localhost:8445/api/sample?input=hi"
```

---

## 3. 通用约定

成功：

```json
{ "success": true, "...": "..." }
```

错误：

```json
{ "success": false, "error": "错误描述" }
```

| HTTP Code | 含义 |
|-----------|------|
| `200` | 业务执行成功（即便 `success=false` 也可能返回 200） |
| `404` | 路径不存在 |
| `500` | 服务端异常，详情见 `error` 字段 |

---

## 4. 介绍

1. 熟悉 Java、Xposed 框架，具备极高自由，打破了沙盒限制。
2. Xposed 软件包 + 主应用已独立完成，建议使用 Android Studio 进行开发。

---

## 5. 怎么基于这个示例扩展业务

> ⚠️ **重要提醒**：每次新增、删除或修改接口时，**必须同步更新** `app/src/main/assets/qd_mcp_init.json` 中的 `tools` 数组，
> 否则青源助手或其他 MCP 客户端将无法发现你的新接口！模板文件 `app/src/main/templates/qd_mcp_init.json` 也应保持一致。

### 5.1 新增一个接口的完整步骤

1. **Native 层**（如需要）：在 `app/src/main/cpp/native-lib.cpp` 里新增一个
   `Java_com_qingdi_qdunitymcp_NativeBridge_xxx` 函数，返回 JSON 字符串。
2. **Java 桥接**：在 `NativeBridge.java` 增加对应 `public static native String xxx(...)`。
3. **注册路由**：在 `HttpServer#registerRoutes()` 里 `routes.put("/api/xxx", ...)` 接到新的 native 方法上。
4. **🔴 同步更新工具描述 JSON**：
   - 编辑 `app/src/main/assets/qd_mcp_init.json`，在 `tools` 数组中新增你的接口描述：
     ```json
     {
       "name": "api/xxx",
       "description": "你的接口描述",
       "returnType": "object",
       "parameters": [
         {
           "name": "param1",
           "type": "string",
           "description": "参数说明",
           "required": false
         }
       ]
     }
     ```
   - 同步更新 `app/src/main/templates/qd_mcp_init.json`（构建模板）。
   - **如果不更新这些 JSON 文件，MCP 客户端（如青源助手）将无法发现和调用你的新接口。**

### 5.2 删除或修改接口

删除或修改 `HttpServer` 中的路由后，同样需要在上述两个 JSON 文件中删除或修改对应的 `tools` 条目。

> 注意：JNI 函数名里包含 applicationId 转下划线后的字符串。
> 本示例的 native 函数名按 `com.qingdi.qdunitymcp.NativeBridge` 写死，
> 如果你通过 `QDMCP_APPLICATION_ID` 改了 applicationId 但 **没有改源码 package**，
> 那 JNI 名仍按源码 package 计算（`com_qingdi_qdunitymcp_NativeBridge_xxx`），不需要动 native 侧。
> 只有在你真的把源码 package 也重命名时，才同步修改 native 函数名前缀。
