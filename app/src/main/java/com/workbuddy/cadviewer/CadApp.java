package com.workbuddy.cadviewer;

import android.app.Application;

/** 应用入口：只做一件事——尽早安装崩溃日志捕获，保证解析阶段崩溃也能记下来。 */
public class CadApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        CrashLog.install(this);
    }
}
