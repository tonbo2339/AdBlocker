package io.github.tonbo2339.adblocker.settings

import android.content.Intent
import android.database.ContentObserver
import android.icu.text.ListFormatter
import android.net.Uri
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.net.toUri
import androidx.core.view.isVisible
import io.github.tonbo2339.adblocker.R
import io.github.tonbo2339.adblocker.block.BlockList
import io.github.tonbo2339.adblocker.block.BlockListSource
import io.github.tonbo2339.adblocker.block.BlockListUpdater
import io.github.tonbo2339.adblocker.data.Prefs
import io.github.tonbo2339.adblocker.databinding.ItemSourceRowBinding
import io.github.tonbo2339.adblocker.ipc.Core
import io.github.tonbo2339.adblocker.ui.showInputDialog
import io.github.tonbo2339.adblocker.update.UpdateJobs
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** ブロックリスト: 状態 (件数・最終確認・今すぐ更新)、使うリストの選択 (組み込みのオン / オフと、URL での追加)。 */
class BlocklistsActivity : SettingsPageActivity() {

    override val pageTitle = R.string.title_blocklists

    private val numberFormat = NumberFormat.getIntegerInstance()

    /** 日付は端末の言語に関係なく 年/月/日 の順で表示する (作者の希望)。 */
    private val dateFormat = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault())

    private lateinit var domainsRow: SettingRow
    private lateinit var checkedRow: SettingRow
    private lateinit var updateRow: SettingRow
    private lateinit var sourcesFooter: TextView
    private lateinit var builtInCard: SettingsBuilder.Card
    private lateinit var customCard: SettingsBuilder.Card

    /** ダウンロード中か (まだ無いリストを「ダウンロード中」と見せる)。 */
    private var downloading = false

    /** 「今すぐ更新」をタップしたときの UpdateJobs の seq (結果を待っていなければ null)。これより増えたら結果を表示する。 */
    private var awaitedSeq: Int? = null

    /** 件数を数え直した時点の seq。更新が終わって増えたら、数え直す。 */
    private var countedSeq = 0

    /** 更新のジョブの様子を見張る (表示している間だけ)。 */
    private var jobWatcher: ContentObserver? = null

    /** ブロックしているドメインの数 (本体のプロセスに尋ねる。読み込みに時間がかかるので、別のスレッドで受け取る)。 */
    private var domainCount: Int? = null

    /** 取得元ごとのルール数 (ファイルを読んで数える)。 */
    private var counts: Map<String, Int?> = emptyMap()

    /** 端末のファイルの取得元の名前 (ファイルの提供元に尋ねるので、別のスレッドで調べる)。 */
    private var names: Map<String, String> = emptyMap()

    /** 選択の変更を本体に送るスレッド (selectionChanged)。 */
    private val selectionExecutor = Executors.newSingleThreadExecutor()

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) addFile(uri)
    }

    override fun SettingsBuilder.build(savedInstanceState: Bundle?) {
        header(R.string.section_blocklist_status)
        card {
            // 値 (件数・日時) が長いので、行頭のアイコンは付けない
            domainsRow = info(R.string.row_domains)
            checkedRow = info(R.string.row_last_checked)
            updateRow = action(R.string.row_update_now) {
                val context = this@BlocklistsActivity
                awaitedSeq = Core.jobsStatus(context, UpdateJobs.Kind.BLOCKLIST).seq
                Core.jobsRunNow(context, UpdateJobs.Kind.BLOCKLIST)
            }
        }
        sourcesFooter = footer()

        header(R.string.section_built_in_lists)
        builtInCard = card {}
        footer(R.string.built_in_lists_footer)

        header(R.string.section_custom_lists)
        customCard = card {}
        footer(R.string.custom_lists_footer)

        val app = applicationContext
        countedSeq = Core.jobsStatus(app, UpdateJobs.Kind.BLOCKLIST).seq
        loadCounts()
    }

    override fun refresh() {
        // ドメイン数は、本体のプロセスから受け取るまで「–」
        domainsRow.value = domainCount?.let { getString(R.string.blocklist_value, numberFormat.format(it)) } ?: "–"
        val checkedAt = Prefs.blocklistCheckedAt(this)
        checkedRow.value = if (checkedAt == 0L) getString(R.string.last_checked_never) else dateFormat.format(Date(checkedAt))
        val sources = BlockListUpdater.sources(this)
        // 区切り方は言語に合わせる (英語は "A and B"、日本語は "A、B")
        sourcesFooter.text = if (sources.isEmpty()) {
            getString(R.string.sources_footer_none)
        } else {
            getString(R.string.sources_footer, ListFormatter.getInstance().format(sources.map { names[it.id] ?: it.name }))
        }
        show()
    }

    override fun onStart() {
        super.onStart()
        // 今すぐ更新・足したリストのダウンロードの進み具合を見る (閉じている間に終わった分も、ここで反映する)
        jobWatcher = Core.watchJobs(this) { onUpdateStatus() }
        onUpdateStatus()
    }

    override fun onStop() {
        jobWatcher?.let { Core.stopWatchingJobs(this, it) }
        jobWatcher = null
        super.onStop()
    }

    override fun onDestroy() {
        // 送りかけの選択の変更は送り終えてから、スレッドを終える
        selectionExecutor.shutdown()
        super.onDestroy()
    }

    /** 「今すぐ更新」の進み具合を表示する。終わったら件数を数え直し、このタップで始めた更新なら結果を知らせる。 */
    private fun onUpdateStatus() {
        val status = Core.jobsStatus(this, UpdateJobs.Kind.BLOCKLIST)
        downloading = status.phase != UpdateJobs.Phase.IDLE
        updateRow.busy = downloading
        updateRow.title = getString(
            when (status.phase) {
                UpdateJobs.Phase.WAITING_NETWORK -> R.string.update_waiting_network
                UpdateJobs.Phase.RUNNING -> R.string.updating
                UpdateJobs.Phase.IDLE -> R.string.row_update_now
            }
        )
        if (downloading) {
            show()
            return
        }
        if (status.seq != countedSeq) {
            countedSeq = status.seq
            refresh()
            loadCounts()
        } else {
            show()
        }
        val awaited = awaitedSeq ?: return
        if (status.seq <= awaited) return
        awaitedSeq = null
        Toast.makeText(this, if (status.outcome?.ok == true) R.string.update_done else R.string.update_failed, Toast.LENGTH_SHORT).show()
    }

    private fun loadCounts() {
        val app = applicationContext
        thread {
            val all = BlockListUpdater.BUILT_IN + Prefs.customSourceUrls(app).map { BlockListUpdater.custom(it) }
            val result = all.associate { it.id to BlockListUpdater.ruleCount(app, it) }
            val fileNames = all.filter { it.isFile }.associate { it.id to BlockListUpdater.displayName(app, it) }
            // 本体が読み込んでいなければ、ここで読み込む (少し時間がかかる)。本体のプロセスにつながらなければ「–」のまま
            val size = try {
                Core.blocklistSize(app)
            } catch (e: IllegalStateException) {
                null
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                counts = result
                names = fileNames
                domainCount = size
                // 名前が分かったので、「使っているリスト」の説明も作り直す
                refresh()
            }
        }
    }

    /** 取得元の一覧を作り直す。 */
    private fun show() {
        builtInCard.clear()
        for (source in BlockListUpdater.BUILT_IN) {
            val row = sourceRow(source.name, listOfNotNull(countText(source), source.license).joinToString(getString(R.string.list_separator)))
            row.toggle.isChecked = Prefs.isSourceEnabled(this, source)
            row.toggle.setOnCheckedChangeListener { _, checked ->
                Prefs.setSourceEnabled(this, source, checked)
                selectionChanged()
            }
            // 行のどこを押してもスイッチを切り替える (iOS の設定と同じ)
            row.row.setOnClickListener { row.toggle.toggle() }
            builtInCard.custom(row.root)
        }

        customCard.clear()
        for (url in Prefs.customSourceUrls(this).sorted()) {
            val source = BlockListUpdater.custom(url)
            val name = names[source.id] ?: source.name
            // ファイルの場所 (content://…) は長くて読めないので、「端末のファイル」とだけ出す
            val where = if (source.isFile) getString(R.string.list_from_file) else url
            val row = sourceRow(name, listOfNotNull(countText(source), where).joinToString(getString(R.string.list_separator)))
            row.toggle.isVisible = false
            row.row.setOnClickListener { confirmDelete(url, name) }
            customCard.custom(row.root)
        }
        customCard.action(R.string.list_add) { showAddDialog() }
        customCard.action(R.string.list_add_file) { filePicker.launch(arrayOf("*/*")) }
    }

    private fun sourceRow(title: String, subtitle: String): ItemSourceRowBinding =
        ItemSourceRowBinding.inflate(layoutInflater, builtInCard.layout, false).apply {
            this.title.text = title
            this.subtitle.text = subtitle
            row.setBackgroundResource(R.drawable.bg_row_pressed)
            // 区切り線はカードの側で入れる
            separator.isVisible = false
        }

    private fun countText(source: BlockListSource): String? {
        val enabled = !source.builtIn || Prefs.isSourceEnabled(this, source)
        if (!enabled) return null
        val count = counts[source.id]
        return when {
            count != null -> getString(R.string.list_rules, numberFormat.format(count))
            // 同梱の StevenBlack はダウンロード前でも使える
            source.id == BlockList.BUNDLED_SOURCE_ID -> getString(R.string.list_bundled)
            !counts.containsKey(source.id) -> null
            downloading -> getString(R.string.updating)
            else -> getString(R.string.list_not_downloaded)
        }
    }

    /**
     * 選択を変えたら、外したリストはすぐ使わなくし、足したリストはダウンロードする。
     * 本体は更新が終わるまで待つことがある (BlockListUpdater の排他) ので、続けて切り替えても 1 本のスレッドで順に送る
     * (切り替えるたびにスレッドを作ると、本体の binder のスレッドを使い切り、画面からの呼び出しが止まる)。
     */
    private fun selectionChanged() {
        val app = applicationContext
        selectionExecutor.execute {
            try {
                Core.blocklistSelectionChanged(app)
            } catch (e: IllegalStateException) {
                // 本体のプロセスに続けてつながらなかった (ipc/Core)。本体が次に起動したときに、選択どおりに読み込む
                return@execute
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                refresh()
                loadCounts()
            }
        }
    }

    private fun showAddDialog() {
        showInputDialog(
            title = R.string.list_add,
            hint = R.string.list_url_hint,
            error = R.string.list_url_invalid,
            parse = BlockListUpdater::normalizeUrl,
        ) { url ->
            Prefs.setCustomSourceUrls(this, Prefs.customSourceUrls(this) + url)
            selectionChanged()
            show()
        }
    }

    /** 選んだファイルを、リストの取得元に足す。あとで読めるよう、読む許可を保存しておく。 */
    private fun addFile(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            // 許可を保存できないファイル (一時的な場所など) は、次に読めなくなるので足さない
            Toast.makeText(this, R.string.list_file_unreadable, Toast.LENGTH_LONG).show()
            return
        }
        Prefs.setCustomSourceUrls(this, Prefs.customSourceUrls(this) + uri.toString())
        selectionChanged()
        show()
    }

    private fun confirmDelete(url: String, name: String) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.list_delete_title, name))
            .setPositiveButton(R.string.action_delete) { _, _ ->
                if (BlockListUpdater.isFileUrl(url)) {
                    try {
                        contentResolver.releasePersistableUriPermission(url.toUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: SecurityException) {
                        // 保存していなかった
                    }
                }
                Prefs.setCustomSourceUrls(this, Prefs.customSourceUrls(this) - url)
                selectionChanged()
                show()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }
}
