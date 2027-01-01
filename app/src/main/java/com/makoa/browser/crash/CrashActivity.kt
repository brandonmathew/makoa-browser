package com.makoa.browser.crash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import com.makoa.browser.MainActivity
import com.makoa.browser.ui.theme.MakoaSpacing
import com.makoa.browser.ui.theme.MakoaTheme

/**
 * Crash screen. Runs in the `:crash` process (see AndroidManifest)
 * so it can show even when the main process has died.
 */
class CrashActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val report = intent.getStringExtra(CrashHandler.EXTRA_REPORT)
            ?: "No crash report was attached. Check crashlog.txt in the app's external files directory."
        setContent {
            MakoaTheme {
                CrashScreen(
                    report = report,
                    onCopy = { copyReport(report) },
                    onShare = { shareReport(report) },
                    onRestart = { restartApp() },
                )
            }
        }
    }

    private fun copyReport(report: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Makoa crash report", report))
    }

    private fun shareReport(report: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Makoa Browser crash report")
            putExtra(Intent.EXTRA_TEXT, report)
        }
        startActivity(Intent.createChooser(send, "Share crash report"))
    }

    private fun restartApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        startActivity(intent)
        finish()
    }
}

@Composable
fun CrashScreen(
    report: String,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onRestart: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(MakoaSpacing.md),
        ) {
            Text(
                text = "Makoa Browser crashed",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(MakoaSpacing.sm))
            Text(
                text = "A redacted report was saved to the app's external files " +
                    "directory (crashlog.txt). It contains no URLs or onion addresses.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(MakoaSpacing.md))
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
            ) {
                Text(
                    text = report,
                    modifier = Modifier
                        .padding(MakoaSpacing.md)
                        .verticalScroll(rememberScrollState()),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(Modifier.height(MakoaSpacing.md))
            Row(modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onCopy, modifier = Modifier.weight(1f)) {
                    Text("Copy", maxLines = 1, softWrap = false)
                }
                Spacer(Modifier.padding(horizontal = MakoaSpacing.xs))
                OutlinedButton(onClick = onShare, modifier = Modifier.weight(1f)) {
                    Text("Share", maxLines = 1, softWrap = false)
                }
                Spacer(Modifier.padding(horizontal = MakoaSpacing.xs))
                Button(onClick = onRestart, modifier = Modifier.weight(1f)) {
                    Text("Restart", maxLines = 1, softWrap = false)
                }
            }
        }
    }
}
