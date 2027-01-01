package dev.nostafobic.qefto.phonecopy

import android.provider.ContactsContract.CommonDataKinds
import java.util.Base64

/** Contacts as a normal .vcf (vCard 3.0), which every phone reads: names, numbers, addresses, birthdays, notes and pictures. */
internal object VCard {
    fun write(people: List<Person>): String = buildString { people.forEach { append(card(it)) } }

    private fun card(p: Person) = buildString {
        line("BEGIN:VCARD"); line("VERSION:3.0")
        val rows = p.parts.flatMap { it.rows }.distinct()
        val name = rows.firstOrNull { it.kind == Person.NAME }?.values.orEmpty()
        line("FN:" + text(p.name.ifBlank { p.numbers.firstOrNull() ?: "?" }))
        // Family, given, middle, prefix, suffix, as Android's columns 3, 2, 5, 4, 6.
        line("N:" + listOf(3, 2, 5, 4, 6).joinToString(";") { text(name[it].orEmpty()) }.let { if (it == ";;;;") text(p.name) + it else it })
        var picture = false
        for (row in rows) {
            val v = row.values
            val one = v[1].orEmpty()
            when (row.kind) {
                Person.PHONE -> if (one.isNotBlank()) line("TEL;TYPE=${phone(v[2])}:${text(one)}")
                Person.MAIL -> if (one.isNotBlank()) line("EMAIL;TYPE=${place(v[2])}:${text(one)}")
                Person.ORG -> { line("ORG:" + listOfNotNull(one, v[5]).filter { it.isNotBlank() }.joinToString(";") { text(it) }); v[4]?.let { line("TITLE:" + text(it)) } }
                // Post box, more, street, city, region, code, country: columns 5, 6, 4, 7, 8, 9, 10.
                CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE -> line("ADR;TYPE=${place(v[2])}:" + listOf(5, 6, 4, 7, 8, 9, 10).joinToString(";") { text(v[it].orEmpty()) }.let { if (it.all { c -> c == ';' }) ";;${text(one)};;;;" else it })
                CommonDataKinds.Note.CONTENT_ITEM_TYPE -> if (one.isNotBlank()) line("NOTE:" + text(one))
                CommonDataKinds.Website.CONTENT_ITEM_TYPE -> if (one.isNotBlank()) line("URL:" + text(one))
                CommonDataKinds.Nickname.CONTENT_ITEM_TYPE -> if (one.isNotBlank()) line("NICKNAME:" + text(one))
                CommonDataKinds.Event.CONTENT_ITEM_TYPE -> if (v[2] == CommonDataKinds.Event.TYPE_BIRTHDAY.toString() && one.isNotBlank()) line("BDAY:" + text(one))
                Person.PHOTO -> row.blob?.takeIf { !picture }?.let { picture = true; line("PHOTO;ENCODING=b;TYPE=${if (it.size > 3 && it[1] == 'P'.code.toByte()) "PNG" else "JPEG"}:" + Base64.getEncoder().encodeToString(it)) }
            }
        }
        line("END:VCARD")
    }

    /** One line, folded at 75 bytes as the format asks, never inside a letter. */
    private fun StringBuilder.line(s: String) {
        var used = 0
        var i = 0
        while (i < s.length) {
            val next = s.codePointAt(i); val letter = String(Character.toChars(next)); val bytes = letter.toByteArray().size
            if (used + bytes > 74) { append("\r\n "); used = 1 }
            append(letter); used += bytes; i += letter.length
        }
        append("\r\n")
    }

    private fun text(s: String) = s.replace("\\", "\\\\").replace("\r\n", "\\n").replace("\n", "\\n").replace(",", "\\,").replace(";", "\\;")
    private fun phone(type: String?) = when (type?.toIntOrNull()) { 1 -> "HOME"; 2 -> "CELL"; 3 -> "WORK"; 4 -> "WORK,FAX"; 5 -> "HOME,FAX"; 6 -> "PAGER"; else -> "VOICE" }
    private fun place(type: String?) = when (type?.toIntOrNull()) { 1 -> "HOME"; 2 -> "WORK"; else -> "OTHER" }
}
