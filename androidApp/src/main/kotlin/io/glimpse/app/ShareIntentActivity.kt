package io.glimpse.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

/**
 * 系统分享菜单（Share Intent）透明半屏弹窗接收入口：
 * 从抖音/其它 App 分享直达解析与下单，下载任务挂在 GlimpseApplication 全局作用域执行，
 * 关闭弹窗后后台下载与实况封装继续完成。
 */
class ShareIntentActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        enableHighRefreshRate()
        val sharedText = if (intent?.action == Intent.ACTION_SEND) {
            intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        } else {
            ""
        }
        val container = (application as GlimpseApplication).appContainer
        setContent {
            ShareQuickParseSheet(
                container = container,
                sharedText = sharedText,
                onOpenMainApp = {
                    val mainIntent = Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                    startActivity(mainIntent)
                    finish()
                },
                onDismiss = { finish() }
            )
        }
    }
}
