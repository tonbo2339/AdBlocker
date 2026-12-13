package io.github.tonbo2339.adblocker

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * 画面と VPN のプロセスの分け方 (Proc.kt) が崩れていないかを確かめる。
 * - manifest: 画面 (アクティビティ) は ":ui"、それ以外 (サービス・受信・ショートカット) は本体のプロセス。
 * - 画面のコード (ui/・settings/) は、本体のメモリにある状態を直接使わず、ipc/Core を通す
 *   (画面のプロセスでは、それらのオブジェクトは空のままなので、使うと黙って違う値になる)。
 */
class ProcessSplitTest {

    private val src = File("src/main/java/io/github/tonbo2339/adblocker")
    private val android = "http://schemas.android.com/apk/res/android"

    @Test
    fun activitiesRunInTheUiProcessAndEverythingElseInTheMainProcess() {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val activities = doc.getElementsByTagName("activity").elements()
        assertTrue(activities.size > 5)
        for (a in activities) {
            val name = a.getAttributeNS(android, "name")
            // ショートカットは本体のプロセスで VPN を直接操作する (画面は出さない)
            val expected = if (name.endsWith(".ShortcutActivity")) "" else Proc.UI_SUFFIX
            assertEquals(name, expected, a.getAttributeNS(android, "process"))
        }
        for (tag in listOf("service", "receiver", "provider")) {
            for (e in doc.getElementsByTagName(tag).elements()) {
                assertEquals(e.getAttributeNS(android, "name"), "", e.getAttributeNS(android, "process"))
            }
        }
    }

    @Test
    fun uiCodeUsesCoreForMainProcessState() {
        val files = listOf("ui", "settings").flatMap { File(src, it).walk().filter { f -> f.extension == "kt" }.toList() }
        assertTrue(files.size > 10)
        val problems = files.flatMap { file ->
            file.readLines().withIndex()
                .filter { (_, line) -> !line.isCommentOrImport() && FORBIDDEN.any { it.containsMatchIn(line) } }
                .map { (i, line) -> "${file.name}:${i + 1}: ${line.trim()}" }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    /** 画面のプロセスだけで使うもの (ファイルを読んで増えるメモリを VPN のプロセスに残さないため)。本体の側のコードからは使わない。 */
    @Test
    fun mainProcessCodeDoesNotUseUiOnlyObjects() {
        val mainSide = listOf("vpn", "ipc", "log", "data", "update", "surface", "dns")
            .flatMap { File(src, it).walk().filter { f -> f.extension == "kt" }.toList() }
        assertTrue(mainSide.size > 10)
        val problems = mainSide.flatMap { file ->
            file.readLines().withIndex()
                .filter { (_, line) -> !line.isCommentOrImport() && UI_ONLY.containsMatchIn(line) }
                .map { (i, line) -> "${file.name}:${i + 1}: ${line.trim()}" }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun uiIntentsNameTheRealMainActivity() {
        assertEquals(io.github.tonbo2339.adblocker.ui.MainActivity::class.java.name, io.github.tonbo2339.adblocker.surface.UiIntents.MAIN_ACTIVITY)
        assertEquals(io.github.tonbo2339.adblocker.settings.SettingsActivity::class.java.name, io.github.tonbo2339.adblocker.surface.UiIntents.SETTINGS_ACTIVITY)
    }

    @Test
    fun onlyTheLauncherActivityIsExported() {
        // export した画面はほかのアプリから開ける。「新しいバージョンがあります」の通知は、export していない設定の画面を開く
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val exported = doc.getElementsByTagName("activity").elements()
            .filter { it.getAttributeNS(android, "exported") == "true" }
            .map { it.getAttributeNS(android, "name") }
        assertEquals(listOf(".ui.MainActivity"), exported)
    }

    private fun org.w3c.dom.NodeList.elements(): List<Element> = (0 until length).map { item(it) as Element }

    private fun String.isCommentOrImport(): Boolean = trimStart().let { it.startsWith("import ") || it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") }

    private companion object {
        /** 本体のプロセスのメモリにある状態 (画面からは Core を通す)。ファイルだけを読むもの (DomainCheck.check など) は使ってよい。 */
        val FORBIDDEN = listOf(
            Regex("""\bAdBlockVpnService\.(start|stop|rebuildIfActive|refreshNotification|refreshWifi|state|isRunning)\b"""),
            Regex("""\bPause\."""),
            Regex("""\bWifiNetworks\.(list|add|remove|replace|isUnblocked|knowsCurrent|load|setCurrent)\b"""),
            Regex("""\bUserRules\.(add|remove|list|merge|replace|ruleOwner|ruleFor|size|load)\b"""),
            Regex("""\bQueryLog\.(snapshot|version|enabled|clear|add|prepend)\b"""),
            Regex("""\bQueryLogFiles\."""),
            Regex("""\bDebugLog\."""),
            Regex("""\b(StatsStore|SessionStats|StatusSurfaces|SettingsBackup|BlockingControl|Diagnostics)\."""),
            Regex("""\bBlockList\.(load|reload|size|isBlocked)\b"""),
            Regex("""\bBlockListUpdater\.(applySelection|updateFiles|update|hasMissing)\b"""),
            Regex("""\bUpdateJobs\.(status|runNow|scheduleDaily|removeLegacyWork)\b"""),
            Regex("""\bDomainCheck\.live\b"""),
            Regex("""\bgetSharedPreferences\b"""),
            Regex("""\bAdBlockerApp\."""),
        )

        /**
         * ListBreakdown: リストのファイルを読んで数えるので、画面のプロセスで使う。
         * 画面のクラス (`XxxActivity::class`): 本体のプロセスに画面のクラスを読み込まないよう、surface/UiIntents の名前で開く
         * (本体で動く ShortcutActivity だけは使ってよい)。
         */
        val UI_ONLY = Regex("""\bListBreakdown\.|\b(?!ShortcutActivity\b)\w+Activity::class""")
    }
}
