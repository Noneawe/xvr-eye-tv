package dev.xvreye.tv.net

import org.json.JSONObject

/** One request, reply as JSON; throws [DvripError] unless Ret is 100. */
fun Session.request(msg: Int, name: String, extra: JSONObject? = null): JSONObject {
    val body = JSONObject().put("Name", name).put("SessionID", sidStr)
    extra?.keys()?.forEach { body.put(it, extra.get(it)) }
    send(msg, body)
    val r = recvJsonTimed(name)
    val ret = r.optInt("Ret", -1)
    if (ret != 100) throw DvripError(ret, name)
    return r
}

/** Config group read (message 1042). Per-channel groups need the suffix `.[channel]`. */
fun Session.configGet(name: String): Any? = request(1042, name).opt(name)

/** The recorder's own clock (OPTimeQuery, message 1452). */
fun Session.deviceTime(): java.time.LocalDateTime =
    java.time.LocalDateTime.parse(request(1452, "OPTimeQuery").getString("OPTimeQuery"), TS_FMT)
