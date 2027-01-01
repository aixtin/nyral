package io.github.aixtin.nyral.tools

import org.json.JSONArray
import org.json.JSONObject

/** 工具参数 JSON Schema 构造器(供 ToolSpec.schema 声明用, 与 executeTool 的字段解析严格对应) */
internal fun tObj(required: List<String> = emptyList(), vararg props: Pair<String, JSONObject>): JSONObject {
    val properties = JSONObject()
    for ((k, v) in props) properties.put(k, v)
    return JSONObject().put("type", "object").put("properties", properties)
        .apply { if (required.isNotEmpty()) put("required", JSONArray(required)) }
}

internal fun tStr(desc: String, enums: List<String>? = null): JSONObject {
    val s = JSONObject().put("type", "string").put("description", desc)
    if (enums != null) s.put("enum", JSONArray(enums))
    return s
}

internal fun tInt(desc: String, def: Int? = null): JSONObject {
    val s = JSONObject().put("type", "integer").put("description", desc)
    if (def != null) s.put("default", def)
    return s
}

internal fun tBool(desc: String): JSONObject = JSONObject().put("type", "boolean").put("description", desc)

internal fun tArr(desc: String, itemDesc: String, min: Int = 2, max: Int = 5): JSONObject =
    JSONObject()
        .put("type", "array")
        .put("description", desc)
        .put("items", JSONObject().put("type", "string").put("description", itemDesc))
        .put("minItems", min)
        .put("maxItems", max)

/** 对象数组(如授权清单): 每一项的字段和必填项都写进 schema, 严格后端不用猜结构 */
internal fun tArrObj(desc: String, itemRequired: List<String>,
                     vararg itemProps: Pair<String, JSONObject>): JSONObject =
    JSONObject()
        .put("type", "array")
        .put("description", desc)
        .put("items", tObj(itemRequired, *itemProps))
