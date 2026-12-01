package dev.avery.muon

import android.util.JsonReader
import android.util.JsonToken
import android.util.MalformedJsonException
import java.io.IOException
import java.io.StringReader
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/** Keep JSONObject's field coercions. A field read here must also be in [TRACK_FIELDS], or strict parsing
 * drops it. */
internal fun projectTauonTrack(record:JSONObject):TauonTrack {
    val id=record.getLong("id");require(id>=0)
    val artist=record.optString("artist")
    return TauonTrack(id,trackDisplayTitle(record.opt("title") as? String,record.opt("path") as? String),artist,
        record.optString("album"),record.optLong("duration"),record.optBoolean("can_download",false),
        record.optBoolean("has_lyrics"),albumArtist=albumArtistTag(record.opt("album_artist"),artist),
        trackNumber=trackNumberTag(record.opt("track_number"))).also(::requireTrackMetadataBudget)
}

/** All structural limits run FIRST, so lenient syntax gets no relaxed admission from the DOM parser.
 * Standard JSON retains one record DOM at a time instead of a complete track-array graph. */
internal fun parseTauonTracklist(text:String,limits:TauonJsonLimits=TauonJsonLimits(),
    checkpoint:()->Unit={}):List<TauonTrack> {
    validateTauonJson(text,limits,checkpoint)
    try {return strictTracklist(text,checkpoint)}
    catch(_:MalformedJsonException) {
        checkpoint()
        val array=JSONObject(text).getJSONArray("tracks")
        checkpoint()
        requireLibraryEntryCount(array.length())
        return List(array.length()) { checkpoint(); projectTauonTrack(array.getJSONObject(it)) }.also { checkpoint() }
    }
}

private fun strictTracklist(text:String,checkpoint:()->Unit):List<TauonTrack> = JsonReader(StringReader(text)).use { reader ->
    checkpoint()
    reader.beginObject()
    var result:List<TauonTrack>?=null
    var failure:Exception?=null
    while(reader.hasNext()) {
        checkpoint()
        if(reader.nextName()!="tracks") {
            // Unrelated outer fields are still validated, but never built.
            requireObjectMember(readTrackJsonValue(reader,checkpoint,retain=false))
            continue
        }
        result=null;failure=null
        if(reader.peek()!=JsonToken.BEGIN_ARRAY) {
            requireObjectMember(readTrackJsonValue(reader,checkpoint,retain=false))
            failure=IOException("Tauon tracks must be an array");continue
        }
        val records=ArrayList<TauonTrack>();var count=0
        reader.beginArray()
        while(reader.hasNext()) {
            checkpoint()
            requireLibraryEntryCount(++count)
            // After a deferred failure, validate only.
            val record=readTrackJsonValue(reader,checkpoint,retain=failure==null,record=true)
            // JSONObject uses the last duplicate property. A projection failure in an overridden
            // tracks array must not reject a later valid one. Structural failures still abort.
            if(failure==null) try {
                records+=projectTauonTrack(record as? JSONObject ?: throw IOException("Tauon track must be an object"))
            } catch(problem:Exception) {failure=problem;records.clear()}
            checkpoint() // Outside deferred projection errors: cancellation cannot be overridden.
        }
        reader.endArray();result=records
    }
    reader.endObject()
    checkpoint()
    failure?.let {throw it}
    result ?: throw IOException("Tauon tracks array is missing")
}

/** Only a record's own unused fields are dropped: a retained value keeps its complete nested shape for
 * [projectTauonTrack]'s optString/opt coercions. */
private val TRACK_FIELDS=setOf("id","title","path","artist","album","duration","can_download","has_lyrics",
    "album_artist","track_number")

private val DISCARDED=Unit

/** JSONObject.put rejects a non-finite Number member (JSON.checkDouble); JSONArray.put(Object)
 * accepts it. A discarded object member keeps the same check without building the object. */
private fun requireObjectMember(value:Any) {
    if(value is Number) {
        val number=value.toDouble()
        if(number.isNaN()||number.isInfinite()) throw JSONException("Forbidden numeric value: $number")
    }
}

/** Preserve JSONObject's numeric conversions rather than JsonReader.nextLong's stricter coercions.
 * With retain=false everything is still read and validated, but no JSONObject/JSONArray is built. A
 * track record (record=true) retains only an object, and only its [TRACK_FIELDS].
 * Recursion is bounded by the depth preflight the caller has already run. */
private fun readTrackJsonValue(reader:JsonReader,checkpoint:()->Unit,retain:Boolean=true,record:Boolean=false):Any {
    checkpoint()
    return when(reader.peek()) {
    JsonToken.BEGIN_OBJECT -> {
        val value=if(retain) JSONObject() else null;reader.beginObject()
        while(reader.hasNext()) {
            val name=reader.nextName()
            val keep=value!=null && (!record || name in TRACK_FIELDS)
            val member=readTrackJsonValue(reader,checkpoint,keep)
            if(keep) value!!.put(name,member) else requireObjectMember(member)
        }
        reader.endObject();value ?: DISCARDED
    }
    JsonToken.BEGIN_ARRAY -> {
        // A non-object track record cannot be projected; do not build it.
        val value=if(retain && !record) JSONArray() else null;reader.beginArray()
        while(reader.hasNext()) {
            val member=readTrackJsonValue(reader,checkpoint,value!=null)
            value?.put(member)
        }
        reader.endArray();value ?: DISCARDED
    }
    JsonToken.STRING -> reader.nextString()
    JsonToken.NUMBER -> JSONTokener(reader.nextString()).nextValue()
    JsonToken.BOOLEAN -> reader.nextBoolean()
    JsonToken.NULL -> {reader.nextNull();JSONObject.NULL}
    else -> throw IOException("Unexpected Tauon JSON value")
}
}
