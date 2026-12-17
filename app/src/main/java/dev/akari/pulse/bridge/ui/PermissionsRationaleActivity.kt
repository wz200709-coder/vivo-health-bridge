package dev.akari.pulse.bridge.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Health Connect requires a declared rationale activity for `ACTION_SHOW_PERMISSIONS_RATIONALE`.
 * It explains the write permissions and never touches data itself.
 */
class PermissionsRationaleActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp),
                    ) {
                        Text("为什么需要这些权限", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            "\n本应用写入 Health Connect 的数据：睡眠、心率、血氧、步数、距离、活动热量、锻炼。" +
                                "\n\n这些数据来自手机本地的 vivo 健康服务（手表同步到手机的数据）。" +
                                "本应用没有联网权限，读取到的数据不会被上传到任何服务器，" +
                                "也不会被本应用自行保存；写入 Health Connect 后由系统统一管理。" +
                                "\n\n你可以随时在 Health Connect 里撤销授权或删除记录。",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            "\n未授予权限时，应用不会读取任何健康数据，也不会写入任何记录。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Button(
                            onClick = { finish() },
                            modifier = Modifier.padding(top = 24.dp),
                        ) { Text("知道了") }
                    }
                }
            }
        }
    }
}
