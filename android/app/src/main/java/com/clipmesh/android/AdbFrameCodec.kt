package com.clipmesh.android

import java.io.DataInputStream
import java.io.DataOutputStream

internal data class AdbClipFrame(val kind: String, val mime: String, val payload: ByteArray)
internal object AdbFrameCodec {
    fun read(input: DataInputStream): AdbClipFrame {
        val kind = input.readUTF(); val mime = input.readUTF(); val length = input.readInt()
        require(length in 1..MobileLimits.outgoingLimit(kind) && mime.length <= 128)
        require((kind == "image" && mime.startsWith("image/")) || (kind == "text" && mime.startsWith("text/plain")))
        val payload = ByteArray(length); input.readFully(payload)
        return AdbClipFrame(kind, mime, payload)
    }
    fun write(output: DataOutputStream, frame: AdbClipFrame) {
        require(frame.payload.size in 1..MobileLimits.outgoingLimit(frame.kind))
        output.writeUTF(frame.kind); output.writeUTF(frame.mime); output.writeInt(frame.payload.size)
        output.write(frame.payload); output.flush()
    }
}
