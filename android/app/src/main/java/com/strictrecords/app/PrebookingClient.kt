@file:androidx.compose.runtime.NoLiveLiterals

package com.strictrecords.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

internal object PrebookingClient {
    data class Attachment(val name: String,val documentId: String,val original: File) {
        fun payload()=JSONObject().put("filename",name).put("data_base64",Base64.encodeToString(original.readBytes(),Base64.NO_WRAP))
    }
    fun retain(context: Context,uri: Uri): Attachment {
        require(uri.scheme=="content") {"Select an attachment through the system document picker"}
        var name="attachment"
        context.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
            if(it.moveToFirst())name=it.getString(0).substringAfterLast('/').substringAfterLast('\\').take(180)
        }
        val bytes=context.contentResolver.openInputStream(uri)?.use {input->
            val out=ByteArrayOutputStream();val buffer=ByteArray(65536)
            while(true){val n=input.read(buffer);if(n<0)break;require(out.size()+n<=25*1024*1024) {"Each attachment must be at most 25 MiB"};out.write(buffer,0,n)}
            out.toByteArray()
        } ?: error("Attachment cannot be opened")
        require(bytes.isNotEmpty()) {"Attachment is empty"}
        val hash=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {"%02x".format(it.toInt() and 255)}
        val directory=File(context.filesDir,"prebooking_documents/$hash").apply {mkdirs()}
        val original=File(directory,"original")
        if(!original.exists())original.writeBytes(bytes)
        return Attachment(name,"doc_$hash",original)
    }

    fun request(context: Context,path: String,body: JSONObject?=null): JSONObject {
        val db=StrictRecordsLocalDb.getInstance(context)
        val registration=db.getDeviceRegistration() ?: error("Pair this APK with the Windows app before submitting an authoritative prebooking")
        val device=registration.optString("device_id");val token=registration.optString("device_token")
        require(device.isNotBlank() && token.isNotBlank()) {"Pairing credentials are unavailable"}
        var last: Exception?=null
        for(endpoint in TaufaPcBridge.getCandidateEndpoints(context).take(3)) {
            var connection: HttpURLConnection?=null
            try {
                connection=(URL(endpoint.trimEnd('/')+path).openConnection() as HttpURLConnection).apply {
                    requestMethod=if(body==null) "GET" else "POST";connectTimeout=4000;readTimeout=if(path.endsWith("/import") && body!=null)420000 else 12000
                    setRequestProperty("X-Device-Id",device);setRequestProperty("Authorization","Bearer $token")
                    if(body!=null){setRequestProperty("Content-Type","application/json");doOutput=true}
                }
                if(body!=null)connection.outputStream.use {it.write(body.toString().toByteArray(Charsets.UTF_8))}
                val code=connection.responseCode
                val stream=if(code in 200..299)connection.inputStream else connection.errorStream
                val text=stream?.bufferedReader()?.use {it.readText()} ?: "{}"
                val reply=JSONObject(text)
                if(code !in 200..299)throw IllegalArgumentException(reply.optString("error","Prebooking request failed"))
                TaufaPcBridge.lastWorkingEndpoint=endpoint
                return reply
            } catch(e: IllegalArgumentException) {throw e}
            catch(e: Exception) {last=e}
            finally {connection?.disconnect()}
        }
        throw IllegalStateException("Windows backend is unavailable. Originals remain on this phone; no schedule or exemption was created.",last)
    }
    fun import(context: Context,kind: String,files: List<Attachment>,timezone: String): JSONObject {
        require(files.size in 1..10 && files.sumOf {it.original.length()}<=60L*1024*1024) {"Select up to 10 attachments totaling at most 60 MiB"}
        return request(context,"/api/prebooking/import",JSONObject().put("kind",kind).put("timezone",timezone)
            .put("files",JSONArray().apply {files.forEach {put(it.payload())}}))
    }
    fun sync(context: Context): JSONObject {
        val state=request(context,"/api/prebooking/state")
        require(ExamProtectionManager.applyConfirmedSnapshot(context,state)) {"The backend returned an incomplete or stale schedule snapshot"}
        val versions=JSONObject();val rows=state.optJSONArray("records") ?: JSONArray()
        for(i in 0 until rows.length()){val row=rows.getJSONObject(i);versions.put(row.getString("booking_id"),row.getInt("version"))}
        request(context,"/api/prebooking/ack",JSONObject().put("state",JSONObject().put("applied_versions",versions)
            .put("suspended",ExamProtectionManager.isSuspended(context))))
        return state
    }
    fun sourcePage(context: Context,importId: String,documentId: String,page: Int): Pair<ByteArray?,String> {
        val registration=StrictRecordsLocalDb.getInstance(context).getDeviceRegistration() ?: error("Pairing is unavailable")
        val path="/api/prebooking/page?import_id="+java.net.URLEncoder.encode(importId,"UTF-8")+
            "&document_id="+java.net.URLEncoder.encode(documentId,"UTF-8")+"&page="+page
        val endpoint=TaufaPcBridge.lastWorkingEndpoint.orEmpty().takeIf {it.isNotBlank()} ?: TaufaPcBridge.getCandidateEndpoints(context).firstOrNull() ?: error("Windows is unavailable")
        val connection=URL(endpoint.trimEnd('/')+path).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout=4000;connection.readTimeout=15000
            connection.setRequestProperty("X-Device-Id",registration.getString("device_id"))
            connection.setRequestProperty("Authorization","Bearer "+registration.getString("device_token"))
            check(connection.responseCode==200) {"Original source page is unavailable"}
            val out=ByteArrayOutputStream();connection.inputStream.use {input->
                val buffer=ByteArray(65536);while(true){val n=input.read(buffer);if(n<0)break;check(out.size()+n<=25*1024*1024);out.write(buffer,0,n)}
            }
            val bytes=out.toByteArray()
            return if(connection.contentType?.startsWith("image/")==true) bytes to "" else null to JSONObject(String(bytes,Charsets.UTF_8)).optString("text")
        } finally {connection.disconnect()}
    }
}
