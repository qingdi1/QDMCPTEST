# Add project specific ProGuard rules here.

# 保留Xposed入口类
-keep class com.qingdi.qdunitymcp.xposed.XposedEntry { *; }

# 保留所有内部类
-keep class com.qingdi.qdunitymcp.xposed.** { *; }

# 忽略Xposed API的缺失类警告
-dontwarn de.robv.android.xposed.**