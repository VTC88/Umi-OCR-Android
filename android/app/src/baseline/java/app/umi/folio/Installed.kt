package app.umi.folio

import android.content.Context

internal fun installedEngine(context: Context): OcrEngine = BundledText(context)
internal const val MODEL_NOTE = "识别模型已随应用安装。遇到设备不兼容时，可单独尝试拉丁文字。"
