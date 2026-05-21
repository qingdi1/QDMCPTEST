# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# 保留Xposed入口类
-keep class com.qingdi.qdunitymcp.xposed.XposedEntry { *; }

# 保留HttpServer类
-keep class com.qingdi.qdunitymcp.HttpServer { *; }

# 保留NativeBridge类
-keep class com.qingdi.qdunitymcp.NativeBridge { *; }

# 保留所有内部类
-keep class com.qingdi.qdunitymcp.** { *; }

# 忽略Ktor使用的缺失类（Android环境中不存在）
-dontwarn java.lang.management.ManagementFactory
-dontwarn java.lang.management.RuntimeMXBean

# 忽略SLF4J日志框架的缺失绑定
-dontwarn org.slf4j.impl.StaticLoggerBinder
-dontwarn org.slf4j.*