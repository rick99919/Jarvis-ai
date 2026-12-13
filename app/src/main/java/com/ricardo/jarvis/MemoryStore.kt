package com.ricardo.jarvis

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Memória permanente local (SQLite): sobrevive fechar o app, é consultável e apagável. */
class MemoryStore(context: Context) : SQLiteOpenHelper(context, "jarvis_memory.db", null, 1) {
    data class Memory(val id: Long, val text: String, val category: String, val createdAt: Long)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE memories(id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, category TEXT NOT NULL, created_at INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX idx_memories_text ON memories(text)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) { /* v1 */ }

    fun remember(text: String, category: String = "geral"): Long {
        val clean = text.trim().take(1000); if (clean.isEmpty()) return -1
        // Dedupe: mesma memória não entra duas vezes.
        readableDatabase.query("memories", arrayOf("id"), "text=?", arrayOf(clean), null, null, null).use {
            if (it.moveToFirst()) return it.getLong(0)
        }
        return writableDatabase.insert("memories", null, ContentValues().apply {
            put("text", clean); put("category", category); put("created_at", System.currentTimeMillis())
        })
    }

    fun all(limit: Int = 100): List<Memory> = query(null, null, limit)
    // Escapa curingas do LIKE: sem isso, "esquece %" apagaria TODAS as
    // memórias e "_" casaria qualquer caractere (bug real da Fase 1).
    private fun likeArg(term: String): String =
        "%" + term.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

    fun search(term: String, limit: Int = 20): List<Memory> =
        query("text LIKE ? ESCAPE '\\'", arrayOf(likeArg(term)), limit)

    private fun query(where: String?, args: Array<String>?, limit: Int): List<Memory> {
        val out = mutableListOf<Memory>()
        readableDatabase.query("memories", arrayOf("id","text","category","created_at"), where, args, null, null, "created_at DESC", limit.toString()).use { c ->
            while (c.moveToNext()) out.add(Memory(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3)))
        }
        return out
    }

    /** Apaga memórias que contêm o termo. Retorna quantas apagou. */
    fun forget(term: String): Int {
        val clean = term.trim(); if (clean.isEmpty()) return 0
        return writableDatabase.delete("memories", "text LIKE ? ESCAPE '\\'", arrayOf(likeArg(clean)))
    }
    fun forgetAll(): Int = writableDatabase.delete("memories", null, null)
    fun count(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM memories", null).use {
        if (it.moveToFirst()) it.getInt(0) else 0
    }
}
