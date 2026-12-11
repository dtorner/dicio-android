package org.stypox.dicio.skills.play_music

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import com.google.protobuf.InvalidProtocolBufferException
import java.io.InputStream
import java.io.OutputStream

object SkillSettingsPlayMusicSerializer : Serializer<SkillSettingsPlayMusic> {
    override val defaultValue: SkillSettingsPlayMusic = SkillSettingsPlayMusic.getDefaultInstance()

    override suspend fun readFrom(input: InputStream): SkillSettingsPlayMusic {
        try {
            return SkillSettingsPlayMusic.parseFrom(input)
        } catch (exception: InvalidProtocolBufferException) {
            throw CorruptionException("Cannot read proto", exception)
        }
    }

    override suspend fun writeTo(t: SkillSettingsPlayMusic, output: OutputStream) {
        t.writeTo(output)
    }
}
