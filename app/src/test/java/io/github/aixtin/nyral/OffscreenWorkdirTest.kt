package io.github.aixtin.nyral

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import io.github.aixtin.nyral.files.WorkDir
import io.github.aixtin.nyral.tools.normalizeOffscreenUrl
import io.github.aixtin.nyral.tools.resolveCd
import io.github.aixtin.nyral.tools.shScriptWithCwd

/**
 * 离屏网址归一 + workdir 子目录围栏单测(2026-12-27)。
 * 固化: works/diary 等子目录放行(此前只认 diary 与提示词打架),
 * 穿越/绝对路径/隐藏目录出不了工作目录; offscreen 只认 http(s) 与裸域名。
 */
class OffscreenWorkdirTest {

    @Test
    fun subDir_allowedInsideWorkDir() {
        assertEquals("", WorkDir.normalizeSubDir(""))
        assertEquals("diary", WorkDir.normalizeSubDir("diary"))
        assertEquals("works", WorkDir.normalizeSubDir("works"))
        assertEquals("works", WorkDir.normalizeSubDir("works/"))
        assertEquals("下载", WorkDir.normalizeSubDir("下载"))
        assertEquals("日志/主日志", WorkDir.normalizeSubDir("日志/主日志"))
        assertEquals("works/sub", WorkDir.normalizeSubDir("works/sub"))
    }

    @Test
    fun subDir_traversalRejected() {
        assertNull(WorkDir.normalizeSubDir(".."))
        assertNull(WorkDir.normalizeSubDir("../diary"))
        assertNull(WorkDir.normalizeSubDir("works/../../etc"))
        assertNull(WorkDir.normalizeSubDir("works/.."))
        assertNull(WorkDir.normalizeSubDir("works//sub"))
        assertNull(WorkDir.normalizeSubDir("works\\sub"))
        assertNull(WorkDir.normalizeSubDir(".hidden"))
        assertNull(WorkDir.normalizeSubDir("works/.git"))
        assertNull(WorkDir.normalizeSubDir("a/b/c/d/e"))
        assertNull(WorkDir.normalizeSubDir("C:/works"))
    }

    @Test
    fun offscreenUrl_normalized() {
        assertEquals("https://example.com/a", normalizeOffscreenUrl("https://example.com/a"))
        assertEquals("http://example.com", normalizeOffscreenUrl("http://example.com"))
        assertEquals("https://example.com/a", normalizeOffscreenUrl("example.com/a"))
        assertEquals("https://sub.example.co.uk", normalizeOffscreenUrl(" sub.example.co.uk "))
    }

    @Test
    fun offscreenUrl_localPages() {
        assertEquals("https://works.local/index.html", normalizeOffscreenUrl("works/index.html"))
        assertEquals("https://works.local/office3d.html", normalizeOffscreenUrl("works/office3d.html"))
        assertEquals("https://workdir.local/office3d/index.html", normalizeOffscreenUrl("office3d/index.html"))
        assertEquals("https://workdir.local/cat.html", normalizeOffscreenUrl("cat.html"))
        assertEquals("https://works.local/index.html",
            normalizeOffscreenUrl("Download/Nyral_work/works/index.html"))
        assertEquals("https://works.local/index.html",
            normalizeOffscreenUrl("/storage/emulated/0/Download/Nyral_work/works/index.html"))
        assertEquals("https://works.local/index.html",
            normalizeOffscreenUrl("file:///storage/emulated/0/Download/Nyral_work/works/index.html"))
        assertEquals("https://works.local/index.html", normalizeOffscreenUrl("https://works.local/index.html"))
    }

    @Test
    fun cd_resolveInsideWorkDir() {
        assertEquals("", resolveCd("works", ""))
        assertEquals("works", resolveCd("", "works"))
        assertEquals("works/sub", resolveCd("works", "sub"))
        assertEquals("", resolveCd("works", ".."))
        assertEquals("", resolveCd("", ".."))
        assertEquals("diary", resolveCd("works", "../diary"))
        assertEquals("works", resolveCd("", "Download/Nyral_work/works"))
        // 根写法无尾斜杠不能跟当前目录重复拼(2026-12-27: works/Download/Nyral_work)
        assertEquals("", resolveCd("works", "Download/Nyral_work"))
        assertEquals("", resolveCd("works", "Download/Nyral_work/"))
        assertEquals("", resolveCd("works", "/storage/emulated/0/Download/Nyral_work"))
        assertEquals("", resolveCd("works", "Nyral_work"))
        assertEquals("diary", resolveCd("works", "Download/Nyral_work/diary"))
        assertNull(resolveCd("", "/etc"))
        assertNull(resolveCd("", ".hidden"))
    }

    @Test
    fun shRun_inheritsTerminalCwdWithoutDoubleJoin() {
        val root = "/storage/emulated/0/Download/Nyral_work"
        // cd works 后普通脚本: 先进 works 再跑
        assertEquals("cd '$root/works' && ls", shScriptWithCwd("works", "ls"))
        // 没 cd 过: 工作目录根起步, 相对路径不用她自己补 cd
        assertEquals("cd '$root' && ls", shScriptWithCwd("", "ls"))
        // 脚本自己 cd 根的相对写法: 改写绝对, 不拼成 works/Download/Nyral_work
        assertEquals("cd '$root' && ls", shScriptWithCwd("works", "cd Download/Nyral_work && ls"))
        assertEquals("cd '$root/works' && ls", shScriptWithCwd("diary", "cd Download/Nyral_work/works && ls"))
        // 开头 cd 绝对路径听她的; cd 相对子目录按终端当前目录算
        assertEquals("cd /sdcard && ls", shScriptWithCwd("works", "cd /sdcard && ls"))
        assertEquals("cd '$root/works' && cd sub && ls", shScriptWithCwd("works", "cd sub && ls"))
        assertEquals("", shScriptWithCwd("works", ""))
    }

    @Test
    fun offscreenUrl_rejected() {
        assertNull(normalizeOffscreenUrl(""))
        assertNull(normalizeOffscreenUrl("搜索词"))
        assertNull(normalizeOffscreenUrl("two words.com"))
        assertNull(normalizeOffscreenUrl("file:///etc/passwd"))
        assertNull(normalizeOffscreenUrl("/etc/passwd"))
        assertNull(normalizeOffscreenUrl("works/../../etc/passwd.html"))
        assertNull(normalizeOffscreenUrl("works/.hidden/x.html"))
        assertNull(normalizeOffscreenUrl("javascript:alert(1)"))
        assertNull(normalizeOffscreenUrl("intent://x"))
        assertNull(normalizeOffscreenUrl("localhost"))
    }
}
