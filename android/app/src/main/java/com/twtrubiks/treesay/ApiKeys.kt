package com.twtrubiks.treesay

/** Claude API key 在畫面上的處理。key 本身怎麼保管見 [ApiKeyStore]。 */
object ApiKeys {
    /**
     * 從信件、聊天、筆記貼過來常夾帶換行、空白、看不見的字元或引號。key 只有看得見的 ASCII，其餘全部拿掉——
     * 留著的話放不進 HTTP header，還沒連上 Claude 就先閃退。
     */
    fun sanitize(input: String): String = input.filter { it in '!'..'~' }

    /** 畫面上只露出結尾 4 碼：認得出是哪一把，旁邊的人也看不到整把。太短的連結尾都不露。 */
    fun masked(key: String): String = if (key.length <= 8) "••••" else "••••" + key.takeLast(4)
}
