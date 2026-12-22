package com.rd.mipowertakeover

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.rd.mipowertakeover.shell.AdbShell
import com.rd.mipowertakeover.shell.Shell
import com.rd.mipowertakeover.ui.MainScreen
import com.rd.mipowertakeover.ui.theme.MyApplicationTheme

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()
    private val diagVm: DiagViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                MainScreen(vm, diagVm)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 從系統設定切回來時重新偵測
        AdbShell.visible = true
        Shell.refresh()
        diagVm.refreshFlags()
    }

    override fun onStop() {
        super.onStop()
        AdbShell.visible = false
        if (!isChangingConfigurations) Shell.release()
    }
}
