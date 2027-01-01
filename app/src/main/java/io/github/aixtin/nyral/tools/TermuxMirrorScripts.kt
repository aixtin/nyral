package io.github.aixtin.nyral.tools

import java.util.Base64

/** TermuxMirror 脚本模板与输出解析(与主流程分开, 同包扩展)。 */

/** 读配置的输出解析: 文件表 + 架构。 */
internal fun TermuxMirror.parseReadOutput(out: String): Pair<Map<String, String>, String> {
    val files = linkedMapOf<String, String>()
    var arch = ""; var cur: String? = null; val buf = StringBuilder()
    for (line in out.lineSequence()) {
        when {
            line.startsWith("NYRAL_ARCH=") -> arch = line.removePrefix("NYRAL_ARCH=").trim()
            line.startsWith("NYRAL_FILE=") -> { cur = line.removePrefix("NYRAL_FILE=").trim(); buf.setLength(0) }
            line == "NYRAL_END" -> { cur?.let { files[it] = buf.toString() }; cur = null }
            cur != null -> buf.append(line).append('\n')
        }
    }
    return files to arch
}

/** 切换脚本: 先备份, 新内容走 base64 落临时文件再灌回原文件(保住属主和权限), 任何一步失败都停。 */
internal fun TermuxMirror.switchScript(backupName: String, newContent: String): String {
    val b64 = Base64.getEncoder().encodeToString(newContent.toByteArray(Charsets.UTF_8))
    return """
        P="${'$'}{PREFIX:-/data/data/com.termux/files/usr}"
        F="${'$'}P/etc/apt/sources.list"
        B="${'$'}P/etc/apt/$backupName"
        [ -e "${'$'}B" ] && B="${'$'}B-${'$'}${'$'}"
        cp -p "${'$'}F" "${'$'}B" || exit 11
        printf %s '$b64' | base64 -d > "${'$'}F.nyral-tmp" || exit 12
        cat "${'$'}F.nyral-tmp" > "${'$'}F" || { cat "${'$'}B" > "${'$'}F"; exit 13; }
        rm -f "${'$'}F.nyral-tmp"
        echo "NYRAL_BACKUP=${'$'}B"
    """.trimIndent()
}

/** 回滚脚本: 备份路径只认自己生成的那种形态, 输出里混进别的东西也拼不进命令。 */
internal fun TermuxMirror.rollbackScript(backupPath: String): String? {
    if (!Regex("/data/data/[A-Za-z0-9_.]+/files/usr/etc/apt/sources\\.list\\.nyral-bak-[A-Za-z0-9_\\-]+")
            .matches(backupPath)) return null
    return "cat '$backupPath' > \"\${PREFIX:-/data/data/com.termux/files/usr}/etc/apt/sources.list\" && echo NYRAL_ROLLED_BACK"
}

internal fun TermuxMirror.execExit(result: String): Int? =
    Regex("exit=(-?\\d+)").find(result.lineSequence().firstOrNull().orEmpty())
        ?.groupValues?.get(1)?.toIntOrNull()

internal fun TermuxMirror.execOutput(result: String): String =
    result.substringAfter('\n', "")

/** Termux 本身没跑起来的那几种回话: 原命令也不用再跑了, 这条说明就是答案。 */
internal fun TermuxMirror.didntRun(result: String): Boolean =
    listOf("[Termux 未配置", "[Termux 没接单", "[Termux 还没初始化", "[Termux 现装")
        .any { result.startsWith(it) || result.contains("\n$it") }

