package com.qingdi.qdunitymcp;

/**
 * Native 桥接示例。
 *

 *
 * <p>使用方式：</p>
 * <pre>
 *   String json = NativeBridge.sampleJson("hi");
 *   // -> {"success":true,"message":"hello from native","echo":"hi"}
 * </pre>
 *
 * <p>真实业务可在 native-lib.cpp 同样以 JNI 暴露更多方法，并通过这里的桥接类对外暴露。</p>
 */
public class NativeBridge {

    /**
     * 让 native 层返回一个 JSON 字符串。
     *
     * @param input 任意输入字符串，会被原样回填到响应里方便验证字符串往返链路；可为 null
     * @return JSON 字符串：{@code {"success":true,"message":"hello from native","echo":"<input>"}}
     */
    public static native String sampleJson(String input);
}
