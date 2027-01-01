package io.github.p_lorenzo.wishlistcounter

import android.content.Context

class Preferences(context: Context) {
    val raw=context.getSharedPreferences("preferences",Context.MODE_PRIVATE)
    var appearance: Appearance
        get()=runCatching{Appearance.valueOf(raw.getString("appearance","SYSTEM")!!)}.getOrDefault(Appearance.SYSTEM)
        set(value){raw.edit().putString("appearance",value.name).apply()}
    fun rule(id:Long)=AlertRule(raw.getBoolean("alert-$id",false),raw.getLong("threshold-$id",10),raw.getBoolean("quiet-$id",true),raw.getString("quiet-start-$id","22:00")!!,raw.getString("quiet-end-$id","08:00")!!)
    fun saveRule(id:Long,rule:AlertRule){raw.edit().putBoolean("alert-$id",rule.enabled).putLong("threshold-$id",rule.threshold).putBoolean("quiet-$id",rule.quiet).putString("quiet-start-$id",rule.start).putString("quiet-end-$id",rule.end).apply()}
    /** Partner-wide position in Steam's changed-sales feed. Committed because queued dates depend on it. */
    var salesCursor: Long
        get()=raw.getLong("sales_hwm",0L)
        set(value){raw.edit().putLong("sales_hwm",value).commit()}
    var demo: Boolean
        get()=raw.getBoolean("demo",false)
        set(value){raw.edit().putBoolean("demo",value).commit()}
    fun clearRule(id:Long){raw.edit().apply{listOf("alert","threshold","quiet","quiet-start","quiet-end").forEach{remove("$it-$id")}}.apply()}
    fun clear(){raw.edit().clear().commit()}
}
