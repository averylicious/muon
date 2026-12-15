package dev.avery.muon

import android.util.JsonReader
import android.util.JsonToken
import java.io.IOException
import java.io.StringReader
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Keep JSONObject's field coercions. A field read here must also be in [TRACK_FIELDS], or parsing drops it. */
internal fun projectTauonTrack(record:JSONObject):TauonTrack {
    val id=record.getLong("id");require(id>=0)
    val artist=record.optString("artist")
    return TauonTrack(id,trackDisplayTitle(record.opt("title") as? String,record.opt("path") as? String),artist,
        record.optString("album"),record.optLong("duration"),record.optBoolean("can_download",false),
        record.optBoolean("has_lyrics"),albumArtist=albumArtistTag(record.opt("album_artist"),artist),
        trackNumber=trackNumberTag(record.opt("track_number"))).also(::requireTrackMetadataBudget)
}

/** One streaming pass that holds a single record's fields at a time, never the whole tracklist DOM. */
internal fun parseTauonTracklist(text:String,checkpoint:()->Unit={}):List<TauonTrack> =
    JsonReader(StringReader(text)).use { reader ->
        var tracks:List<TauonTrack>?=null
        reader.beginObject()
        while(reader.hasNext()) {
            checkpoint()
            if(reader.nextName()!="tracks") {reader.skipValue();continue}
            if(reader.peek()!=JsonToken.BEGIN_ARRAY) throw IOException("Tauon tracks must be an array")
            val records=ArrayList<TauonTrack>()
            reader.beginArray()
            while(reader.hasNext()) {
                checkpoint()
                records+=projectTauonTrack(readTrackRecord(reader))
            }
            reader.endArray()
            tracks=records
        }
        reader.endObject()
        checkpoint()
        tracks ?: throw IOException("Tauon tracks array is missing")
    }

private val TRACK_FIELDS=setOf("id","title","path","artist","album","duration","can_download","has_lyrics",
    "album_artist","track_number")

/** A kept field retains its complete nested shape for [projectTauonTrack]'s opt/optString coercions. */
private fun readTrackRecord(reader:JsonReader):JSONObject {
    if(reader.peek()!=JsonToken.BEGIN_OBJECT) throw IOException("Tauon track must be an object")
    val record=JSONObject()
    reader.beginObject()
    while(reader.hasNext()) {
        val name=reader.nextName()
        if(name in TRACK_FIELDS) record.put(name,readJsonValue(reader)) else reader.skipValue()
    }
    reader.endObject()
    return record
}

/** Numbers go through JSONTokener to keep JSONObject's conversions rather than JsonReader's stricter ones. */
private fun readJsonValue(reader:JsonReader):Any = when(reader.peek()) {
    JsonToken.BEGIN_OBJECT -> JSONObject().also { value ->
        reader.beginObject()
        while(reader.hasNext()) value.put(reader.nextName(),readJsonValue(reader))
        reader.endObject()
    }
    JsonToken.BEGIN_ARRAY -> JSONArray().also { value ->
        reader.beginArray()
        while(reader.hasNext()) value.put(readJsonValue(reader))
        reader.endArray()
    }
    JsonToken.STRING -> reader.nextString()
    JsonToken.NUMBER -> JSONTokener(reader.nextString()).nextValue()
    JsonToken.BOOLEAN -> reader.nextBoolean()
    JsonToken.NULL -> {reader.nextNull();JSONObject.NULL}
    else -> throw IOException("Unexpected Tauon JSON value")
}
