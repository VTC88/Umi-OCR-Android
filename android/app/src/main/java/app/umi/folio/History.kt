package app.umi.folio

import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val compactWhitespace = Regex("[\\s\\p{Cf}]+")

/** Open and delete are siblings with separate hit regions. The modal captures
 * the note, not the adapter position (which may change on an index refresh). */
internal class NoteRow(private val activity: DeskActivity) : LinearLayout(activity) {
    private val ink = activity.ink
    private val date = SimpleDateFormat("MM月dd日  HH:mm", Locale.CHINA)
    private val preview = activity.text("", 16f).apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    private val meta = activity.text("", 13f, ink.note)
    private val open = activity.column().apply {
        background = activity.ripple(Color.TRANSPARENT, 16)
        isFocusable = true
        minimumHeight = activity.dp(76)
        setPadding(activity.dp(16), activity.dp(14), activity.dp(4), activity.dp(14))
        gravity = Gravity.CENTER_VERTICAL
        put(preview)
        put(meta, top = 8)
    }
    private val delete = activity.row().apply {
        background = activity.ripple(Color.TRANSPARENT, 14)
        gravity = Gravity.CENTER
        tooltipText = "删除这条记录"
        isFocusable = true
        put(Symbol(context, Mark.TRASH, ink.note), activity.dp(21), activity.dp(21))
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = activity.round(ink.paper, 16)
        put(open, 0, WRAP, 1f)
        put(delete, activity.dp(48), activity.dp(48))
        gap(6)
    }

    fun bind(note: Note) {
        val sample = note.text.replace(compactWhitespace, " ").trim()
            .ifEmpty { if (note.edited) "空白编辑稿" else "空白识别稿" }
        val kind = if (note.edited) "编辑稿" else "识别稿"
        val detail = "$kind  ·  ${date.format(Date(note.time))}"
        preview.text = sample
        meta.text = detail
        open.setOnClickListener { activity.desk.openNote(note.key) }
        delete.contentDescription = "删除记录，$detail，$sample"
        delete.setOnClickListener {
            activity.desk.cancelOpening()
            activity.confirmRemoval(note.key, sample, detail)
        }
    }
}

private fun DeskActivity.confirmRemoval(key: String, sample: String, detail: String) {
    drawer("删除这条记录？") {
        put(column().apply {
            background = round(ink.desk, 14)
            pad(14)
            put(text(sample, 16f).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END })
            put(text(detail, 13f, ink.note), top = 6)
        })
        put(text("这条记录的识别原文和编辑稿都将删除，无法恢复。原图和其他记录不受影响。", 14f, ink.note)
            .apply { pad(10, 14) })
        put(chip("确认删除", ink.warn, if (ink.dark) ink.desk else Color.WHITE) {
            dismiss()
            desk.deleteNote(key)
        })
        put(chip("取消") { dismiss() }, top = 4)
    }
}

internal fun DeskActivity.emptyNotes(onHome: Boolean) = column().apply {
    gravity = Gravity.CENTER
    pad(12, if (onHome) 28 else 56)
    put(Symbol(context, Mark.CLOCK, ink.note), dp(30), dp(30))
    put(text("还没有取词记录", 16f, ink.note, true).apply { gravity = Gravity.CENTER }, top = 12)
    put(text(if (onHome) "也可以从相册分享图片到轻描" else "取词后，最近的文字会显示在这里",
        14f, ink.note).apply { gravity = Gravity.CENTER }, top = 6)
}

private class SavedRows(private val activity: DeskActivity) :
    ListAdapter<Note, SavedRows.Holder>(object : DiffUtil.ItemCallback<Note>() {
        override fun areItemsTheSame(old: Note, new: Note) = old.key == new.key
        override fun areContentsTheSame(old: Note, new: Note) = old == new
    }) {
    class Holder(val row: NoteRow) : RecyclerView.ViewHolder(row)
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(NoteRow(activity).apply {
        layoutParams = RecyclerView.LayoutParams(MATCH, WRAP).apply { bottomMargin = activity.dp(10) }
    })
    override fun onBindViewHolder(holder: Holder, position: Int) = holder.row.bind(getItem(position))
}

fun DeskActivity.history(): View {
    val list = SavedRows(this)
    val items = RecyclerView(this).apply {
        layoutManager = LinearLayoutManager(context)
        adapter = list
    }
    val empty = scroll(emptyNotes(false))
    val wipe = chip("清空", fg = ink.warn) {
        if (!desk.clearing && desk.history.isNotEmpty()) {
            desk.cancelOpening()
            confirm("清空所有记录？", "本机保存的识别稿和编辑稿都会删除，无法撤销。", "确认清空") {
                desk.clear()
            }
        }
    }
    controls = {
        val blank = desk.history.isEmpty()
        wipe.visibility = if (blank) View.GONE else View.VISIBLE
        items.visibility = if (blank) View.GONE else View.VISIBLE
        empty.visibility = if (blank) View.VISIBLE else View.GONE
        list.submitList(desk.history)
    }
    controls?.invoke()
    return column().apply {
        pad(14, 8)
        put(header("全部记录", wipe))
        put(text("仅保留最近 $MAX_PAGES 条文字，不保存原图", 14f, ink.note).apply { pad(10, 10) })
        put(items, MATCH, 0, 1f)
        put(empty, MATCH, 0, 1f)
    }
}
