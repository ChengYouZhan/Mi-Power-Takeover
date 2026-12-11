package com.rd.mipowertakeover

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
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
        // 從 Shizuku 切回來時（例如剛啟動 Shizuku）重新偵測
        vm.refreshShizuku()
        diagVm.refreshFlags()
    }
}
