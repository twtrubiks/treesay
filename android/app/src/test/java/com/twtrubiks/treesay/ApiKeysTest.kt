package com.twtrubiks.treesay

import org.junit.Assert.assertEquals
import org.junit.Test

class ApiKeysTest {

    /** 從信件或筆記貼過來常夾帶換行與空白。 */
    @Test
    fun pastedWhitespaceRemoved() {
        assertEquals("sk-ant-api03-abcd", ApiKeys.sanitize("  sk-ant-api03-\nabcd \t"))
        assertEquals("sk-ant-api03-abcd", ApiKeys.sanitize("　sk-ant-api03-abcd　"))
    }

    /** 從聊天或筆記貼過來，還會夾帶看不見的字元、中文、被換成全形的符號：放進 HTTP header 會讓整個 App 閃退。 */
    @Test
    fun charactersThatCannotBeInAKeyRemoved() {
        assertEquals("sk-ant-api03-abcd", ApiKeys.sanitize("\u200Bsk-ant-api03-\u2060abcd\uFEFF"))
        assertEquals("sk-ant-api03-abcd", ApiKeys.sanitize("「sk-ant-api03-abcd」…"))
        assertEquals("", ApiKeys.sanitize("我的鑰匙"))
    }

    @Test
    fun onlyTheLastFourShown() {
        assertEquals("••••wxyz", ApiKeys.masked("sk-ant-api03-0123456789wxyz"))
    }

    @Test
    fun shortKeyNotRevealed() {
        assertEquals("••••", ApiKeys.masked("sk-ant-1"))
    }
}
