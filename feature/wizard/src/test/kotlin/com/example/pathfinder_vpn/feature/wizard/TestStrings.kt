package com.example.pathfinder_vpn.feature.wizard

import com.example.pathfinder_vpn.core.designsystem.AppStrings
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** Resolves `appString` from this module's res/values/ *.xml (unit tests run in the module directory). */
object TestStrings {
    fun install(rString: Class<*>) {
        val texts = File("src/main/res/values").listFiles { f -> f.extension == "xml" }.orEmpty().flatMap { file ->
            val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string")
            (0 until nodes.length).map { nodes.item(it) as Element }.map { it.getAttribute("name") to unescape(it.textContent) }
        }.toMap()
        val names = rString.fields.associate { it.getInt(null) to it.name }
        AppStrings.useForTests { id, args ->
            val text = texts[names[id]] ?: error("no string for id $id")
            if (args.isEmpty()) text else String.format(text, *args)
        }
    }

    private fun unescape(raw: String): String {
        val text = raw.trim().let { if (it.length >= 2 && it.startsWith('"') && it.endsWith('"')) it.substring(1, it.length - 1) else it }
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                out.append(when (val d = text[i + 1]) { 'n' -> '\n'; 't' -> '\t'; else -> d })
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }
}
