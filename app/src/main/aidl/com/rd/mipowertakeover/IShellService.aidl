package com.rd.mipowertakeover;

import android.os.Bundle;

// 透過 Shizuku UserService 以 shell(2000) 或 root(0) 身分執行指令
interface IShellService {

    // Shizuku 規定的銷毀方法，transaction code 必須是 16777114
    void destroy() = 16777114;

    // 執行 sh -c <cmd>，回傳 Bundle：code(int)、out(String)、err(String)
    Bundle exec(String cmd, long timeoutMs) = 1;

    // 服務所在程序的 uid：2000 = shell (ADB)，0 = root
    int uid() = 2;
}
